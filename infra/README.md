# infra: gensymbiosis on AWS

An AWS CDK app (TypeScript) that runs the repo's `Dockerfile` on your own
domain, in whichever AWS account and region your credentials point at. See
[docs/deploy.md](../docs/deploy.md) for what the container needs; this is one
way of giving it that.

## What it makes

Two stacks: `Gensymbiosis`, the app, and `GensymbiosisPlaceholder`, a static
page for the same domain while the app is down (see below).

`Gensymbiosis`:

- **VPC** with two public subnets and **no NAT gateway**. The task has a
  public IP for pulling the image and reaching Google, Secrets Manager and
  CloudWatch; its security group only lets the load balancer in.
- **ACM certificate** for the domain, validated through your existing Route 53
  hosted zone, and an **alias A record** to the load balancer: the primary
  half of a failover pair, healthy while the load balancer has a healthy task.
- **Application Load Balancer**: HTTPS on 443, HTTP on 80 redirects to it,
  idle timeout 5 minutes so quiet WebSockets stay open. Target group checks
  `GET /health` on port 8080.
- **Fargate service**: exactly one task (0.5 vCPU, 1 GB), never two. A deploy
  stops the old task before starting the new one, so expect a minute or two of
  downtime per deploy. A failed deploy rolls back by itself.
- **EFS** file system mounted at `/data` through an access point owned by uid
  10001, encrypted at rest and in transit, mountable only by the task's role.
  It holds the accounts file, so it is **kept** when the stack is destroyed,
  and a later deploy can pick it up again (`dataFileSystemId` below).
- **Secrets Manager**: two secrets, passed in as `GOOGLE_CLIENT_SECRET` and
  `GENSYMBIOSIS_SESSION_SECRET`. Their names are generated (the stack's
  outputs show them) and they are deleted with the stack.
- **CloudWatch log group**, kept for one week, and a **dashboard**
  (`Gensymbiosis-keeping-up`) of the service's CPU and memory and the
  server's once-a-minute vitals, read from the logs with Logs Insights. See
  "Vitals" in docs/observability.md.
- **ECS Exec** on the service, for a shell or a thread dump in the running
  task (see "Looking inside the running server" in docs/observability.md).

The image is built locally by `cdk deploy` (Docker must be running) and pushed
to the CDK bootstrap ECR repository.

### The placeholder

`GensymbiosisPlaceholder` serves [`placeholder/index.html`](placeholder/index.html)
from a private S3 bucket through CloudFront, with its own certificate. Its
alias record is the secondary half of the failover pair, so Route 53 sends
people to the app while it's healthy and to the placeholder when it isn't:
while it's stopped, being deployed or destroyed. Nothing switches by hand.
Any path other than `/` gets the page with a 503, so `/health` never looks up.
The page is one self-contained file: besides saying the server is off, it
runs a small browser-only version of the game (robots, food, viruses with
coats and receptors, eight-byte genomes) with no server and no other files.
It always lives in us-east-1, whatever region the app is in, because
CloudFront only takes certificates from there; bootstrap that region too.
It costs cents a month (CloudFront's free tier covers light traffic).

The failover pair is A records only: neither the load balancer nor the
distribution has IPv6, so IPv6 clients can't be sent to the placeholder while
the app is up.

### Cost

The app is roughly $50 a month while it runs (ca-central-1 prices, light traffic): about
$20 Fargate, $20 load balancer, $11 for three public IPv4 addresses, $1 for
the rest. The dashboard is free within CloudWatch's free tier (three
dashboards an account), $3 a month beyond it.

## Before the first deploy

- An AWS account with a public Route 53 hosted zone for your domain, and the
  CDK bootstrapped in the region you deploy to:
  `npx cdk bootstrap aws://ACCOUNT/REGION`.
- A Google OAuth client (type "Web application") with
  `https://YOUR-DOMAIN/auth/callback` as an authorized redirect URI. See
  [Signing in](../docs/running.md#signing-in).

## Settings

These describe one deployment, so they are not in the repo. Put them in
`infra/cdk.context.json` (gitignored), or pass `-c name=value` on each command:

```json
{
  "domainName": "gensymbiosis.example.org",
  "hostedZoneName": "example.org",
  "hostedZoneId": "Z0123456789ABCDEFGHIJ",
  "googleClientId": "1234567890-abc.apps.googleusercontent.com",
  "adminEmails": "you@example.org"
}
```

| Setting | |
| --- | --- |
| `domainName` | Where the app is served. Becomes `GENSYMBIOSIS_BASE_URL`. |
| `hostedZoneName`, `hostedZoneId` | The existing hosted zone the domain is in (`aws route53 list-hosted-zones`). |
| `googleClientId` | `GOOGLE_CLIENT_ID`. |
| `adminEmails` | `GENSYMBIOSIS_ADMIN_EMAILS`, comma-separated. |
| `allowedEmails` | Optional. `GENSYMBIOSIS_ALLOWED_EMAILS`. |
| `dataFileSystemId` | Optional. An EFS file system kept from an earlier deploy (`fs-...`), used for `/data` instead of a new one. |

### Keeping the accounts file between deploys

Without `dataFileSystemId` the stack makes a new file system, and the
`DataFileSystemId` output shows its id. Destroying the stack keeps it. Put
that id in `cdk.context.json` as `dataFileSystemId` and the next deploy
mounts it again instead of starting empty: the stack adds mount targets in
its VPC, a security group and an access point to it, and deletes those (but
not the file system) when destroyed.

Set it only when deploying a stack that doesn't exist yet. On a stack that
still has its own file system, the new mount targets clash with the old ones.

The account and region come from your AWS CLI credentials and profile
(`AWS_PROFILE`, `AWS_REGION`), as for any CDK app.

## Deploying

### The short way

Once the placeholder is up and your settings are in `cdk.context.json`,
`app.sh` does the app stack's whole round:

```sh
cd infra
./app.sh up       # deploy, load the Google secret if it's new, wait, check /health
./app.sh status   # stack, outputs, running task, whether the secret is loaded, health
./app.sh down     # destroy; the placeholder takes over, the file system is kept
```

`up` reads the Google client secret from `google-client-secret.txt` at the
repo root (or `GOOGLE_CLIENT_SECRET_FILE`), and only when the stack has just
made its secret, so the file is needed after a fresh deploy but not for a
redeploy. Extra options go through to `cdk deploy` or `cdk destroy`
(`./app.sh down -f` skips the question). If the file wasn't there, put it
there and run `./app.sh secret`.

The steps it runs are below.

### Step by step

```sh
cd infra
npm ci
npx cdk diff --all
npx cdk deploy GensymbiosisPlaceholder   # once; leave it up
npx cdk deploy Gensymbiosis              # whenever you want the app up
```

A stack deployed from before the failover pair existed has a plain A record;
CloudFormation replaces it with the failover one, and Route 53 refuses to
create it while the plain one is there. Destroy the app stack and deploy it
again rather than updating it in place.

CloudFormation can't make an empty secret, so the first deploy fills both
secrets with random values. The session secret's is usable as it is (48
characters). Replace the Google one with your OAuth client's secret, using the
`GoogleClientSecretName` output and a file so the value stays out of your
shell history (no trailing newline in the file):

```sh
aws secretsmanager put-secret-value \
  --secret-id <GoogleClientSecretName output> \
  --secret-string file://google-client-secret.txt
```

A running task reads its secrets only when it starts, so restart it after
changing one:

```sh
aws ecs update-service --force-new-deployment \
  --cluster <ClusterName output> --service <ServiceName output>
```

## Taking it down

```sh
npx cdk destroy Gensymbiosis
```

The placeholder takes over within a minute or so. This deletes everything
in the app stack except the EFS file system with the accounts file.
Keep its id as `dataFileSystemId` to use it again next time, or find
and delete it by hand when you no longer want it:

```sh
aws efs describe-file-systems \
  --query "FileSystems[?Tags[?Key=='Name' && Value=='Gensymbiosis/Data']].FileSystemId"
aws efs delete-file-system --file-system-id <id>
```

Images pushed to the CDK bootstrap ECR repository also stay; prune old ones
there now and then. So do the DNS validation records ACM's certificates add to
the hosted zone; they're free, and a later deploy for the same domain uses them
again.

`npx cdk destroy GensymbiosisPlaceholder` takes the placeholder down too, and
the domain stops answering while the app is down.

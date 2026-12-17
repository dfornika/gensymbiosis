# infra: gensymbiosis on AWS

An AWS CDK app (TypeScript) that runs the repo's `Dockerfile` on your own
domain, in whichever AWS account and region your credentials point at. See
[docs/deploy.md](../docs/deploy.md) for what the container needs; this is one
way of giving it that.

## What it makes

One stack, `Gensymbiosis`:

- **VPC** with two public subnets and **no NAT gateway**. The task has a
  public IP for pulling the image and reaching Google, Secrets Manager and
  CloudWatch; its security group only lets the load balancer in.
- **ACM certificate** for the domain, validated through your existing Route 53
  hosted zone, and an **alias A record** to the load balancer.
- **Application Load Balancer**: HTTPS on 443, HTTP on 80 redirects to it,
  idle timeout 5 minutes so quiet WebSockets stay open. Target group checks
  `GET /health` on port 8080.
- **Fargate service**: exactly one task (0.5 vCPU, 1 GB), never two. A deploy
  stops the old task before starting the new one, so expect a minute or two of
  downtime per deploy. A failed deploy rolls back by itself.
- **EFS** file system mounted at `/data` through an access point owned by uid
  10001, encrypted at rest and in transit, mountable only by the task's role.
  It holds the accounts file, so it is **kept** when the stack is destroyed.
- **Secrets Manager**: two secrets, passed in as `GOOGLE_CLIENT_SECRET` and
  `GENSYMBIOSIS_SESSION_SECRET`. Their names are generated (the stack's
  outputs show them) and they are deleted with the stack.
- **CloudWatch log group**, kept for one week.

The image is built locally by `cdk deploy` (Docker must be running) and pushed
to the CDK bootstrap ECR repository.

Roughly $50 a month while it runs (ca-central-1 prices, light traffic): about
$20 Fargate, $20 load balancer, $11 for three public IPv4 addresses, $1 for
the rest.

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

The account and region come from your AWS CLI credentials and profile
(`AWS_PROFILE`, `AWS_REGION`), as for any CDK app.

## Deploying

```sh
cd infra
npm ci
npx cdk diff
npx cdk deploy
```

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
npx cdk destroy
```

This deletes everything except the EFS file system with the accounts file.
Find and delete that by hand when you no longer want it:

```sh
aws efs describe-file-systems \
  --query "FileSystems[?Tags[?Key=='Name' && Value=='Gensymbiosis/Data']].FileSystemId"
aws efs delete-file-system --file-system-id <id>
```

Images pushed to the CDK bootstrap ECR repository also stay; prune old ones
there now and then.

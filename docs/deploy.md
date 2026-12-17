# Deploying it

The `Dockerfile` makes one production image: the release UI build and the
uberjar on a Java 21 runtime, running as its own user (uid 10001). Every
setting comes from environment variables; nothing secret is in the image or
the repo.

```sh
docker build -t gensymbiosis .
docker run --rm -p 8080:8080 -v gensymbiosis-data:/data \
  -e GENSYMBIOSIS_PUBLIC=true \
  -e GENSYMBIOSIS_BASE_URL=http://localhost:8080 \
  -e GOOGLE_CLIENT_ID=... -e GOOGLE_CLIENT_SECRET=... \
  -e GENSYMBIOSIS_SESSION_SECRET="$(openssl rand -base64 33)" \
  -e GENSYMBIOSIS_ADMIN_EMAILS=you@example.org \
  gensymbiosis
```

Then open http://localhost:8080/ and sign in. For that to work, the Google
OAuth client needs `http://localhost:8080/auth/callback` as a redirect URI
(see [Signing in](running.md#signing-in)).

## Settings

| Variable | For a public server |
| --- | --- |
| `GENSYMBIOSIS_PUBLIC` | `true`. Leaves out everything that runs code sent from outside, starts fresh on every start, and needs sign-in. |
| `GENSYMBIOSIS_BASE_URL` | `https://gensymbiosis.dfornika.net` |
| `GOOGLE_CLIENT_ID` | From the Google OAuth client. |
| `GOOGLE_CLIENT_SECRET` | Secret. |
| `GENSYMBIOSIS_SESSION_SECRET` | Secret, 32+ random characters, the same across restarts. |
| `GENSYMBIOSIS_ADMIN_EMAILS` | Who can let people in. |
| `GENSYMBIOSIS_ALLOWED_EMAILS` | Optional: let these in without waiting. |
| `GENSYMBIOSIS_ACCOUNTS_FILE` | Set by the image to `/data/accounts.edn`. |
| `PORT` | Set by the image to `8080`. |
| `GENSYMBIOSIS_HOST` | Set by the image to `0.0.0.0`. |
| `GENSYMBIOSIS_LOG_FORMAT` | Set by the image to `json`, one object per line, for CloudWatch. |

Leave `GENSYMBIOSIS_DB_URL`, `GENSYMBIOSIS_EVOLVE`, `GENSYMBIOSIS_TOKEN` and
`GENSYMBIOSIS_NREPL_PORT` unset: public mode turns all of them off anyway.

## What the hosting has to provide

[`infra/`](https://github.com/dfornika/gensymbiosis/tree/main/infra) is an AWS CDK app that provides all of this on
Fargate behind a load balancer, in your own AWS account.

- **One container at a time.** The world lives in the server's memory and
  every page shares it, so two copies would be two different worlds.
- **Port 8080**, HTTP, behind something that ends TLS (a load balancer with a
  certificate for the domain). The app speaks plain HTTP itself.
- **Health check:** `GET /health` answers 200 with no sign-in. The image
  also has a Docker `HEALTHCHECK` on the same path.
- **WebSockets:** `/api/page/ws` and `/api/habitat/ws` stay open while a page
  is open. The load balancer must pass the upgrade through and allow idle
  connections of a few minutes.
- **Storage that outlives the container at `/data`**, writable by uid 10001
  (for example EFS with an access point owned by 10001). Only the accounts
  file lives there, so it's tiny. Without it, everyone would have to be let
  in again after every restart.
- **Secrets:** `GOOGLE_CLIENT_SECRET` and `GENSYMBIOSIS_SESSION_SECRET` from a
  secret store, passed in as environment variables.
- **Memory:** the JVM takes up to 75% of the container's memory; 1 GB is a
  reasonable start.

## Why a subdomain

`https://gensymbiosis.dfornika.net` rather than
`https://dfornika.net/gensymbiosis`: the app expects to own the whole path,
with the page at `/ui/`, the API under `/api`, the WebSockets, and Google's
return address at `/auth/callback`. Under a path prefix every one of those
would need rewriting at the load balancer and in the app.

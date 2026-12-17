# Running it

Everything runs from the repository root.

```sh
clojure -M:test                 # tests
clojure -M:run                  # serve on 127.0.0.1:8080
clojure -T:build uber           # target/gensymbiosis.jar
```

From a REPL started with the `:dev` alias, `(go)` starts the server with the
`:dev` profile, where evolution is on and the token is `dev-token`.

Environment variables read by `resources/config.edn`: `PORT`,
`GENSYMBIOSIS_HOST`, `GENSYMBIOSIS_STATE_FILE`, `GENSYMBIOSIS_EVOLVE`,
`GENSYMBIOSIS_TOKEN`, `GENSYMBIOSIS_ALLOWED_ORIGINS`, `GENSYMBIOSIS_DB_URL`,
`GENSYMBIOSIS_NREPL_PORT`, and the logging ones under
[Logs, traces and metrics](observability.md).

## Connecting your editor (nREPL)

To work on the running server from Emacs with CIDER (or Calva, Conjure,
anything that speaks nREPL), start it with the `:nrepl` alias and a port:

```sh
GENSYMBIOSIS_NREPL_PORT=7888 clojure -M:nrepl:run
```

The server then runs nREPL with the cider-nrepl middleware and writes
`.nrepl-port` in the repository root, so `M-x cider-connect-clj` from a file
in the repository offers it (or give `localhost` and `7888`). nREPL only ever
listens on 127.0.0.1, whatever `GENSYMBIOSIS_HOST` says, because whoever
connects can run any code at all. It's off unless the port is set, and
without the `:nrepl` alias the server just logs a warning. Under WSL2,
Emacs inside WSL reaches it as `localhost`.

Once connected, `(in-ns 'gensymbiosis.playground)` gives you the same
helpers as the server tab: `(help)`, `(census)`, `(organisms)`,
`(release! ...)` and the rest, on the live system. The `:dev` REPL
(`(go)`, `(reset)`) is still the way to work on the code itself.

## Keeping things in XTDB

Without a database the genome and the habitat live in memory and a restart
forgets them. With XTDB they survive:

```sh
docker compose up -d xtdb
GENSYMBIOSIS_DB_URL='jdbc:postgresql://localhost:5432/xtdb?user=xtdb&password=xtdb' clojure -M:run
```

Or run both in containers, the app on port 8080:

```sh
GENSYMBIOSIS_TOKEN=pick-something docker compose --profile app up -d --build
```

The app talks to XTDB with the stock Postgres JDBC driver. It writes one
append-only `journal` table: every define and rollback as it happens (the
source, examples, author and time), and the habitat's world every few
seconds while it changes and once more on shutdown. Each row's event is an
EDN string. On start the journal is replayed: each version is restored as it
was recorded, without re-running its examples, then the last world is put
back. A version that no longer compiles is kept in the history and logged.

To look around: `psql -h localhost -U xtdb xtdb`, then
`SELECT seq_no, kind, edn FROM journal ORDER BY seq_no;`.
`docker compose down -v` deletes the data.

## Running under WSL

WSL2 forwards a port to Windows only when the Linux side listens on a plain
IPv4 or wildcard socket. Java on Linux listens on an IPv6 socket even when
asked for `127.0.0.1` (`ss -ltn` shows `[::ffff:127.0.0.1]:8080`), so a
Windows browser gets "connection refused". Two fixes:

1. **Plain IPv4 on localhost (the default now).** The `:run` and `:dev`
   aliases, and shadow-cljs, start the JVM with
   `-Djava.net.preferIPv4Stack=true`, so `ss -ltn` shows `127.0.0.1:8080`.
   For the jar: `java -Djava.net.preferIPv4Stack=true -jar target/gensymbiosis.jar`.
2. **Listen on every interface**, if 1 isn't enough on your setup:
   `GENSYMBIOSIS_HOST=0.0.0.0 clojure -M:run`. For `(go)`, set it before
   starting the REPL.

What changes with `0.0.0.0`: anything that can reach the machine can reach
the server, which under WSL2's default networking is mainly Windows itself,
but with mirrored networking or a port proxy it can include your LAN. Reads
(the genome, the log, `/x/{name}`, `/state`) are open to them; writes and
`/mcp` still need the token. The server logs a warning when it isn't on
localhost.

The `/mcp` origin check looks only at the browser's `Origin` header, not at
where the connection comes from. It lets through requests with no `Origin`
(Claude Code and other non-browser clients) and `http(s)://localhost`,
`127.0.0.1` or `[::1]` on any port, which is what a Windows browser sends
when it opens the server through WSL's localhost forwarding. Everything else
gets 403, however the server is bound. If you open it by another address,
say the WSL VM's IP, add that origin exactly:
`GENSYMBIOSIS_ALLOWED_ORIGINS=http://172.20.1.5:8080` (comma-separated for
more). The web UI doesn't use `/mcp`, so this only matters for browser-based
MCP clients.

The UI calls the API with relative URLs, so it works under whatever address
you open it by. Hot reload connects to shadow-cljs on port 9630 at the same
hostname as the page.

## Public mode

`GENSYMBIOSIS_PUBLIC=true` is for a server that people you don't know can
reach. It leaves out everything that runs code sent from outside: server
eval (`/api/eval` and the Server tab), nREPL, the admin `/mcp`, changing definitions
(`/api/defs` writes and `/x/...`), sharing a canvas program with every page,
rewriting the controller, the habitat's writes and `POST /state`. Evolution
and the token are off whatever else the config says, so the token-only game
actions are refused too. Pages still run their own canvas code, in their own
browser. The UI asks `GET /api/mode` and hides the Workbench, the token box
and the Server tab. It also starts fresh every time: the XTDB journal is
off, so the page starts from the known-good program, each environment from
its starter, and every open page takes on the known-good program when the
server restarts. Off by default, so local work is unchanged.

`/mcp` stays, in a smaller form, for AI agents acting for people who are
signed in: see [Agents on a public server](mcp.md#agents-on-a-public-server).

## Signing in

A public server lets people in only with a Google account, and only once an
admin has let them in. Nobody's password reaches the server: Google checks
it, and the server keeps each person's name, email and Google account id in
`GENSYMBIOSIS_ACCOUNTS_FILE`. Someone signing in for the first time waits on
a "you're on the list" page until an admin approves them at `/auth/admin`.
Admins are let in straight away, and so is anyone in
`GENSYMBIOSIS_ALLOWED_EMAILS`; a rejected account stays out even then.
Public mode always needs sign-in. `GENSYMBIOSIS_AUTH_GOOGLE=true` turns it
on for a local server too.

| Setting | What it is |
| --- | --- |
| `GENSYMBIOSIS_BASE_URL` | Where people reach the server, e.g. `https://gensymbiosis.dfornika.net` (no trailing slash). Pages from there may open the WebSockets. |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | From the OAuth client (type "Web application") in the Google Cloud console. Secret. |
| `GENSYMBIOSIS_SESSION_SECRET` | 32 characters or more, random, kept the same across restarts so people stay signed in. Secret. |
| `GENSYMBIOSIS_ADMIN_EMAILS` | Comma-separated. These people can approve and reject. |
| `GENSYMBIOSIS_ALLOWED_EMAILS` | Comma-separated, optional. Let in without waiting. |
| `GENSYMBIOSIS_ACCOUNTS_FILE` | Where accounts are kept, on storage that outlives the server. Defaults to `accounts.edn` in the working directory. |

The OAuth client's **Authorized redirect URI** is the base URL plus
`/auth/callback`: `https://gensymbiosis.dfornika.net/auth/callback`, and for
trying it locally, `http://localhost:8080/auth/callback` with
`GENSYMBIOSIS_BASE_URL=http://localhost:8080`. The client needs the
`openid`, `email` and `profile` scopes only. The session cookie is
`HttpOnly`, `SameSite=Lax`, and `Secure` when the base URL is https.

## The web UI

A small ClojureScript app at http://127.0.0.1:8080/ui/ for watching and
poking at the genome: the habitat and its starters, every definition and its
versions, calling one, defining a new version with examples (failing
examples are shown in a table), rolling back, and the change log, live. It long-polls `/api/changes`, so changes
made anywhere (curl, the REPL, Claude over MCP) show up as they land.

Reading needs nothing. To change anything, paste the token into the box at
the top; it is kept in the browser's localStorage and sent as a bearer
token. Next to the box the page shows whether the server accepts it
(checked against `/api/token` as you type), and **Show** displays it as plain
text. The page is served by the API itself, so it is same-origin and only
reachable where the server is.

```sh
npm install
npx shadow-cljs watch app       # dev build with hot reload
# or: npx shadow-cljs release app   (optimized; what CI puts in the jar)
```

Tests: `npm test` runs the ClojureScript unit tests in Node. `npm run e2e`
drives the UI in headless Chrome against a running server with evolution on
(`BASE_URL` and `TOKEN` env vars, defaults `http://127.0.0.1:8080` and
`dev-token`); CI runs both. `node e2e/shots.mjs` (same variables, plus
`SHOTS`, a folder) takes screenshots of the canvas, the Environments panel
and the code view; CI keeps them as the `screenshots` artifact of each run,
for a look without a browser.

The simulation draws its luck from `gensymbiosis.life.rng`. The game stays
random, but tests that tick worlds wrap themselves in
`(use-fixtures :each (partial rng/with-seed 42))`, so they see the same
luck every run.

Then start the server (`(go)` in the REPL or `clojure -M:run`) and open
http://127.0.0.1:8080/ui/. The build writes to
`resources/public/ui/js/`, which git ignores; without it,
`/ui/` shows a note saying how to build. The UI build is optional for running
and testing the API locally. CI builds it before the uberjar, so the jar
always carries it.

# gensymbiosis

An experiment in a Clojure service that can be changed while it runs: from
the outside through its HTTP API, and from the inside through the REPL.

## Layout

```
gensymbiosis-api/
  src/gensymbiosis/
    main.clj            CLI entry point (-main)
    config.clj          aero config loading and validation
    system.clj          start/stop; the live Ring handler sits in an atom
    store.clj           core domain: one EDN state value, optionally file-backed
    evolve.clj          self-modification: a versioned "genome" of definitions
    evolve/guard.clj    reading and allowlist-checking incoming source
    http/router.clj     reitit router, malli coercion, OpenAPI
    http/handlers.clj   the app's own endpoints
    http/evolve_api.clj HTTP surface of the genome
    mcp.clj             MCP tools over the genome (transport-free)
    http/mcp_api.clj    POST /mcp, MCP's Streamable HTTP transport
  dev/user.clj          (go) (halt) (reset), plus live middleware changes
  resources/public/ui/  the web UI's page; the built JS lands in js/
gensymbiosis-ui/        ClojureScript UI (shadow-cljs, UIx), served at /ui/
infrastructure/         AWS CDK app (still an empty stack)
```

`store` and `evolve` depend only on Clojure itself; everything HTTP-shaped is
under `http/`.

## Running

```sh
cd gensymbiosis-api
clojure -M:test                 # tests
clojure -M:run                  # serve on 127.0.0.1:8080
clojure -T:build uber           # target/gensymbiosis.jar
```

From a REPL started with the `:dev` alias, `(go)` starts the server with the
`:dev` profile, where evolution is on and the token is `dev-token`.

Environment variables read by `resources/config.edn`: `PORT`,
`GENSYMBIOSIS_HOST`, `GENSYMBIOSIS_STATE_FILE`, `GENSYMBIOSIS_EVOLVE`,
`GENSYMBIOSIS_TOKEN`.

## Endpoints

| Method | Path | What it does |
|---|---|---|
| GET | `/openapi.json` | OpenAPI 3 description of everything below |
| GET | `/health`, `/echo` | liveness, request echo |
| POST | `/greet` | `{"name": "..."}` → greeting |
| GET/POST | `/state` | read or replace the whole state |
| GET | `/api/defs`, `/api/defs/{name}` | the genome, with every version's source |
| PUT | `/api/defs/{name}` | `{"source": "(fn [input] ...)", "examples": [...]}` → new active version |
| POST | `/api/defs/{name}/rollback` | previous version becomes active |
| GET | `/api/log` | every change, oldest first |
| GET | `/api/changes?after=n&wait=s` | long poll: changes after the first `n`, waiting up to `s` seconds (max 25) |
| GET | `/ui/` | the web UI |
| GET/POST | `/x/{name}` | call a definition |
| POST | `/mcp` | MCP server for agents (see below) |

A definition is one Clojure form that evaluates to a function of one
argument. It receives `{:query-params {...} :body <json> :state <state>}`
(all map keys as keywords) and returns data, which is sent back as
`{"result": ...}`.

A PUT can carry up to 50 `examples`, each `{"input": ..., "output": ...}`.
The new version only goes live if it returns every `output` for its `input`,
compared as JSON (so `:ok` and `"ok"` are equal). Otherwise the PUT answers
400 with the failures, and the active version stays as it was. Examples are
kept with the version they passed for.

```sh
curl -X PUT localhost:8080/api/defs/hello \
  -H 'Authorization: Bearer dev-token' -H 'Content-Type: application/json' \
  -d '{"source": "(fn [{:keys [query-params]}] (str \"Hello, \" (:name query-params \"world\")))",
       "examples": [{"input": {"query-params": {"name": "Dan"}}, "output": "Hello, Dan"},
                    {"input": {}, "output": "Hello, world"}]}'
curl 'localhost:8080/x/hello?name=Dan'
```

## Web UI

A small ClojureScript app at http://127.0.0.1:8080/ui/ for watching and
poking at the genome: list definitions and every version, call one, define a
new version with examples (failing examples are shown in a table), roll back,
and follow the change log live. It long-polls `/api/changes`, so changes
made anywhere (curl, the REPL, Claude over MCP) show up as they land.

Reading needs nothing. To change anything, paste the token into the box at
the top; it is kept in the browser's localStorage and sent as a bearer
token. The page is served by the API itself, so it is same-origin and only
reachable where the server is.

```sh
cd gensymbiosis-ui
npm install
npx shadow-cljs watch app       # dev build with hot reload
# or: npx shadow-cljs release app   (optimized; what CI puts in the jar)
```

Then start the server (`(go)` in the REPL or `clojure -M:run`) and open
http://127.0.0.1:8080/ui/. The build writes to
`gensymbiosis-api/resources/public/ui/js/`, which git ignores; without it,
`/ui/` shows a note saying how to build. The UI build is optional for running
and testing the API locally. CI builds it before the uberjar, so the jar
always carries it.

## Driving it from Claude Code (MCP)

`/mcp` speaks the Model Context Protocol over Streamable HTTP (JSON
responses, no event stream). It offers six tools: `list_definitions`,
`get_definition`, `define` (with `examples`), `call`, `rollback` and `log`.
Tool failures such as a failing example or a guard rejection come back as
tool errors the agent can read and fix. Every change is logged with author
`mcp`.

1. Start the server with evolution on and a token of your own:

   ```sh
   export GENSYMBIOSIS_TOKEN=$(openssl rand -hex 24)
   GENSYMBIOSIS_EVOLVE=true clojure -M:run
   ```

   From the REPL, `(go)` does the same with the token `dev-token`.

2. In another terminal (same `GENSYMBIOSIS_TOKEN`), register it with
   Claude Code:

   ```sh
   claude mcp add --transport http gensymbiosis http://127.0.0.1:8080/mcp \
     --header "Authorization: Bearer $GENSYMBIOSIS_TOKEN"
   ```

   Or check in a project-level `.mcp.json`, which reads the token from the
   environment:

   ```json
   {"mcpServers": {"gensymbiosis": {"type": "http",
                                    "url": "http://127.0.0.1:8080/mcp",
                                    "headers": {"Authorization": "Bearer ${GENSYMBIOSIS_TOKEN}"}}}}
   ```

3. In Claude Code, `/mcp` should list gensymbiosis as connected. Then ask
   for something like "define `word-count` that counts the words in the
   body's text, with three examples, and call it on this paragraph".

`/mcp` needs both evolution on and the token, even for read-only tools, and
answers 403 to requests whose `Origin` header isn't localhost, so a web page
can't reach it through your browser.

## Safety

Changing the genome means compiling code that arrived over HTTP. So:

- Evolution is **off** unless `:evolve :enabled?` is true, and the server
  refuses to start with it on and no token set. Writes need
  `Authorization: Bearer <token>`.
- The server binds to `127.0.0.1` unless told otherwise.
- Source is read with `*read-eval*` off and checked against an allowlist of
  pure `clojure.core`, `clojure.string` and `clojure.set` functions. Interop,
  `eval`, I/O, `def`, vars and refs are rejected.
- Evolved functions only see data (never the request or the store) and get
  a time limit per call.

This is a guard rail, not a sandbox. A form can still loop forever or eat the
heap, the JVM cannot kill a thread that ignores interruption, and an allowlist
on symbols may have holes. Treat an enabled server as running code from
anyone who holds the token.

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
    db.clj              XTDB over the Postgres wire protocol: an append-only journal
    journal.clj         recording the genome, the world and the page to XTDB, replaying on start
    page.clj            the canvas page's shared program; code pushed to pages, reports back
    world.clj           hosts and computer viruses: the world that runs on the server on its own
    playground.clj      where code sent to the server is eval'd, and its helpers
    evolve.clj          self-modification: a versioned "genome" of definitions
    evolve/guard.clj    reading and allowlist-checking incoming source
    habitat.clj         a live world shaped by two definitions (core.async loop)
    starters.clj        loading the ready-made definitions in resources/starters
    http/router.clj     reitit router, malli coercion, OpenAPI
    http/handlers.clj   the app's own endpoints
    http/evolve_api.clj HTTP surface of the genome
    mcp.clj             MCP tools over the genome (transport-free)
    http/mcp_api.clj    POST /mcp, MCP's Streamable HTTP transport
    http/habitat_api.clj  the habitat's WebSocket and REST endpoints, starters
    http/page_api.clj   the page's WebSocket (code both ways), /api/page, /api/eval
  dev/user.clj          (go) (halt) (reset), plus live middleware changes
  resources/public/ui/  the web UI's page; the built JS lands in js/
gensymbiosis-ui/        ClojureScript UI (shadow-cljs, UIx), served at /ui/
  src/gensymbiosis/ui/page/  the canvas: SCI program, DataScript world, Pixi, Tone, code view
shared/gensymbiosis/page/  used by both: cells.cljc (the program as data), known_good.sci
shared/gensymbiosis/life/  used by both: dna.cljc (byte genomes, ribosome, assembler, mutation), cpu.cljc, modules.cljc (starter genomes), genes.cljc (enzymes as transducers), schema.cljc (malli)
docker-compose.yml      XTDB, and optionally the app (profile `app`)
Dockerfile              the app as one image: UI build plus uberjar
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
`GENSYMBIOSIS_TOKEN`, `GENSYMBIOSIS_ALLOWED_ORIGINS`, `GENSYMBIOSIS_DB_URL`,
`GENSYMBIOSIS_NREPL_PORT`, and the logging ones under
[Logs, traces and metrics](#logs-traces-and-metrics).

### Connecting your editor (nREPL)

To work on the running server from Emacs with CIDER (or Calva, Conjure,
anything that speaks nREPL), start it with the `:nrepl` alias and a port:

```sh
GENSYMBIOSIS_NREPL_PORT=7888 clojure -M:nrepl:run
```

The server then runs nREPL with the cider-nrepl middleware and writes
`.nrepl-port` in `gensymbiosis-api/`, so `M-x cider-connect-clj` from a file
in that folder offers it (or give `localhost` and `7888`). nREPL only ever
listens on 127.0.0.1, whatever `GENSYMBIOSIS_HOST` says, because whoever
connects can run any code at all. It's off unless the port is set, and
without the `:nrepl` alias the server just logs a warning. Under WSL2,
Emacs inside WSL reaches it as `localhost`.

Once connected, `(in-ns 'gensymbiosis.playground)` gives you the same
helpers as the server tab: `(help)`, `(census)`, `(organisms)`,
`(release! ...)` and the rest, on the live system. The `:dev` REPL
(`(go)`, `(reset)`) is still the way to work on the code itself.

### Logs, traces and metrics

Logging goes through [Telemere](https://github.com/taoensso/telemere).
Jetty's SLF4J lines and `clojure.tools.logging` calls are routed into it too,
so everything comes out of one place, on stdout, in one of two formats:

| Variable | Values | Default |
| --- | --- | --- |
| `GENSYMBIOSIS_LOG_FORMAT` | `pretty`: one readable line per event, coloured by level. `json`: one JSON object per line. | `pretty` (`json` in docker compose) |
| `GENSYMBIOSIS_LOG_COLOR` | `auto` (colour in a terminal, and not when `NO_COLOR` is set), `always`, `never` | `auto` |
| `GENSYMBIOSIS_LOG_REQUESTS` | `true` logs a line per HTTP request | `false` |
| `GENSYMBIOSIS_OTEL` | `true` also sends logs, traces and metrics over OpenTelemetry | `false` |

A pretty line reads `16:18:51.724 INFO  gensymbiosis.system gensymbiosis
listening on 0.0.0.0:8080`, with the event's data after it and the cause chain
under an error. The same keys can go under `:telemetry` in `config.edn`.

With `GENSYMBIOSIS_OTEL=true`, the standard OpenTelemetry variables apply:
`OTEL_EXPORTER_OTLP_ENDPOINT` (default `http://localhost:4318`),
`OTEL_SERVICE_NAME` (default `gensymbiosis`), `OTEL_EXPORTER_OTLP_PROTOCOL`
(default `http/protobuf` here), `OTEL_METRIC_EXPORT_INTERVAL`
(default 10000 ms here) and the rest. What goes out:

- **Traces:** a span per HTTP request, named by route (`GET /api/life`).
- **Metrics:** `gensymbiosis.http.requests` and `gensymbiosis.http.duration`
  by method, route and status, and gauges per world for hosts, infected,
  recovered, viruses and tick.
- **Logs:** every log line, as an OpenTelemetry log record.

To look at it locally, start Grafana's all-in-one OpenTelemetry image
([grafana/otel-lgtm](https://github.com/grafana/docker-otel-lgtm): Grafana,
Prometheus, Tempo, Loki and a collector in one container, meant for
development, not production):

```
docker compose --profile observe up -d lgtm
GENSYMBIOSIS_OTEL=true clojure -M:run
```

Then open http://localhost:3000 (admin / admin) and the **gensymbiosis**
dashboard: infected robots, hosts and viruses by world, requests per second
and p95 latency by route, and the logs. Traces are under Explore, Tempo. With
the app in compose too, `GENSYMBIOSIS_OTEL=true docker compose --profile app
--profile observe up -d --build` points it at the `lgtm` container.

**On AWS.** Nothing in the code changes, only the environment:

- On ECS, set `GENSYMBIOSIS_LOG_FORMAT=json` and use the `awslogs` log
  driver. Each line lands in CloudWatch Logs as JSON, so Logs Insights can
  filter on `level`, `ns` or any key in `data`.
- For traces and metrics, point `OTEL_EXPORTER_OTLP_ENDPOINT` at a collector.
  On one small machine that can be the same `grafana/otel-lgtm` container
  (behind a password, not on the open internet). In AWS's own tools, the
  usual route is the AWS Distro for OpenTelemetry (ADOT) collector as a
  sidecar, sending traces to X-Ray and metrics to CloudWatch or Amazon
  Managed Prometheus.

Two caveats. Telemere calls its OpenTelemetry handler experimental. And
the dashboard uses the metric names this collector version gives them in
Prometheus (`gensymbiosis_world_hosts`, `gensymbiosis_http_requests_total`,
`gensymbiosis_http_duration_seconds_bucket` and so on); another collector or
version can name them differently. CI checks that they arrive, that
Grafana's query for a panel returns them, and that request spans reach
Tempo.

### Keeping things in XTDB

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

### Running under WSL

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
| GET | `/api/token` | `{accepted, changes}`: does the server take your bearer token, and does it allow changes at all |
| GET | `/api/log` | every change, oldest first |
| GET | `/api/changes?after=n&wait=s` | long poll: changes after the first `n`, waiting up to `s` seconds (max 25) |
| GET | `/ui/` | the web UI |
| GET | `/api/starters` | ready-made definitions to load |
| POST | `/api/starters/{name}/load` | load one (token) |
| GET | `/api/habitat` | the habitat now: world, rendered view, last error |
| POST | `/api/habitat/events` | queue an event for `habitat-step` (token) |
| PUT | `/api/habitat/world` | replace the world (token) |
| GET | `/api/habitat/ws` | WebSocket: snapshots out, events in (see below) |
| GET | `/api/page` | the canvas page's shared program (cells as EDN text) |
| PUT | `/api/page` | `{"cells": "<EDN>"}` → every open page runs it (token) |
| POST | `/api/page/reset` | known-good program, server loops stopped (token) |
| GET | `/api/environments` | every environment: about, params, census, links out; and which one the canvas shows |
| POST | `/api/eval` | `{"code": "..."}` → real `eval` on the server (token) |
| GET | `/api/page/ws` | WebSocket: code both ways (see "Code both ways") |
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

## The canvas

`/ui/` opens on a canvas that runs its own code. The page's program is a
handful of cells of Clojure, evaluated in order by
[SCI](https://github.com/babashka/sci) in the browser. Its world is a
[DataScript](https://github.com/tonsky/datascript) database, PixiJS draws
it, and Tone.js plays the notes it asks for once you press Sound on.
The world the canvas shows makes a few sounds of its own too: a falling
chord at nightfall, a rising one at dawn, a run of high notes when it
learns a word in its dreams, and a low note when many robots fall ill at
once.

The program defines a few names the page looks for: `schema`, `controls`
(the sliders), `(setup settings)`, `(step db frame)` and `(tap db frame)`,
which return DataScript transactions (and optionally notes), and
`(draw db frame)`, which returns shapes as plain maps. The `about` cell
spells out the details.

**Code** opens the code view: one tab per cell, in CodeMirror. Change a
cell and press Apply (or Ctrl/Cmd-Enter); the program is re-evaluated and
the world carries on. If a cell doesn't evaluate, or a hook throws while it
runs, the error shows on that cell and the page goes back to the last
version of that hook that ran cleanly. A render error anywhere on the page
lands in an error boundary with a way back. Drag the code view's left edge
to resize it.

**Pixels** (on by default, kept in the browser) draws the canvas at about
384 pixels across, scaled up without smoothing, for a 16-bit look. The
setting is space: each environment has a floor drawn from its own seed
(`gensymbiosis.life.sprites/backdrop`): deck plates and windows on the
home station, sea and jungle on the marsh planet, ice and craters on the
highlands moon, open space for any other. Portals are wormholes, a link
between portals is a shuttle route with a shuttle on it, robots are
sprites built from their genome's body-part proteins (masks per part,
mirrored, filled from a random seeded by the genome's bytes, in their
family's colours, with lights for their state; infected ones glitch) and
viruses are small flickering packets. A shape can be a `:sprite` (see the
about cell), and the program sees `life/sprite` and `life/backdrop`.

**Reset** goes back to the known-good program in
`shared/gensymbiosis/page/known_good.sci` and starts the world over.

The workbench (definitions, starters, the habitat, the log) is the other
tab.

## Code both ways

The canvas page keeps a WebSocket to the server (`/api/page/ws`). Code and
data cross it as EDN text, so a form is just data until someone evaluates
it. With the token entered at the top, the toolbar says **linked**;
without it, **watching**.

- **One program, shared.** The server keeps the page's program (in XTDB
  too, when there is one). Every page runs it. With the token, Apply sends
  your edit to the server and every open page picks it up; Reset resets
  them all. Without the token your edits stay in your browser until the
  shared program next changes.
- **Page to server.** The code view's **server** tab sends Clojure to the
  server, which evaluates it with plain `eval` in
  `gensymbiosis.playground`. `(help)` lists the helpers: the habitat
  (`world`, `send!`), the genome (`defs`, `define!`), the page's program
  (`program`, `cell`, `set-cell!`), `page-eval!` to send a form to every
  open page, `on-report!` to answer what pages report, `every!` and
  `stop!` for loops, and `nudge` to change one number in some source. The
  same goes for `POST /api/eval` and the MCP `eval` tool, so an agent can
  join in. Results come back pretty-printed. The editor sends a form at a
  time, as CIDER does: **Ctrl/Cmd-Enter**, **C-M-x** or **C-c C-c** send the
  top-level form at the cursor (or the selection), **C-c C-e** the form
  just before the cursor, and **Shift-Ctrl/Cmd-Enter** or **Send to
  server** everything. The form sent flashes. (The first Ctrl-c of a chord
  is left to the browser, so copying still works.) For a real editor, see
  [Connecting your editor](#connecting-your-editor-nrepl).
- **Server to page.** What `page-eval!` sends, each page evaluates with SCI
  in its running program, so it can call the program's own functions and
  even redefine `draw` or `step` (until the program next loads). The
  program reaches back through `page/...`: `page/db`, `page/set-setting!`,
  `page/cell`, `page/set-cell!`, `page/send!` (code for the server),
  `page/report!` (data for the server's reflex), `page/every!` and
  `page/log!`.

That is enough for loops. The server tab has examples to start from: a
heartbeat that recolours every page, code that drifts as the server nudges
its numbers, an echo between the page's mote count and the server, a
takeover of `draw`, and an ouroboros where the page sends its own draw cell
to the server to be nudged and sent back. Pushes, sends and socket messages
are rate-limited, a hook that breaks falls back to the last one that
worked, and Reset (or `(reset-page!)`) stops the server's loops and every
page's timers.

## Portals

The canvas has portals: a big ring (the mouth) and a small ring (the far
side), with a faint line between them. A mote that drifts into a mouth
leaves the page, travels to the server as EDN, goes through the portal's
function, and comes out of the far side in every open page, changed, a
moment later. A portal can lead into another, so chaining portals composes
their functions (up to six hops; a loop stops when it comes back round).

- **What a portal is.** A function of `{:keys [mote past portal]}` that
  returns a mote, a vector of motes, or nil (swallowed). It is checked by
  the same guard as genome definitions (pure functions on data), so any
  page may throw motes in but only the token can change what a portal does.
- **What travels.** A mote is a map: `:r`, `:hue`, `:vx`, `:vy`, and
  optionally `:notes` (a melody it sings, a note per bounce), `:form` (a
  little program, `(fn [t] {:r :hue :alpha})`, which the page compiles and
  runs every frame to make the mote pulse and shift), `:gen` and `:trail`.
- **Kinds.** `prism` (turns the colour), `transpose` (steps the melody up
  the scale), `reverse` (melody backwards, and back the way it came),
  `split` (one into two), `grow` (bigger, until it's swallowed), `breed`
  (gives a mote a program, or mutates the one it has: numbers drift,
  `sin` and `cos` swap, `+` and `-` swap) and `past` (sends out a mote that
  went through some portal at least 30 seconds ago, from memory and, with
  XTDB, from before a restart). Or write your own.
- **The server plays too.** While it's on (the checkbox in the portal
  list tab, or `(auto! true)`), every few seconds the server throws a mote from
  its memory, or a new one, through a random portal on its own.
- **Playing.** Drag a ring to move it. The code view's **portal list** tab
  lists the portals, adds and removes them, links one into another, and
  shows and edits each one's code. From the server tab: `(portal-list)`,
  `(portal-kinds)`, `(add-portal! "breed")`, `(connect! "p1" "p3")`,
  `(set-portal! id {:source ...})`, `(throw! "p2" [{:r 1 :hue 40}])`,
  `(auto! false)`. Reset brings back the two known-good portals (a prism
  and a transpose) with the server's play on.
- **Kept.** With XTDB, the set of portals is journaled whenever it changes,
  and the motes that go through are journaled in batches.

On the page, `step` throws motes by returning `:throw [{:portal id :motes
[...]}]`, and motes coming back arrive at the program's `emerge` hook; both
live in the known-good program's **portals** cell, so they can be rewritten
like the rest. Without a connection, motes come straight back out of the
far side unchanged.

## Hosts and viruses

The server keeps a world of living things that runs whether or not a page is
open: hosts, and computer viruses that infect them. It is a software
simulation, nothing more.

- **Genomes are bytes.** Hosts are robots and viruses are computer
  viruses, and each has a genome of bytes (0-255) that does nothing by
  itself. Each byte names one of about 40 opcodes, with many bytes to each
  opcode, laid out so that most single bit flips land on the same opcode or
  a related one (silent mutations). `start` and `stop` mark genes, some
  opcodes read the bytes after them as operands (so an insertion shifts the
  frame), and a few bytes do odd things: `halt` jams the reader, `skip`
  eats a byte, `echo` makes the last protein again. Bytes 240-255 are
  macros: `(macro reproduce 22)` expands into a whole gene before
  translation, like RNA processing. The world keeps its own macro table;
  two are written by hand for now.
- **The ribosome.** At birth a stack of transducers reads the bytes
  (decode, expand macros, translate genes) under a step budget and makes
  proteins. Three kinds: enzymes are the old gene vocabulary
  (`(map (+ 5))`, `(filter even?)`, `(tag odd? :virion)`...) chained to turn
  food into energy; structural proteins are body parts, receptors, virus
  coats, antivirus signatures, copy fidelity and integrase; program proteins
  run every tick on a tiny CPU each robot has, with registers and
  memory-mapped ports (`energy`, `food`, `crowd`... in; `eat`, `move`,
  `divide`, `shed`, `rest` out; `m0`-`m2` kept between ticks), under a step
  budget of its own.
- **Assembly.** `dna/assemble` turns mnemonics into bytes and
  `dna/disassemble` (or `listing`) goes back:
  `[(gene (map (+ 5))) (macro reproduce 22) (gene (part :wheel) (receptor 3))]`.
  The world starts from hand-written genomes built from modules
  (`gensymbiosis.life.modules`): hosts `tinker`, `drifter`, `warden`;
  viruses `worm` and `rootkit`. Anywhere a genome is asked for, hex, bytes,
  assembly or an old gene vector all work.
- **Living.** Every tick (half a second) each robot's programs run, then it
  gets a few numbers from its surroundings and runs them through its
  enzymes. Numbers that come out are food; bytes, proteins, CPU steps and
  moving cost energy; receptors help it feed but are how viruses get in.
  Dividing copies the bytes with mutation (bit flips, substitutions,
  insertions, deletions, duplications, inversions) and sometimes crossover
  with a neighbour where their sequences line up. Robots that starve or grow
  old die.
- **Infection (S/I/R).** A free virus whose coat fits one of a host's
  receptors (the same site or one bit off) splices its bytes into the
  host's genome at a gene boundary, unless the host carries an antivirus
  signature found in the virus. The infected host's ribosome now reads the
  virus's genes too: a `:virion` token or a `shed` from its program costs
  it energy and releases a new virus, which may pick up some of the
  host's bytes. Hosts recover (the viral bytes are cut out) and stay
  immune for a while, and remember viruses enough like the ones they've
  had. When things go quiet, a new virus spills over from the hosts' own
  genes, with a coat that fits them. Starters: `worm` (coat 3, sheds on
  odd numbers), `rootkit` (coat 5, integrase, a timed wake gene) and
  `phage` (coat 1, which fits most hosts, and a macro of its own).
- **Timed genes.** `(timer period jitter)` in a gene makes its proteins
  work only part of the time: for a sixth of every period x 16 ticks,
  shifted by up to jitter x 16 ticks per robot. With no jitter a whole
  lineage keeps time together. Drifters hibernate in season this way.
- **Latency.** A virus with integrase isn't cut out on recovery: it stays
  as a provirus, is passed on at division, and wakes up (the host is
  infected again) when one of its timed virion genes comes on, or now
  and then by itself (`:reactivation`). The census counts `latent` hosts.
- **Macros of their own.** A virus can carry macros, which the host's
  ribosome uses while it's infected (or holds the provirus), so one byte
  of the virus can stand for a whole gene. Each environment can read the
  macro bytes its own way too (`macros` in its namespace): on the
  highlands moon, `reproduce` doesn't divide when it's crowded, so the
  same migrant genome behaves differently there.
- **Through the portals.** While a page is open, now and then a host or a
  virus leaves the server's world through a portal and comes out on the
  canvas, drawn in its family's colour with a ring for its state (green
  susceptible, red infected, blue recovered); viruses are small squares. On
  the page, a virus that touches a susceptible host infects it. One that
  drifts into a portal's mouth goes back into the server's world. Ones left
  on the page when it closes are gone. The chart in the corner is the
  server's census.
- **Kept.** Lineage (who came from whom) is remembered, for family trees in
  Newick (`phylogeny`). With XTDB, the world is saved every minute and on
  shutdown, and comes back on start.
- **Playing.** From the server tab: `(census)`, `(organisms :kind :virus)`,
  `(organism "h12")`, `(strains)`, `(express '[(map inc) (tag even? :divide)] [1 2 3])`,
  `(disassemble "h12")`, `(assemble '[(gene (part :arm))])`, `(translate bytes)`,
  `(starters)`,
  `(phylogeny :virus)`, `(release! :virus '[(tag even? :virion)])`,
  `(vaccinate! "v40" 0.5)`, `(cull! "h12")`, `(life-params)`,
  `(set-life-params! {:contact 0.1})`, `(reset-life!)`. The page program
  sees the gene code as `life/...` and the census as `(page/census)`; its
  **life** cell can be rewritten like the rest. The canvas's Reset doesn't
  reset the server's world: `(reset-life!)` does.

### Names and profiles

Every robot is named at birth from its genome
(`shared/gensymbiosis/life/names.cljc`): two syllables and an ending, each
picked by one third of its bytes, so a mutation changes at most one part
and relatives sound alike (Tavo, Tavek, Tamek). A virus written in later
doesn't rename it, and the name travels with it through portals. The API
and MCP show it as `name`; ids (serials) stay on tree labels and in logs.

Click a robot on the canvas for its profile: a big portrait, its name,
serial, parent and age, how it's doing (healthy, infected or recovered, and
hungry or well fed), and up to three traits read from its genes, each with
the reason (hover it). **Rename** gives it a name of your own; renames are
kept in this browser, so each player has their own. Escape or × closes it.

## Environments

The world of hosts and viruses is one of several **environments**, each a
world of its own ticking on the server, with its own numbers and its own
food. The canvas pages show one of them, `home` to start with: its census
is the chart in the corner, and its organisms are the ones that come and go
through the portals. A fresh server also has:

- **marsh:** crowded and wet. Viruses meet hosts more than twice as often
  and last longer, and the food comes in small numbers (0 to 11), so hosts
  that add a lot to what they take do well.
- **highlands:** cold and sparse. Half the food, numbers that drift with
  four seasons of 50 seconds, and viruses that don't last.

**Links** carry organisms between environments, one way: a link from A to B
with rate r moves one host or free virus with chance r every half second.
Home and each starter are linked both ways (0.05 and 0.03), so lineages and
epidemics spread between places that select for different genomes. In a
first run here the marsh grew dozens of viral strains, many with long
genomes, while the highlands stayed nearly free of viruses: strains that
moved there from the marsh, even many at once, didn't take off.

Each environment is defined by a small Clojure namespace,
`gensymbiosis.env.<id>`, that you can rewrite while it runs (real eval,
token only). It may define:

```clojure
(def about "Warm and shallow: food from 5 to 14.")   ; a line saying what it's like
(def params {:contact 0.1 :virus-ttl 20})            ; overrides for (life-params)
(defn food [tick] (range 5 15))                      ; what it puts out each tick
```

Hosts take their batches from what `food` returns (whole numbers; without
it, 0 to 19 evenly). Rewriting keeps the organisms; a new environment
starts with the seed organisms, and each counts its ids from its own
million so migrants never collide. A definition that doesn't evaluate,
names an unknown parameter, or whose `food` doesn't return numbers within
200 ms changes nothing. At most 8 environments. With XTDB, definitions,
links and every world are saved with the hosts and viruses.

From the server tab: `(environments)`, `(environment "marsh")`,
`(define-environment! "reef" "(def params {:contact 0.2})")`,
`(link-environments! "home" "reef" 0.1)`, `(remove-environment! "reef")`,
`(census-everywhere)`, `(reset-environments!)`, and `(in-env! "marsh")` to
point `(census)`, `(organisms)`, `(release! ...)` and the other life helpers
at another environment. Over MCP: `environments`, `environment`,
`define_environment`, `link_environments`, `remove_environment`,
`show_on_canvas`, and an optional `env` on every life tool.

### The Environments panel

The canvas page has an **Environments** panel (top right; the toolbar
button hides it). It draws every environment as a circle sized by its hosts
and coloured from green to red by how many are infected, with an arrow for
each link, thicker the higher its rate, and a dot running along an arrow
whenever an organism moves. The dashed ring marks the one the canvas shows.
Pick one to see what it's like, its census and a chart of it lately
(susceptible, infected, recovered, free viruses), its commonest strains,
its food and overrides, and its links. With the token, **Show on canvas**
points every open page at it; `(show-on-canvas! "marsh")` on the server tab
and the `show_on_canvas` MCP tool do the same. The server sends the panel a
view of every environment each second, and the page's program can read it
too, as `(page/environments)`.

## Day, night and dreams

Every world has days: 192 ticks of light, then 64 of night (`:day` and
`:night`), so a day is 256 ticks and a robot's `clock` sensor (the tick,
mod 256) tells it the hour. At night only 85% of the nutrients come out
(`:night-food`), so robots that rest at night, or carry less, can do
better.

At each nightfall the world dreams. It looks over up to 60 of its robots'
genomes (`:dream-sample`) for the run of 2 to 6 whole instructions that
would save the most bytes as one macro opcode, much as DreamCoder and
Stitch look for common subprograms. A run may leave one operand open, so
`(cmpi 22)` and `(cmpi 30)` share a word, the open byte following the
opcode. A run's worth is roughly its description length saved:

    gain = uses x (bytes - 1 - holes) - bytes

and it must turn up in at least 3 genomes and save at least 12 bytes
(`:dream-gain`). The best becomes a new macro in a free slot (bytes 242 to
255), named with `gensym` (`dream16097`, say), and every robot that says
the run is rewritten to use it. What the robots make doesn't change (a
robot keeps its old genome if anything would), but their genomes get
shorter, which costs less energy to carry, and from then on a single
mutation can land on a whole word. With every slot taken, the least used
word is forgotten: written out again wherever it's said.

Words belong to the world that learnt them. A robot or virus leaving
through a wormhole has its world's words written out in full, so it means
the same thing where it lands, and it may be taught that world's words on
the next night. A virus that brings its own macro in a slot overrides the
world's word for the robots it infects.

In a few local runs of 2,560 ticks, dreaming worlds learnt 7 to 10 words,
and mean genome length fell from about 50 bytes to between 12 and 31. These were
two runs each, and infection moved around a lot between them, so this
needs a closer look.

The Environments panel shows night, a world's words and its last dream,
and the canvas darkens when night falls in the world it shows. The server
tab has `(dreams)` and `(dream!)`; over MCP, `dreams` and `dream`. The
pure part is `gensymbiosis.life.dream` (`best`, `compress`, `inline`).

### Paralogs

A duplicated gene is free to change, because its twin keeps doing the old
job. Words can be duplicated too. With `:paralogs` above 0, each nightfall
after the dream there's that chance that a learnt word is copied into a
free slot under a fresh gensym, and half the robots that say it switch to
the copy. The copy means the same, so nobody changes. Then each night, with
chance `:word-drift`, each copy has one of its fixed bytes changed, and
every robot that says it is read again. Originals never drift, so the old
meaning lives on in the robots that kept it while selection tries the new
one. Marsh has both on (0.5 and 0.3), and its panel shows the last copies
and drifts under its dream.

In five paired local runs of 3,000 ticks, most copies dwindled to a few
speakers or none, but in two runs one spread to nearly every robot. Worlds
with paralogs on held 66 to 86 robots in their last 1,000 ticks, against
40 to 75 without. That's suggestive, not settled.

### The dream world

DreamCoder trains on fantasies as well as real tasks: programs sampled
from its library and run to see what they do. With `:fantasies` above 0
(highlands has 8), each nightfall a world dreams up that many robots,
each a copy of one of its best robots with one of its learnt words
written in at a gene boundary and three times the usual mutations. They
run for `:dream-ticks` (60) in a world of their own, with no viruses,
beside as many replays of the best real robots. Each scores its energy
plus 20 for every child still alive. The best fantasy walks out into the
real world if it scored at least as well as the middle replay. The
panel says how the last night went, and the census counts `dreamt`
robots still alive.

In three paired local runs of 2,600 ticks from the starters, 9 fantasies
walked out of 10 nights. In one run 41 of the 75 robots alive at the end
descended from them; in the other two, 2 and none did. Robot numbers
didn't change in any clear way. Many nights both sides hit the energy
cap, so a fantasy that merely survives can walk out; scoring by children
alone might be a stricter test.

## The lab

The **Lab** tab is a repair bench. Pick an environment (and robots,
viruses or both) and it pulls a random sample of up to 60 organisms out of
the server's world, each with its sprite. Pick one and it's on the bench:

- **Firmware:** its genome as assembly, one instruction a line, ready to
  edit (hex or a vector of bytes work too). The sprite and everything below
  follow your edits.
- **Genome map:** the genome drawn the way a genome browser would: genes
  as arrow blocks on a line, pointing the way the ribosome reads, coloured
  by class (reproduction, coat or receptor, viral, timed, defence,
  behaviour, body, metabolism, and learnt dream words left outside any
  gene), with the gaps between them as bare line. Under it, one cell per
  byte in hex, aligned to the genes: operand bytes are grey, a tick marks
  where each instruction begins, and start and stop opcodes are boxed in
  green and red (▶ and ■), so each open reading frame runs from a green box
  to a red one. Pick a gene, or any byte, to see its assembly beside its
  bytes, line by line; hovering a line lights up its bytes in the track.
  There's one strand, so every arrow points right.
- **Genes:** an ORF finder and annotator: each gene with its bytes, what it
  makes and what that's for (digestion, reproduction, movement, body,
  receptor, coat, integrase, a timed gene...).
- **Distances:** each pulled organism shows its Mash distance from the
  genome on the bench (MinHash bottom sketches of 4-byte k-mers), so near
  relatives stand out.
- **Search sample:** BLAST style. Seeds are shared runs of four opcodes (so
  synonyms seed too); the 40 best-seeded genomes are lined up with
  Smith-Waterman, scoring the same byte 3, a synonym 2, a byte of the same
  opcode family 0 and anything else -2, with gaps -3. Each hit shows the
  alignment: `|` same byte, `:` synonym, `.` same family.
- **Binding:** how it meets the other side of the sample. For a virus, its
  coats against the receptors of the robots pulled; for a robot, its
  receptors against the viruses' coats. Each coat and receptor is a 4-bit
  site, drawn as a key over a lock: teeth where the coat has a 1, notches
  where the receptor has one, and shaded columns where they disagree. A
  coat binds if no more than the world's `fit-bits` columns disagree (no
  coat binds a robot with no receptors, and only that). The panel says how
  many of the sample it binds, grouped by site, and follows your edits, so
  changing a `(coat ...)` shows at once whom the virus can reach. Coats and
  receptors made on a timer aren't counted, and binding is only the first
  step: signatures and immunity can still keep a virus out.
- **Try in sandbox:** the server runs it for 300 ticks away from the world,
  a host alone, or five copies of a virus among a copy of the environment's
  robots, and the page draws hosts, infected, latent, free viruses and
  energy over time. Nothing leaves the sandbox.
- **Release into ...:** with the token, put it into that environment.

The analysis is `gensymbiosis.life.lab` (`annotate`, `genome-map`, `gene-class`, `sketch`, `distance`,
`align`, `alignment-text`, `search`), shared by the page and the server. The
server's side is `GET /api/lab/organisms`, `GET /api/lab/organism`, `POST
/api/lab/sandbox` and `POST /api/lab/release` (token), and over MCP the
`search` and `sandbox` tools, while `disassemble` now says what each gene is
for. The Workbench tab, for the server's own definitions, is still there.

**Tree** above the sample draws it as a family tree instead of a list:
UPGMA on the Mash distances between genomes, the root on the left, each
leaf the organism's picture and id (click one to put it on the bench).
Robots and viruses mostly form clumps of their own, and a virus that has
picked up robot genes can sit near robots.

Press **Listen** on the bench to hear the firmware as the ribosome reads
it, on a little square-wave chip: one note per instruction, the opcode's
family picking the note of a pentatonic scale, the upper half of a family
an octave up, instructions with operands held longer, start and stop in
the bass, macros high, and the bytes between genes rushed through quietly.
A silent mutation (a flip in the last two bits of an opcode) leaves the tune as it was.

While it plays, a ribosome (two subunits, large over small) moves along
the genome map in time with the notes, framing the bytes of each
instruction as it's read, and a line under the map says what the gene has
built so far: `(coat 3)`, then `(coat 3) (map (+ 2))`, and a program
protein growing one CPU instruction at a time. The ‹ and › buttons beside
Listen step the ribosome by hand, one instruction at a time, silently.
Listen reads the bytes as they come, one note per instruction before
macros are expanded, so a macro is one high note; what it expands to shows
in the proteins built.

### Classic viruses

The **classics** menu on the lab puts one of three hand-written viruses on
the bench, to try in the sandbox or release into a world. They're named
after Core War warriors, but what they do comes from biology:

- **imp:** greedy. Every positive number its host eats becomes a virion,
  where the worm takes only the odd ones.
- **dwarf:** a castrator. If it's spliced in after its host's own divide
  program it stops the host dividing, so the energy goes into virions, not
  children. Spliced in first, it does nothing.
- **gemini:** a hitchhiker. It never sheds; it writes itself into its
  host's genome and rides down to the children, waking now and then.

In three local sandbox runs of 400 ticks each, starting from a fresh home,
the imp kept 103 to 158 viruses about, against the worm's 54 to 121; the
dwarf took off in two runs and died out at once in the third; and the
gemini only ever reached 2 to 4 robots. On the server tab `(starters)`
includes them, and `gensymbiosis.life.modules/classics` has them with
their notes.

### Tournament

The lab's Tournament section duels the four classics and the worm against each other in a copy of one world's robots. Each game drops 20 of each virus into the copy (no free viruses already there, no spillover) and runs it, by default for 300 ticks, twice. A virus's score is how many free copies and infections of its family there are, on average, over the second half of the game; the family is every virus whose genome still holds at least half of the entrant's 3-mers, so picking up host bytes doesn't hide it. A side wins a game if it scores at least 1 and more than one and a half times the other side. The verdict names an outright winner, a rock-paper-scissors loop if there is one, or whoever won the most games.

It's also `POST /api/lab/tournament` with `env`, `runs` (1-4) and `ticks`. The world itself doesn't move.

Results are noisy. In the marsh one run gave a loop (imp beat worm, worm beat dwarf, dwarf beat imp), while others had dwarf beating imp and gemini losing most games, since it never sheds. Home and the highlands mostly ended in draws at zero: the highlands read classic coats in the ochre code. Running more games per pair helps less than you'd hope; the outcome turns on which robots happen to be near the start.


## The monitoring centre

The **Monitor** tab watches the environments the way a network operations
centre would: only through samples. Every round (half a second) each
robot has a chance (`rate`, default 5%) of being sampled; the result, infected
or not and the firmware of what's infecting it, comes back `delay` rounds
later (default 8), and the estimate of prevalence is made from the last
`window` rounds of results (default 10). So estimates are noisy and late,
and the page draws each world's estimate (solid) beside the truth (dashed).

Interventions cost points from a budget that refills each round (40 to
start, 1 a round, 200 at most):

- **Patch:** a signature update, so a share of a world's robots learn a
  strain (2 points plus 20 times the share).
- **Shut gate / Open gate:** close a wormhole link out of a world (3), or
  put it back (free). A throttle cuts one to a fraction (1).
- **Lock down:** contact in a world down to a fraction for some rounds
  (half a point a round for the share it cuts).

A controller can do it by itself. It lives in the namespace
`gensymbiosis.control`, editable on the page or over the API with the
token, and defines `(control observation knobs)`, which returns actions.
The observation it's handed is only what the samples say (estimates,
trend, the commonest strain seen, gates, budget), not the truth. Modes:

- **off:** you act by hand.
- **rules:** the controller runs with its knobs as set. The default one
  patches the commonest strain when a world passes `alarm`, shuts its gates
  past `gate-at`, opens them again below half the alarm, and locks it down
  past `lockdown-at`.
- **ultrastable:** Ashby's homeostat. When the worst estimate stays past
  the essential `limit` for `patience` rounds, the knobs are drawn again at
  random (a step of the uniselector) until a setting keeps it in bounds.

**Fog of war** makes the canvas page's Environments panel show only the
estimates: no true counts, every world the same size. For now it hides only
that panel; the canvas census chart, `GET /api/environments` and the MCP
tools still tell the truth.

In a run of 300 rounds (10 ticks each, sampling at 10%), marsh averaged
33% infected with no controller; the rules controller brought it to 6%
with no delay, 4% with a delay of 8 rounds and 15% with a delay of 30,
spending more the later its news came. One ultrastable run at delay 8
took a single uniselector step and sat at 29%, so the homeostat needs
tuning. These are single runs, so read them as a sketch.

Endpoints: `GET /api/watch`, `POST /api/watch` (scheme, fog, income, mode,
knobs, ultrastable; token), `POST /api/watch/intervene` (token), `GET` and
`PUT /api/watch/controller` (token), `POST /api/watch/reset` (token). Over
MCP: `watch`, `intervene`, `set_watch` and `define_controller`. The settings
are saved with the rest of the state.

## The Red Queen and leaky patches

Two knobs from the research notes, for seeing how arms races and patches
shape the viruses:

- **Coat fit** (`:fit-bits`, default 1): how many of the 4 bits a virus's
  coat may differ from a robot's receptor and still get in. At 0 it's a lock
  and key, so robots and viruses can chase each other's sites round and
  round (the Red Queen); at 4 any coat fits any receptor. Set it per world
  in an environment's `params`, with `(set-life-params! {:fit-bits 0})` on
  the server tab, or with `life_params` over MCP.
- **Leaky patches**: a signature update is blocking by default (the robot
  is immune to the strain). A leaky one only stops the crash: the strain
  still gets in and copies itself, but making virions costs the robot no
  energy, so it lives to spread it. With Marek's disease, leaky vaccines let
  the harshest strains spread. Switch it on the Monitor tab (Leaky patches),
  with `{"patch": "leaky"}` on `POST /api/watch`, `set_watch` over MCP, or
  `(vaccinate! v 0.5 :leaky)` and `vaccinate` with `leaky` for one go.

The census now counts `shed`, the virions made in the last tick, which the
Environments panel shows. In a few local runs the leaky patch made no clear
difference yet: robots make at most one virion a tick (`:max-virions`), so
there's little room for a harsher strain, and runs varied a lot. Raising
`:max-virions` is the next thing to try.

### The Red Queen chart

Under each world's line chart on the Environments panel there's a striped
strip: above, the receptor sites the robots carry; below, the coats the
free viruses wear, over the last 1200 ticks (about 10 minutes) with a
point every 10 ticks, since arms races are slower than the line chart's
window. The same colour is the same site, and grey is none (a virus with no coat gets into a robot with no
receptors). A line under it says which receptor and coat are commonest,
whether they fit, and how often the commonest coat changed. The census
has `:receptors` and `:coats` too.

In one 2000-tick run of marsh with `:fit-bits 0`, the chase showed: the
robots moved from receptor 5 to 3 to 13 and the viruses' commonest coat
followed them from 3 to 1 to 3 to 13. Then most robots dropped their
receptors altogether and the viruses dropped their coats after them,
until the robots took up receptor 8 and, with the viruses still coatless,
infection fell to nothing. With the default `:fit-bits 1` the commonest
coat changed more often (29 times against 12) but chased less clearly,
since a near miss gets in anyway.

## Awareness and deep scans

Two more ideas from the research notes, both on the Monitor tab:

- **Awareness**: robots keep apart by themselves as the infection they hear
  about rises. Each round, contact in a world is cut by
  1 - 1/(1 + (p/threshold)^k), where p is what the lab reports (or, with
  `source` set to `truth`, the true share). Robots tire of it: while they
  keep apart the threshold creeps up by `fatigue` a round, and it comes back
  down when they stop. Because the lab's numbers are late, this can swing
  back and forth. The default is off, with threshold 0.2, k 2 and fatigue
  0.002; switch it on with the Awareness box, `{"awareness": {"on": true}}`
  on `POST /api/watch`, or `set_watch` over MCP. Each world's card shows
  how far its robots are keeping apart.
- **Deep scans**: routine samples no longer see a virus asleep in the
  firmware (a provirus). A deep scan takes `n` robots apart (default 10):
  they're lost, but the results are back at once and show sleepers too. It
  costs 1 + 0.5 x n. Use the Deep scan button on a world's card, or
  `{"do": "deep-scan", "env": "marsh", "n": 10}` with `intervene`.

In six local runs of 300 rounds the results were noisy. With awareness on,
marsh's average infected share ranged from 0.09 to 0.29 (off: 0.22 and
0.32), and fatigue had pushed marsh's threshold to about 0.6-0.8 by the end,
so its robots had mostly stopped keeping apart.

## The pain signal

Stafford Beer's Viable System Model has an *algedonic channel*: a pain
signal that skips the usual reporting and goes straight to the top. Here
it skips the samples, their delay and the controller. Tick **Pain signal**
on the Monitor and, whenever the share of robots that are really infected
somewhere rises by more than the **Pain jump** (0.15 by default) over three
rounds, that place is locked down at once, for free, for 15 rounds. It
says where it hurts, not which strain, so it can't patch anything; it only
buys time. Alarms show in red in the log, and custom controllers see each
world's `:pain` in the observation.

In three paired runs of 500 rounds from the starters, with nothing else
switched on, the pain signal cut the mean infected share from 0.21-0.31
to 0.12-0.22 and the worst peak from 0.33-0.71 to about 0.23, with 3 to 9
alarms per run. Over `set_watch` it's `{"algedonic": {"on": true, "jump":
0.15, "span": 3, "factor": 0.3, "rounds": 15}}`.

Beer's channel also escalates: if nothing lower down fixes the pain, it
goes higher. Add `"escalate": true` and a place that hurts again within 15
rounds of its lockdown lifting locks every world down, and the log says
so in red. It's off by default because it didn't help. In three paired
runs of 500 rounds with the pain signal on, escalation fired 9 or 10
times per run, the mean infected share went from 0.006-0.11 to 0.08-0.21,
and the worlds held about 140 robots rather than 146-172. Locking worlds
that weren't hurting cost robots and bought nothing. A world that keeps
hurting probably needs a patch, not more lockdown.

## Coordination

Beer's System 2 is coordination: it damps the oscillation between parts
that each act sensibly on their own. Here the parts are the gates. Tick
**Coordinate gates** on the Monitor and a gate the controller has just
shut, opened or throttled holds for 10 rounds before the controller may
change it again; the controller's attempts in that time are refused and
counted as held back. A change you make by hand on the panel isn't held.
Whether coordination is on or not, the knobs line counts gate flaps: a
gate changed again within 10 rounds of its last change.

It's off by default, because there was little to damp. In three paired
runs of 500 rounds, the rules controller flapped a gate 1 or 2 times per
run (its gates shut above 45% and open below 15%, which is already a wide
gap), and the ultrastable controller never did. With coordination on, the
ultrastable controller was held back 35 to 325 times, mostly from
reopening gates, and the mean infected share was 0.11-0.18 against
0.06-0.16 without. A controller you write yourself, with a narrow gap
between shutting and opening, is where it should earn its keep.

## The dose rationer

Beer's System 3 hands out resources to the operating units. Tick **Ration
doses** on the Monitor and the centre's income is shared out between the
worlds every round: each gets an allowance that fills with its share,
which goes by how infected it's reported to be, plus a floor of 0.1 so a
quiet world still gets a little. The controller can't spend more on a
world than its allowance (a gate counts against the world it leads out
of); a refused action is counted as rationed. A hand on the panel isn't
rationed, and the knobs line shows each world's allowance.

It's off by default, because it did harm. In three paired runs of 500
rounds with the rules controller on, the mean infected share was 0.01-0.16
without it and 0.09-0.29 with it, worse in two of the three, and the
controller was refused 59 to 117 times. Sharing by reported need starves
the place where the next outbreak starts: by the time its samples show
the infection, its allowance is small and the patch it needs waits.
Rationing by what's coming (a forecast, or the trend) rather than what's
been reported might do better; that's a controller to write.

## Random audits

Beer's System 3* is the sporadic audit: now and then the centre goes and
looks for itself, so it can tell whether the reports it lives on are
honest. Tick **Random audits** on the Monitor and every 10 rounds the
centre pays 2 points to count every robot in one world picked at random,
there and then, with no delay. The count is filed with the samples, so a
stale or unlucky estimate there jumps towards the truth, and the log says
what was reported and what was really there.

In three paired runs of 500 rounds with the rules controller on, the
audits found the reports 4 to 9 points off on average and brought the
average error of the estimates from 4.5-6.9 points down to 4.5-5.7. They
didn't clearly change how many robots were infected: one audit every 10
rounds is a small share of what the controller sees. Over `set_watch`
it's `{"audit": {"on": true, "every": 10, "cost": 2}}`, and the
scoreboard races it as its own setup.

## The variety ledger

Ashby's law of requisite variety says only variety in the responses can
absorb variety in the disturbance. The Monitor tab keeps that ledger per
world, over the last 40 rounds, in bits (Shannon entropy):

- **Threats**: the kinds of virus seen in samples. Mutants that make the
  same proteins count as one kind.
- **Responses**: the kinds of response made there. A signature counts once
  per strain, a gate or throttle once per link, a lockdown or deep scan once.
  Doing the same thing again adds nothing.
- **Gap**: threats minus responses. The law says the outcome can't be held
  steadier than this, so above zero the regulator is outmatched.
- **Wobble**: how much the estimate moved, counted in tenths.

The same numbers are in `GET /api/watch` (each world's `variety`). In four
local runs of 200 rounds, marsh showed 11 to 21 kinds of threat (2.4 to 3.9
bits). With no controller its gap was the whole 2.4 to 3.3 bits; the rules
controller made 2 or 3 kinds of response there (0.9 to 1.6 bits) and still
left a gap of about 2.3 bits. One signature at a time can't keep up with a
swarm of mutants, which is the point Ashby would make.

## The scoreboard

The research doc's "model badge": race the ways of running the centre
against each other. A setup is the controller's mode plus whichever of
awareness, the pain signal and leaky patches are on, like `rules + pain`.
Every round, the true share infected (averaged over the worlds) and the
points spent go to the current setup's row. The **Scoreboard** on the
Monitor lists the setups best first, in bold the one running now, and
once two have 20 rounds or more it names the leader. Change the
controller or the switches and the next rounds count for the new setup;
resetting the watch clears it. The rows are in `GET /api/watch` as
`:scores`, so an agent can race controllers too.

It compares setups run one after the other, on worlds that change
underneath them, so a lead over a few dozen rounds is a hint, not a
result. Five futures and sweeps are the fairer tests.

## Ultrastable robots

The Monitor's ultrastable controller is Ashby's homeostat from the top
down. This is the same idea from the bottom up: a robot whose essential
variable (here, how much of what it takes in is food) stays out of bounds
starts to shake its own parameters, which for a robot are its genes.

Every robot carries a stress level. Each tick that less than `stress-at`
(default half) of the numbers it took were food, it rises; otherwise it
fades. When a stressed robot divides, its child mutates up to
1 + `stress-mutation` times as much as usual. The default `stress-mutation`
is 0, so nothing changes unless you turn it up; the census counts
`stressed` robots either way, and a sweep can try `stress-mutation`.

So far it shows no clear effect. In six local runs where the food moved
out of reach after 400 ticks, worlds with `stress-mutation` 4 averaged 43
to 83 robots over the last 600 ticks and worlds with 0 averaged 60 to 83,
which is within the noise.

## Cycle theft

Set `:cycle-theft` above 0 and an infected robot's virus takes a share of its CPU every tick: that share of `:cpu-budget` for a virus as long as the longest a virus can be (48 bytes), and less for a shorter one. The robot's firmware runs on what's left, and the robot still pays for the stolen steps. The stolen steps make virions: one more, as often as the share taken. This is virulence as cycle theft, one of the research doc's ideas, and it's free to evolve, because a virus's length changes as it picks up host bytes and mutates.

When it's on, the Environments panel shows the share of CPU stolen from infected robots and how long free viruses are, on average, and `cycle-theft` can be swept. It's off everywhere by default.

In two runs of 2400 ticks of the marsh each, free viruses ended at 31 bytes with theft at 0.01, at 45-47 bytes with theft at 0.5 and at 34-40 bytes with theft at 1. Theft at 0.5 or 1 also kept far more free viruses about (230-290 against 15-150) and the robots a little fewer. So viruses do get greedier when greed pays, though at full theft they stopped short of the longest; two runs can't say whether that's real.

## The slicer

Tierra's slicer hands out CPU time by size. Set `:slicer` to k and a
robot's CPU budget each tick is `:cpu-budget` times (its genome bytes /
32) to the power k, capped at four times `:cpu-budget`: at 1 a robot twice
the size gets twice the steps, so a long genome isn't held back by
running out of CPU; at 0, the default, everyone gets the same. It can be
swept.

In two runs of 2400 ticks at each of 0, 1 and 2, mean genome sizes were
all over the place (6 to 81 bytes) with no clear trend, and at 2 the home
station held fewer robots (41-47 against 64-89). Most robots' firmware is
short and stops well inside 64 steps, so more CPU rarely buys them
anything yet; a sum robot in the highlands is where it should matter.

## Parasites

As in Tom Ray's Tierra, some viruses can't copy themselves. A virus whose
own genes make no virions is a parasite: it can still get into a robot,
but it's only copied out again if the robot's firmware makes virions,
which in practice means a robot that also carries another virus, such as
an integrated rootkit. Parasites also arise by themselves, when a copy
loses its virion gene or swaps it for a host gene it picked up.

There's a fourth starter virus to show it: the **satellite**, which is a
coat (site 5, the rootkit's) and nothing else. The census counts
`parasites` (free viruses that can't copy themselves), the Environments
panel shows that number and tags parasite strains, and the Lab notes when a
virus on the bench is one. In two local runs of 3,000 ticks the parasites
died out in one and came to dominate the free viruses (118 of 145) in the
other.

## Five futures

How much does a world's future hang on small chances? In the Environments
panel, **Five futures** copies the picked world five times and runs each
copy 200 ticks ahead with its own luck, without touching the real world.
The five lines are the share of robots infected in each future. If they
stay close (a spread under 0.03 at the end) the panel says the futures
agree, under 0.1 that they differ, and above that that they scatter, which
is a sign the world sits near the edge of chaos.

The same thing is `POST /api/lab/forecast {"env": "marsh", "runs": 5,
"ticks": 200}` and the MCP tool `forecast`. Runs go from 2 to 8 and ticks
from 10 to 400.

## Bored antivirus

Gordon Pask's Musicolour got bored: a filter that kept firing raised its
own threshold and went quiet until it had rested. Set `:habituation` above
0 (with `life_params` or an environment's `params`) and the robots'
antivirus signatures do the same. Each time a signature stops a virus it
gets more bored, and fires with chance 1 / (1 + habituation x boredom);
boredom fades by `:boredom-decay` (0.02) each tick. So a strain that is
common can slip past signatures that were made for it, and a rare one
can't. The Environments panel says when a world's antivirus is bored. In
two local runs of 1,500 ticks at habituation 1 the worm got into the
signature-carrying wardens a little more often in one and no more in the
other, so the effect is small with the starters; it should matter more
once signatures are common.

## Sweeps

Five futures says how unsettled a world is now; a **sweep** says where it
tips. Pick a setting under the futures in the Environments panel (contact,
mutation, virus-mutation, fit-bits, recovery or virus-ttl) and press
**Sweep**: for each of a handful of values it runs four futures of a copy
of the world for 150 ticks, and draws a bar for the mean share infected,
with a line from the lowest future to the highest. The red bar is the
value whose futures scatter most, the closest to the edge of chaos. The
world itself isn't touched. The same is `POST /api/lab/sweep {"env":
"marsh", "param": "contact"}` (with `values`, `runs` and `ticks` if you
like) and the MCP tool `sweep`. In one local trial on a crowded world (five
futures at each value), the spread grew with contact, from 3% at 0.01 to 17% at 0.5.

## The bloom

Marsh grows its food in a Lenia bloom: a small continuous cellular
automaton (Chan's Lenia) on a 32 by 32 torus, in
`shared/gensymbiosis/life/bloom.cljc`. Each tick every cell moves towards
or away from life by a bell-shaped function of a ring-weighted average of
its neighbours, and a few patches of noise grow into drifting spots and
worms that cover about a fifth of the field. The world makes `bloom` (1.4
in marsh) numbers of food per unit of it, and each number eaten takes
`graze` / `bloom` of a unit off it, evenly, so the pattern keeps its shape
while it thins. A bloom eaten bare starts again from spores. With `bloom`
above 0, `nutrients` goes unused; set `bloom` to 0 for the old food.

The canvas draws it as a pale green wash over the floor (in the
known-good canvas program; a page with its own saved program needs Reset
to pick it up), and the panel shows its size beside the census.

Graze is a tipping point. In two local runs of 1,500 ticks each at marsh's
0.03, marsh held 60 to 108 robots with the bloom near full grown (about
205). At 0.06 the robots stripped it and starved: down to the minimum of 8
in both runs, averaging 37 and 11 robots, with the bloom at 106 and 34.
`graze` is one of the settings a sweep can try.

## Genetic codes

Each world can read a few bytes its own way, like mitochondria reading a
stop codon as an amino acid. The parameter `:code` picks one of
`dna/codes`: 0 is the standard table, 1 is **ochre** (named after the
recoded E. coli that turns away viruses), where the coat bytes 144-147
read as receptors, and 2 is **mirror**, where map-inc and map-dec swap.
The highlands start in ochre.

When a world changes its code, everything living there is recoded byte by
byte so it makes the same proteins as before, and robots and viruses born
there afterwards are written for the local code. Newcomers through a
portal aren't recoded, so a virus written in the standard code reaches the
ice moon with no coat and can't get into robots that have receptors. A
virus that already uses the other coat bytes (148-151), as the moon's own
do, gets through. In two local runs with a stream of viruses from a
crowded world, ochre cut the average number infected from about 11 to 4
in one, and made no difference in the other, where the viruses got
through anyway. The Environments panel names a world's code when it isn't
the standard one.

Code 3 is **marker**. It reads a spare `nop` (bytes 124-127) as `(mark k)`
and a spare `end` (232-235) as `(seek k)`, and `seek` jumps to just after
the next `(mark k)` in the program, wrapping round to the start. This is
Tierra's template addressing. A `(jmp -6)` counts instructions, so a
mutation that puts bytes into a loop sends it to the wrong place, while a
jump to a label still lands where it should. In the Lab, `(mark 5)` and
`(seek 5)` assemble only for a robot from a marker world. In four local
runs of 2,000 ticks, robots almost never evolved jumps of either kind (at
most 2 of about 70 robots had one), so this mostly matters for programs
written by hand or by dreams.

## Sums

As Avida pays its digital organisms for logic tasks, a world can pay its
robots for sums. At the end of each tick a robot's CPU memory is checked,
and a world pays the energy in its `reward-<task>` setting, every tick, to
each robot whose `m0` holds the answer:

- **echo**: this tick's `random` byte.
- **double**: twice the `random` byte (wrapping at 256).
- **sum**: `food` + `clock` (wrapping).

The rewards are 0 everywhere but the highlands, which pay 2 for `sum`: on a
cold moon with little food, a robot that can do sums can live on them. The
Environments panel says what a world pays for and how many robots are doing
one (the census's `solvers`); an organism's `solved` lists its tasks.

Nobody evolves it from scratch. In local runs of 3,000 to 4,000 ticks with
every reward at 3, no robot ever wrote to `m0`, and the odd one that
matched did so by chance. A robot written for it takes over, though. This
one, released six times into the highlands, filled the moon to its cap of
200 within 300 ticks in both of two runs, nearly all of them doing the sum;
with no reward the same six died out:

```clojure
[(map (+ 5)) (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide))
 (program (ld food) (add clock) (st m0)) (part :wheel) (receptor 3)]
```

Paste it into the Lab, or `POST /api/lab/release` with
`{"kind": "host", "env": "highlands", "genome": "<that text>"}`.

## The habitat

A small world that lives on the server and is shaped by two definitions you
(or Claude) can rewrite while it runs:

```clojure
habitat-step  (fn [{:keys [world event]}] new-world)
habitat-view  (fn [{:keys [world]}] hiccup)
```

Events queue on a core.async channel and one loop folds them into the world
with `habitat-step`. After every change `habitat-view` renders the world to
hiccup, which is just data, and the snapshot is broadcast (a core.async
mult) to every open WebSocket. The web UI draws that hiccup. Event
attributes in it carry data, not code, so
`[:button {:on-click {:type "inc"}} "+"]` sends `{"type": "inc"}` back to
`habitat-step` when clicked. The server's code writes the page, the page
writes the server's world, and either function can be rewritten mid-flight:
redefine `habitat-view` and every open page redraws.

If the world has a `:tick-ms`, a heartbeat sends `{:type "tick"}` that often
(50 ms at the fastest), so the world can change on its own, and a step can
speed it up, slow it down or stop it by changing `:tick-ms`.

The UI only draws a fixed set of HTML and SVG tags and attributes: no links,
scripts, raw HTML or styles that load anything.

**Starters** are ready-made sets of definitions in `resources/starters/`:
`counter` (the smallest habitat), `life` (Conway's Game of Life on its own
heartbeat), `garden` (plants whose colours drift from parent to seedling),
and `toolkit` (plain `word-count`, `shout` and `fizzbuzz`). Load one from the
UI, `POST /api/starters/{name}/load`, or the MCP `load_starter` tool. Loading
defines new versions, so `rollback` takes you back.

**The WebSocket** at `/api/habitat/ws` sends
`{"type": "snapshot", "version", "world", "view", "error", "genes"}` on
connect and after every change. Watching needs no token. To send, first send
`{"type": "auth", "token": "..."}` (browsers can't put headers on a
WebSocket, and a token in the URL ends up in logs), then
`{"type": "event", "event": {...}}` or `{"type": "world", "world": ...}`.
The upgrade goes through the same `Origin` check as `/mcp`, so another site
open in your browser can't connect.

Over MCP, `habitat` shows the world and view, `habitat_event` pokes it and
returns the result, and `set_world` replaces the world. So you can watch the
page while asking Claude things like "make the garden's flowers grow in
spirals" or "make Life's cells fade out over three generations".

## Web UI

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
cd gensymbiosis-ui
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

Then start the server (`(go)` in the REPL or `clojure -M:run`) and open
http://127.0.0.1:8080/ui/. The build writes to
`gensymbiosis-api/resources/public/ui/js/`, which git ignores; without it,
`/ui/` shows a note saying how to build. The UI build is optional for running
and testing the API locally. CI builds it before the uberjar, so the jar
always carries it.

## Driving it from Claude Code (MCP)

`/mcp` speaks the Model Context Protocol over Streamable HTTP (JSON
responses, no event stream). Its tools cover the genome of definitions
(`list_definitions`, `get_definition`, `define` with `examples`, `call`,
`rollback`, `log`), the habitat, server `eval`, and the world of hosts and
viruses (`census`, `wait`, `strains`, `sample`, `organism`, `express`,
`disassemble`,
`phylogeny`, `release`, `vaccinate`, `cull`, `life_params`, each with an
optional `env`) and its environments (`environments`, `environment`,
`define_environment`, `link_environments`, `remove_environment`, `show_on_canvas`), so an agent can
play epidemiologist: take swabs, sequence every case, read genomes, try one
on the bench, draw the virus family tree, intervene, and wait to see what it
did. `organism` also finds the recently dead (the last 500), with when and
why they died.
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

   Or use the repo's own `.mcp.json`, which reads the token from
   `GENSYMBIOSIS_TOKEN` (`dev-token` if unset). Claude Code asks once
   before it trusts a project's MCP server.

3. In Claude Code, `/mcp` should list gensymbiosis as connected. Then ask
   for something like "define `word-count` that counts the words in the
   body's text, with three examples, and call it on this paragraph".

**In Claude Code cloud sessions** the repo's SessionStart hook
(`.claude/settings.json`, `scripts/session-start.sh`) starts the server on
127.0.0.1 with evolution on, and waits for it, so `.mcp.json` gives the
session the tools natively. It only does this when `CLAUDE_CODE_REMOTE` is
`true`; set `GENSYMBIOSIS_AUTOSTART=1` to have it start the server in local
sessions too. The first start downloads dependencies, so Maven Central and
Clojars (repo.clojars.org) must be reachable. The log is
`/tmp/gensymbiosis-server.log`.

`/mcp` needs both evolution on and the token, even for read-only tools, and
answers 403 to requests whose `Origin` header isn't localhost, so a web page
can't reach it through your browser.

## Safety

**Server eval is real eval.** `/api/eval`, the page WebSocket's `eval`
and the MCP `eval` tool run any Clojure with the server's permissions: they
can read and write files, start processes and open connections. That's on
purpose. It needs evolution on and the token, like every write. If you
bind to `0.0.0.0` (as under WSL), anyone who can reach your machine and has
the token can run code on it, so pick a token that isn't `dev-token`.

Defining genome functions is the guarded path. Changing the genome means
compiling code that arrived over HTTP. So:

- Evolution is **off** unless `:evolve :enabled?` is true, and the server
  refuses to start with it on and no token set. Writes need
  `Authorization: Bearer <token>`.
- The server binds to `127.0.0.1` unless told otherwise (see "Running under
  WSL" for what `0.0.0.0` opens up).
- Source is read with `*read-eval*` off and checked against an allowlist of
  pure `clojure.core`, `clojure.string` and `clojure.set` functions. Interop,
  `eval`, I/O, `def`, vars and refs are rejected.
- Evolved functions only see data (never the request or the store) and get
  a time limit per call.

This is a guard rail, not a sandbox. A form can still loop forever or eat the
heap, the JVM cannot kill a thread that ignores interruption, and an allowlist
on symbols may have holes. Treat an enabled server as running code from
anyone who holds the token.

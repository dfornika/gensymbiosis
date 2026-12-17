# Code layout

```
src/main/gensymbiosis/   one namespace tree for server (.clj), browser (.cljs) and both (.cljc)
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
  page/                  used by both: cells.cljc (the program as data), known_good.sci
  life/                  used by both: dna.cljc (byte genomes, ribosome, assembler, mutation), cpu.cljc, modules.cljc (starter genomes), genes.cljc (enzymes as transducers), schema.cljc (malli)
  ui/                    ClojureScript UI (shadow-cljs, UIx), served at /ui/
  ui/page/               the canvas: SCI program, DataScript world, Pixi, Tone, code view
src/dev/                 user.clj: (go) (halt) (reset), plus live middleware changes
src/test/gensymbiosis/   tests: .clj for the JVM, .cljs for Node, side by side
resources/               config.edn, starters/, public/ui/ (the web page; the built JS lands in js/)
e2e/                     Playwright: the smoke test and the screenshots
deps.edn, build.clj      the JVM side: dependencies, aliases, the uberjar
shadow-cljs.edn, package.json  the browser side: the UI build and its npm packages
docker-compose.yml      XTDB, and optionally the app (profile `app`)
Dockerfile              the app as one image: UI build plus uberjar
```

`store` and `evolve` depend only on Clojure itself; everything HTTP-shaped is
under `http/`.

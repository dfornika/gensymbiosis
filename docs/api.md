# HTTP endpoints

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
| GET | `/api/habitat/ws` | WebSocket: snapshots out, events in (see [The habitat](habitat.md)) |
| GET | `/api/page` | the canvas page's shared program (cells as EDN text) |
| PUT | `/api/page` | `{"cells": "<EDN>"}` → every open page runs it (token) |
| POST | `/api/page/reset` | known-good program, server loops stopped (token) |
| GET | `/api/environments` | every environment: about, params, census, links out; and which one the canvas shows |
| POST | `/api/eval` | `{"code": "..."}` → real `eval` on the server (token) |
| GET | `/api/page/ws` | WebSocket for the canvas page (see [The link to the server](canvas.md#the-link-to-the-server)) |
| GET/POST | `/x/{name}` | call a definition |
| POST | `/mcp` | MCP server for agents (see [MCP](mcp.md)) |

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

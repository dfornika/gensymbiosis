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
| GET | `/api/export/newick` | a family tree of living organisms, as Newick (see [below](#scripts-and-exports-on-a-public-server)) |
| GET | `/api/export/genomes` | genomes of living organisms, as FASTA (hex bytes) or JSON |
| GET | `/api/export/search` | organisms like a genome, BLAST style, with alignments, as JSON or text |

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

## Scripts and exports on a public server

On a public server, everything here needs you to be signed in. A script or
an agent can use an access token instead (make one at `/auth`, **Connect an
AI agent**; see [Agents on a public server](mcp.md#agents-on-a-public-server)),
on the routes that look or experiment on copies, and nowhere else:

- GET `/openapi.json`, `/api/mode`, `/api/life`, `/api/environments`,
  `/api/watch`, `/api/lab/organisms`, `/api/lab/organism`, and the exports
  under `/api/export/`
- POST `/mcp`, `/api/lab/sandbox`, `/api/lab/forecast`, `/api/lab/sweep`,
  `/api/lab/tournament`

Each account gets 120 requests a minute, two at a time, across all of its
tokens; over that, 429 with `Retry-After`.

```sh
export GSB=https://gensymbiosis.dfornika.net
export TOKEN=gsb_...
curl -sH "Authorization: Bearer $TOKEN" "$GSB/api/export/newick?env=marsh&kind=virus&n=200" -o marsh.nwk
curl -sH "Authorization: Bearer $TOKEN" "$GSB/api/export/genomes?env=marsh&kind=virus&n=500" -o marsh.fasta
curl -sH "Authorization: Bearer $TOKEN" "$GSB/api/export/search?env=home&id=h123&kind=host&format=text"
```

The exports:

| Path | Parameters | Gives |
|---|---|---|
| `/api/export/newick` | `env` (home), `kind` (`virus` or `host`; virus), `n` (50, at most 500) | Up to `n` living organisms picked at random, joined through their remembered ancestors. Branch lengths are in ticks. |
| `/api/export/genomes` | `env`, `kind`, `state` (`S`, `I` or `R`), `n` (100, at most 500), `format` (`fasta` or `json`) | One record each. A FASTA header carries the id, then `kind`, `state`, `faction`, `name`, `age` and `energy` as `key=value`. |
| `/api/export/search` | `env`, `id` or `genome`, `kind`, `n` (sampled, 200, at most 400), `hits` (5, at most 20), `format` (`json` or `text`) | The best matches, Smith-Waterman aligned: score, identity, Mash distance, the aligned ranges and the alignment (`\|` same byte, `:` synonym, `.` same opcode family). |

A genome is bytes, and the FASTA sequence is those bytes in hex, two
characters each, 60 characters a line. They're opcodes, not nucleotides or
amino acids, so tools that expect DNA or protein won't read them as such
yet. Newick and the JSON forms load anywhere.

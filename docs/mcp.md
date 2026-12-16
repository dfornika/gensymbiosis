# Driving it from Claude Code (MCP)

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

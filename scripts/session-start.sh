#!/usr/bin/env bash
# Claude Code SessionStart hook: start the gensymbiosis server so the
# project's .mcp.json gives the session its tools natively.
#
# Runs only in Claude Code cloud sessions (CLAUDE_CODE_REMOTE=true), or
# anywhere with GENSYMBIOSIS_AUTOSTART=1. Evolution is on and the server
# listens on 127.0.0.1 only. The token is GENSYMBIOSIS_TOKEN, or dev-token.
set -u

if [ "${CLAUDE_CODE_REMOTE:-}" != "true" ] && [ "${GENSYMBIOSIS_AUTOSTART:-}" != "1" ]; then
  exit 0
fi

port="${GENSYMBIOSIS_PORT:-8080}"
health="http://127.0.0.1:${port}/health"
log="${TMPDIR:-/tmp}/gensymbiosis-server.log"

if curl -fsS -o /dev/null "$health" 2>/dev/null; then
  echo "gensymbiosis is already running on port ${port}."
  exit 0
fi

if ! command -v clojure >/dev/null 2>&1; then
  echo "gensymbiosis: the clojure CLI isn't installed, so the server (and its MCP tools) won't start." >&2
  exit 0
fi

cd "${CLAUDE_PROJECT_DIR:-$(dirname "$0")/..}/gensymbiosis-api" || exit 0
GENSYMBIOSIS_EVOLVE=true \
GENSYMBIOSIS_TOKEN="${GENSYMBIOSIS_TOKEN:-dev-token}" \
PORT="$port" \
  nohup clojure -M:run >"$log" 2>&1 &

# Wait for it, so the MCP connection finds it up. The first start fetches
# dependencies (Maven Central and Clojars must be reachable).
for _ in $(seq 1 280); do
  if curl -fsS -o /dev/null "$health" 2>/dev/null; then
    echo "gensymbiosis is up on port ${port}; its MCP tools are under the name gensymbiosis. Log: ${log}"
    exit 0
  fi
  sleep 1
done
echo "gensymbiosis didn't come up in time; see ${log}. /mcp in Claude Code can reconnect once it's up." >&2
exit 0

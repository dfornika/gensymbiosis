# Safety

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
- The server binds to `127.0.0.1` unless told otherwise (see [Running under WSL](running.md#running-under-wsl) for what `0.0.0.0` opens up).
- Source is read with `*read-eval*` off and checked against an allowlist of
  pure `clojure.core`, `clojure.string` and `clojure.set` functions. Interop,
  `eval`, I/O, `def`, vars and refs are rejected.
- Evolved functions only see data (never the request or the store) and get
  a time limit per call.

This is a guard rail, not a sandbox. A form can still loop forever or eat the
heap, the JVM cannot kill a thread that ignores interruption, and an allowlist
on symbols may have holes. Treat an enabled server as running code from
anyone who holds the token.

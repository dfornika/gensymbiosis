# The habitat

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

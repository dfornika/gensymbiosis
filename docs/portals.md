# Portals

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

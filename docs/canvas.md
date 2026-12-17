# The canvas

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
`src/main/gensymbiosis/page/known_good.sci` and starts the world over.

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
  [Connecting your editor](running.md#connecting-your-editor-nrepl).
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

# The canvas

`/ui/` opens on a canvas: the server's battlefield (robots, their
factions, lasers, sparks and wrecks, from `gensymbiosis.battle`), with the
canvas's own motes and the server's portals around them. It's all compiled
ClojureScript (`gensymbiosis.ui.page.engine` and
`gensymbiosis.ui.page.battlefield`); PixiJS draws it, and Tone.js plays
its sounds once you press Sound on: laser zaps, a thump and a hiss when a
robot is wrecked, a chirp now and then, and a cough from a sick robot.
Each kind has a budget a second (`gensymbiosis.ui.page.sound/budgets`), so
a big battle stays a crackle rather than a roar. The world the canvas shows
makes a few sounds of its own too: a falling chord at nightfall, a rising
one at dawn, a run of high notes when it learns a word in its dreams, and a
low note when many robots fall ill at once. The motes no longer sing when
they bounce.

The buttons along the bottom of the canvas pick which world's battlefield
this page watches, one per environment; the choice stays in the browser
and is this page's alone. The portals still lead into the world the
canvas shows. The home station is half as big again as a planet each way
(`gensymbiosis.life.station/size`), with nine rooms; robots there move and
fight at the same pace as anywhere, so it takes them longer to cross.

Each player plays for one side: the faction of one world (the station or a
planet), picked the first time the canvas opens and changed with the
"You:" button in the toolbar (`gensymbiosis.sides`). Friends can share a
side; the picker marks the one with the fewest players. Signed in, the
side is kept with the account; on a server without sign-in, the browser
keeps a made-up id and the server remembers its side until a restart.

A player on a side sees each world through that side's fog of war
(`gensymbiosis.sight`): clear around their own robots and in the middle of
their own world, fading over three seconds once their robots move on, dark
everywhere else. Other sides' robots, and the shots, sparks and wrecks,
show only where it's clear or still fading. The server does the hiding, so
a page can't peek. A page on no side sees everything.

Orders: "Squad" picks your robots on screen (or long-press and drag a box
round some), then hold, guard, swarm or hunt, or tap the ground to send
them there (`gensymbiosis.battle/modes`). An order lasts until "Let go".

Building: on your own world, "Build" places turrets (they shoot enemy
robots in range) and walls (they stop robots and lasers), paid with your
robots' energy there. Enemy robots with nobody to fight attack them.

Gates: each gate out of a world belongs to that world's side. On a side
with players, a gate uses up power and shuts when it runs out (a full one
lasts about twenty minutes), or when enemies wear it down; robots only
leave through an open gate. "Power" in the build tools fills one, paid with
energy. The bars under each gate show its power (blue) and health.

The canvas used to run an editable program (SCI over DataScript, with a
code view); that's gone from the page, so the canvas runs much faster. A
render error anywhere on the page lands in an error boundary with a way
back.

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
viruses are small flickering packets.

The workbench (definitions, starters, the habitat, the log) is the other
tab.

## The link to the server

The canvas page keeps a WebSocket to the server (`/api/page/ws`), with
data as EDN text inside JSON. It brings the battlefield (about five
snapshots a second, of the world the page watches), the portals and the motes coming out of them, and
the environments. With the token entered at the top, the toolbar says
**linked** and you can drag portals and choose what the canvas shows;
without it, **watching**.

The server's own Clojure REPL is still there for people running it
locally: `POST /api/eval`, the MCP `eval` tool and
[nREPL](running.md#connecting-your-editor-nrepl).

# The canvas

`/ui/` opens on a canvas: the server's battlefield (robots, their
factions, lasers, sparks and wrecks, from `gensymbiosis.battle`), under a
faint drift of dust. It's all compiled
ClojureScript (`gensymbiosis.ui.page.engine` and
`gensymbiosis.ui.page.battlefield`); PixiJS draws it, and Tone.js plays
its sounds once you press Sound on: laser zaps, a thump and a hiss when a
robot is wrecked, a chirp now and then, and a cough from a sick robot.
Each kind has a budget a second (`gensymbiosis.ui.page.sound/budgets`), so
a big battle stays a crackle rather than a roar. The world the canvas shows
makes a few sounds of its own too: a falling chord at nightfall, a rising
one at dawn, a run of high notes when it learns a word in its dreams, and a
low note when many robots fall ill at once.

The dust is only for looks: it lives in the page alone, the server never
hears of it, nothing keeps it, and it does nothing to the battle. A tap on
empty ground stirs it.

The buttons along the bottom of the canvas pick which world's battlefield
this page watches, one per environment, with the station in the middle and
each planet on the side its gate opens on there, and your side's energy on
each (⚡); the choice stays in the browser and is this page's alone. The home station is half as big again as a planet each way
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
robots in range) and walls (they stop robots and lasers), paid from your
side's store. Enemy robots with nobody to fight attack them.

Gates: each planet starts with one gate, to the station; any others its
side builds. A gate has two ends, one at home and one on the far world, and
only that side's robots go through it, both ways. A gate's ring is in
the colour of the world it leads to, with a spark in its side's colour.
On a side with players, the home end uses up its charge (a full one lasts
about twenty minutes). "Charge gate" in the build tools charges one, paid
with energy. A gate you built is gone when it runs out, or when enemies
shoot down either end; your gate to the station only shuts until you
charge it, or for a minute when its end on the station is shot. An
enemy's far end on your world is how they get in: shoot it down or wall
it in. Drag either end of a gate you built to move it (10 energy from
your side's store). The bars under a gate show its charge
(blue, home ends only) and health.

"Gate" in the build tools makes a new one: pick a rival planet, then tap
where your end goes on your own planet (40 energy). Its far end opens on
that planet's edge, and only your side can use it. To raid, pick some
robots on your planet, press Raid and pick a gate: they march through,
come out fed, and head for the Command Deck on the station or the
Replicator on a rival planet, fighting on the way. Your gates go both ways for your side: on another
world, pick your robots and press Home to march them back. Hunters, and robots left to themselves, go after
the enemy's robots before its gates.

Energy (the ⚡ number, as store/cap) is your side's store: what building,
charging gates and moving them draw on. When your planet is full (40
robots), robots there that are ready to divide put that energy into the
store instead, up to 0.4 a second, and it holds 250. Robots keep their
own energy to live on.

**Spin** opens the flywheel: swipe round it, flick it or scroll on it,
and it tops up the same store. The faster it turns the more it makes, up
to 1 energy a second for one player, and it slows fast, so you have to
keep spinning; once you've given 60 (about a minute of steady spinning)
your wheel cools for 5 minutes. The numbers are in
`gensymbiosis.contest/config` (`:store`) and
`gensymbiosis.battle/flywheel`, and the Galaxy charts each side's store.

**The Replicator and the Command Deck.** Each planet has a Replicator in
its middle, where its side's robots come from; invaders make for it. Shot
down, the planet makes no robots for its side for 3 minutes, then it
rebuilds itself whole. The Command Deck, the room in the middle of the
station, is king of the hill: a side takes it by having at least 3 robots
there, and nobody else's, for 45 seconds, and then holds it until another
side does the same. The holder sees every world without fog, hears when an
outbreak starts anywhere, and its robots shake off a quarter of the
viruses that would get in. The deck chip and the Galaxy keep a leaderboard
of how long each side has held it today, starting again at midnight
(Vancouver time) and whenever the server restarts. Crowds spread viruses: an infected robot with
more than 3 others close by passes its virus on, the likelier the bigger
the crowd, and twice as likely on the Command Deck. Every number is in
`gensymbiosis.contest/config`.

**The rebel gene.** Some robots carry a hidden rebel gene. It's handed
down to their young, and viruses copied out of a carrier can take it along
and write it into the next robot. A carrier looks like any other robot
until it wakes: when it has gone hungry for a while, or when awake rebels
are close by and recruit it. Awake rebels turn vibrant red, leave their
side and fight every side where they stand, on any world. The Lab marks
carriers, and the Monitor shows the share its samples find on each world
and whether it's rising. No more wake on a world that already has 12
awake rebels. The numbers are under
`:rebel-gene` in `gensymbiosis.contest/config`.

The canvas used to run an editable program (SCI over DataScript, with a
code view); that's gone from the page, so the canvas runs much faster. A
render error anywhere on the page lands in an error boundary with a way
back.

**Tactical** (on by default, kept in the browser; turn it off for the
pixel robots) draws the battle as a display: the floor dimmed under a grid
whose spacing steps by four as you zoom so it never crowds, each robot as the outline
of its mecha in its side's colour, and target brackets on picked and
infected robots. Gates are marked by owner: your own with an arrow in
the colour of where they lead, and its name, anyone else's in red brackets with the
owner's name. The mecha itself (`gensymbiosis.life.mecha`) is drawn
large in a robot's card and on the Lab bench: an original suit of armour
whose head, torso, shoulders and limbs each come from one quarter of its
genome, so relatives look alike, with horns, a dish, tanks, chest lights,
heavy arms and what it stands on from the parts it makes.

**Pixels** (off by default, kept in the browser) draws the canvas at about
384 pixels across, scaled up without smoothing, for a 16-bit look. The
setting is space: each environment has a floor drawn from its own seed
(`gensymbiosis.life.sprites/backdrop`): deck plates and windows on the
home station, sea and jungle on the marsh planet, ice and craters on the
highlands moon, open space for any other. Robots are
sprites built from their genome's body-part proteins (masks per part,
mirrored, filled from a random seeded by the genome's bytes, in their
family's colours, with lights for their state; infected ones glitch) and
viruses are small flickering packets.

The page has no workbench tab any more: definitions, starters and the
habitat are still there for agents, over the HTTP API and MCP.

## The link to the server

The canvas page keeps a WebSocket to the server (`/api/page/ws`), with
data as EDN text inside JSON. It brings the battlefield (about five
snapshots a second, of the world the page watches) and the environments.
With the token entered at the top, the toolbar says **linked** and you can
choose what the canvas shows;
without it, **watching**.

The server's own Clojure REPL is still there for people running it
locally: `POST /api/eval`, the MCP `eval` tool and
[nREPL](running.md#connecting-your-editor-nrepl).

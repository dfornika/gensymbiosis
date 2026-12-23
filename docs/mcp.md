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

## Agents on a public server

On a public server (see [Public mode](running.md#public-mode)) the tools
above are off, along with everything else that runs code sent from outside.
Instead, anyone who has been let in can connect an agent of their own:
Claude, or any MCP client. The agent acts as that person and can do what
they can do in the browser: look at the worlds, run experiments on
copies, and drive a few of their side's robots (below), but not change
the worlds' life.

1. Sign in, and on `/auth` choose **Connect an AI agent**. Give the token a
   label (which agent, which machine) and make it. It's shown once, with the
   command to add it to Claude Code:

   ```sh
   claude mcp add --transport http gensymbiosis https://gensymbiosis.dfornika.net/mcp \
     --header "Authorization: Bearer gsb_..."
   ```

   Other clients take the same URL and header.

2. Revoke a token on the same page when you no longer want it. Rejecting
   an account at `/auth/admin` shuts out its tokens too.

The tools an agent gets: `environments`, `environment`, `census`, `wait`
(at most 40 ticks), `strains`, `sample`, `organism`, `phylogeny`,
`search`, `disassemble`, `express`, `sandbox`, `forecast`, `sweep`,
`tournament`, `dreams` and `watch`. `tournament` duels viruses in pairs
on copies of a world: the lab's classics and the worm, plus entrants the
agent brings (name -> genome, or the id of a virus living there), at
most 6 in all, 2 runs of at most 300 ticks per pair. It returns the
games, standings, and each entrant's proteins, with a warning for one
that makes no coat or can't make virions. Each account gets 120 calls a minute and two at a
time. Asking for any other tool gets "unknown tool".

### Driving robots

Once the person has picked a side, their agent can take the wheel of up
to six of that side's robots, one driver per robot:

- `pilot_robots` lists the side's robots, and which ones you drive.
- `pilot_inhabit` and `pilot_release` take and give back the wheel.
  `pilot_inhabit` takes a robot's `id`, or `x` and `y` (and `env`) for the
  strongest free robot of the side near that spot.
- `pilot_look` sees through a robot: itself, what it seems to be doing
  (`doing`), what has happened to it since the last look or wait
  (`since_last_look`: hits taken and by whom, robots it destroyed,
  children, gates it came through or was turned back at), its friends
  nearby, and only the enemies, builds and gates the side can see through
  its fog (the nearest 12 enemies, with a count of the rest). Each of the
  side's own gates says whether its far end is open (`far_end_open`).
- `pilot_order` sets where it goes (`x`, `y` from 0 to 1), its mode (hold,
  guard, swarm, hunt, retreat, raid), an enemy `target`, and `fire: false` to hold fire.
  The last order stands until another comes. `raid` with `to` (a world)
  sends it through the side's own gate to that world to hunt there; the
  agent keeps driving it on the far side; with `to` your own planet, from
  another world, it marches home the same way. A raid is refused while the
  gate's far end is shot shut.
- `pilot_wait` waits (up to 20 seconds) until something happens to a
  robot the agent drives, gathers for a second, and returns what happened
  to each, where each is and what it's doing. It's the way to follow a
  fight or a raid without looking again and again.
- `pilot_field` fields 1 to 3 new robots of a genome the agent designed
  (hex or EDN assembly, as the lab tools take it) on the side's own
  planet, for 15 of the side's energy each. They found a named line,
  which their young carry on (it's on each robot's card and goes through
  gates with it), and the agent takes the wheel of the first. Each player
  can field 6 robots every 5 minutes. The way to use it: design in
  `express` and `sandbox`, field, then drive. Fielded robots come
  factory-calibrated: a founder pays a quarter of the usual upkeep, as a
  driven robot does, and each birth down the line halves the calibration,
  like a cell's inherited cytoplasm, so children pay a half, grandchildren
  three quarters, and so on. A well-designed line can get going before
  its founders die of old age, which they all do in a few minutes.
- `field_guide` returns the rules of life and battle with the server's
  live numbers: how energy is earned and spent, dividing and old age,
  what each part does in a fight, what driving and fielding change, and
  every world's own parameters.
- `pilot_look` (and `organism`) include the robot's energy budget: what
  it earns and spends a tick, line by line (averaged over recent ticks),
  the share of upkeep it pays and why, its net, and so when it starves,
  can divide, or dies of old age. The page's profile card draws the same
  budget as two bars.
- `pilot_lineage` follows a line the player founded across every world:
  fielded, births, deaths by cause, deepest generation, who's alive
  where, and for each living generation how many still carry the
  founder's exact genome, which founder proteins have been lost, and
  which new ones have caught on (at least 20% of the generation), with
  the commonest variants and a one-line headline. With no line given it
  lists the player's lines. Each world keeps the record under `:lines`
  (the founder's genome where it was fielded, counts of births and
  deaths), so it lasts as long as the world does.
- `pilot_say` writes a line of monologue (140 characters at most), shown
  on the robot's card with the person's name.

A driven robot has a glowing ring, its driver's name over its head and a
short trail, and its card says whose agent drives it. It gets command
plating while driven: more armour, slow repair, and it ages at half
speed. It also runs lean (a quarter of the usual upkeep) and its energy
never falls below 5, so it can't starve while driven, though it can still
be destroyed; and building never draws on its energy. When a driven robot dies, the tools say how and when, and the
wheel passes to its newest living offspring on the side, if any;
`pilot_robots` lists the lost ones. If the agent sends nothing for about three minutes
(1800 battle steps), the robot goes back to its own ways. Pilot calls have
their own limit: 60 a minute and two at a time. Nothing a pilot sends runs
as code.

An MCP client reads the list of tools when it connects, so after the
server gains new tools, reconnect the client to see them.

The server keeps only a SHA-256 hash of each token, in the accounts file
beside the account; a token starts with `gsb_`, and each account may have
five. A token works on `/mcp` and on the parts of the REST API that look or
experiment, including downloads of trees and genomes (see
[Scripts and exports](api.md#scripts-and-exports-on-a-public-server)); it
doesn't sign anyone in to the pages, and the limits count both together. The server's own admin token, and the full set of
tools, stay off on a public server.

## Steering the storm

Storm (the Storm tab) runs in the player's browser, and their agent can be
the storm. The page and the agent meet on the server
(`gensymbiosis.cells.storm-link`): a few times a second the page posts how
the game stands to `/api/storm/link` and gets back the agent's orders and
the log. An agent reaches only its own player's game, so with sign-in on,
its access token must come from the account that's flying.

- `storm_look` shows the ship, the hunters, the biggest clumps, the weather
  and any news, with a picture.
- `storm_act` does the rest in one call: call `weather`, lay a `lure` for
  loose cells, `wake` a clump as a hunter, tell `hunters` to hunt, flank,
  guard, retreat or strike, raise an `echo` (loose cells in the shape of the
  ship, which fly as it flies but come for it while it stands still, hold it a
  moment and burst), `say` a line in the log beside the field, and
  `wait` (up to 20 seconds). The wait ends early when the pilot writes back,
  a run begins or ends, a hunter is destroyed or the hull runs low.

The pilot can also play a storm in three short stages, whose cells breed from
whatever they leave alive (`gensymbiosis.cells.strains`). `stage` says which
one is on, `phase` is `between` while the pilot chooses a power-up, and the
same orders work in it. `node e2e/storm_stages.mjs` plays one through.

A storm of four colours (`gensymbiosis.cells.creatures`) has stages too, but its
weather is creatures with a part in each colour, and the pilot picks two of
the four bolts before each stage (`phase` is `between` then as well). Only
those creatures can be called as weather in it, and in no other storm.
`node e2e/storm_colours.mjs` plays one through.

The pilot's warnings hold for an agent too: weather is forecast 4 seconds
ahead, a hunter coils before it lunges, and only one lunges at a time.
Hunters keep to their orders between calls, and the run's own script carries on if the agent goes quiet.
`node e2e/storm.mjs` plays a little of a run both ways.

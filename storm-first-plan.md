# Storm first: a plan for one block of work

Make Storm's **Four colours** the game people meet when they open
gensymbiosis, and tidy what's around it. Written on 2026-12-23 for a session
that hasn't seen the conversations behind it. Background and measurements are
in `storm-evolves-design.md`; where the two differ, this file is newer.

## Where things stand

- The page (`/ui/`) opens on the robots' Canvas, with six equal tabs: Canvas,
  Galaxy, Lab, Monitor, Cells, Storm. See `ui/core.cljs`.
- Storm has three modes: one long storm ("Fly", the default), Three stages
  and Four colours. All three are fun; Four colours is the one to build on.
- It plays on a gamepad, mouse and keys, and touch. On touch, bolts choose
  their own colour. Dan has played all this and is happy with how it feels.
- The README and docs describe the robots' world. Storm appears only in
  `docs/mcp.md`.

## Before you start

- **Branch from `cells`, and open pull requests into `cells`.** GitHub's
  default branch is `main`, which has no Storm in it at all.
- Check that `cells` has the touch work: `match-bolt` should be in
  `src/main/gensymbiosis/cells/storm.cljc`. If it isn't, stop and say so.
- One pull request for each part below, in order. Each should leave the game
  working, so Dan can stop after any of them. If the next part has to wait for
  a merge, stack it on the last branch and say so in the pull request.
- Don't merge or deploy. Dan does the first and decides on the second.
- `.claude/settings.json` enables an MCP server called `gensymbiosis`, but
  `.mcp.json` calls it `gensymbiosis-local`. If a cloud session has no game
  tools, that may be why; fixing the name belongs in part 3.
- The repository is public: no personal details, secrets or account ids.

## Rules that hold throughout

1. **Don't change how the game plays.** Controls, difficulty, weapons,
   creatures, hunters and scoring stay as they are. They were tuned by playing,
   and a simulation can't tell you whether they still feel right. If something
   looks wrong, write it down for Dan.
2. **Delete no game or page.** Robots, the Cells bench and the other two Storm
   modes are parked: out of the way, still working, still tested. The robots'
   worlds keep running on the server.
3. **On touch, nothing new to press or gesture in flight**, and nothing worth
   seeing under a thumb. Both thumbs stay down throughout.
4. **Nothing to read while flying.** Words belong before or after a stage.
5. **Don't call a clump a designed "bug" or creature the player must finish
   off.** That the shapes emerge by themselves is the point. Rewards go to
   chains.
6. Nothing new that costs money to run, such as calling a model from the server.

## The parts

### 1. Open on the game

- `/ui/` opens on Storm, ready to start Four colours with one press (button,
  Enter, or A on a gamepad).
- The other pages move behind one quiet menu in the header. `?view=canvas`,
  `galaxy`, `lab`, `monitor`, `cells` and `storm` go on working. Links between
  pages do too ("Study in the Lab", the Galaxy button).
- Browsers remember the last page under `gensymbiosis-view`, so people who've
  been before would still land on the Canvas. A plain `/ui/` should open the
  game for them too.
- The other two modes leave the start screen but stay reachable, by a link
  such as `?view=storm&mode=long` and `mode=stages`. Best scores and kept runs
  in the browser survive, under their present keys.
- Shorten the start screen now that it explains one game. It has to fit a
  phone on its side: about 853 x 257 px in Chrome.
- `e2e/smoke.mjs` expects the Canvas at `/ui/`, in two places, and clicks tabs
  by name. The Storm scripts start modes from the start screen. Point them at the new
  ways in, without dropping checks. Check `e2e/shots.mjs` too.

**Done when:** a new visitor and a returning one both land on the game and are
choosing bolts after one press, on a computer and a phone, and every parked
page and mode still opens.

### 2. Split the two big Storm files

`cells/storm.cljc` (about 1,450 lines) and `ui/storm.cljs` (about 1,080) each
hold several jobs. Split them along lines already there: rules, hunters, the
echo, weather and stages on one side; input, drawing, and covers and meters on
the other.

- Moves only. No change to behaviour, numbers or names seen from outside.
- Prove it: before starting, write a test that plays seeded games in each mode
  with scripted input and records score, hull, cells and hunters at intervals.
  The same figures must come out afterwards. Reseed for every game, and never
  reuse a game value once it's been advanced: its world is mutable arrays.
- Check the frame time hasn't grown. Drawing runs every frame on a phone.

**Done when:** the recorded figures match, and all suites pass.

### 3. Keep the agent with the page that's flying

An agent steers Storm through `storm_look` and `storm_act`. With a second Storm
tab open, it can lose the pilot's page. This happened on 2026-12-23: the agent
got an old finished run from another tab, so it never saw how the round ended.
A few orders also came back "the page didn't answer", and "a run begins"
arrived in mid-stage.

The likely cause, from reading `link!` in `cells/storm_link.clj` (not
reproduced yet): after `page-ms` (6 s) without a word, any page can take over.
An idle tab does so, and the page that was flying can't take back its place
once its run is over, because only a page that's *playing* can.

- Reproduce it in `storm_link_test.clj` first.
- An idle page shouldn't displace one that flew recently, and a run's end
  should reach the agent. A page that has really closed must still give way.

**Done when:** tests cover two open pages through a pause in the connection
and through the end of a run.

### 4. After the game: what happened

A page to read at leisure after a run of Four colours. It grows out of
`colours-after` in `ui/storm_stages.cljs`.

- For each stage: the bolts carried, how the storm's colours shifted, hits and
  damage, and the moment that mattered most (longest chain, best shot, closest
  call).
- Plain sentences and one or two small charts, drawn from what the run
  recorded. Record more if needed, cheaply. Raise the record's `:v` if its
  shape changes, and go on reading version 2.
- **Only say what was measured.** "Blue went from 25% to 41%" is fine; "the
  storm learned to fear you" isn't. No text from a language model in this part.
- Earlier runs kept in the browser (up to 20) can be opened too.
- The score, best score and Again stay in view first. The report comes after,
  for those who want it.

**Done when:** a finished run gives a report that a test checks against the
run's own figures, and it reads well on a phone held upright.

### 5. More sparkle

Decoration only: a richer glow, sparks as cells go, and screen shake in
proportion to the explosion (there's a little now, in `jolt`).

- Nothing drawn may hide a hunter's warning ring, the ship or the bolt trail.
  Players judge their aim by that trail.
- Respect `calm?`, which is for people who ask their system for less motion.
- Measure frame time with a big chain going off, before and after, at phone
  size.

**Done when:** before and after pictures and frame times are in the pull
request. This one waits for Dan to play it before merging.

### 6. Say what this is now

- README and `docs/index.md` lead with the game, with a new picture. The
  robots' world gets its own section, not removal.
- A new `docs/storm.md`, in the `mkdocs.yml` navigation: how to play on each
  kind of controls, what the modes are, how an agent joins in, and how it's
  built. Move Storm's part of `docs/mcp.md` there or link to it.
- The MCP servers' own instructions describe Storm last; mention it first.
- Bring `storm-evolves-design.md` up to date, marking what was built.

## Leave for Dan

Not part of this block. Ideas are welcome in a pull request's description.

- A boss or a proper ending, and any change to difficulty. It needn't be hard
  to be fun.
- Showing colour changes better on touch, and the power shot on touch (without
  a trail of bolts it's hard to aim). Known, and fine for now.
- Claude's role between stages, reports written by Claude, and keeping runs on
  the server.
- Bringing `cells` into `main`. Worth doing once parts 1 and 6 are in.

## Checking

```sh
clojure -M:test
npm ci && npm test
npx shadow-cljs release app      # fails on any warning
```

Browser scripts need a running server (`docs/running.md`) and Chrome:

```sh
BASE_URL=http://127.0.0.1:8080 TOKEN=dev-token npm run e2e
BASE_URL=http://127.0.0.1:8080 node e2e/storm_colours.mjs
BASE_URL=http://127.0.0.1:8080 node e2e/storm_stages.mjs
BASE_URL=http://127.0.0.1:8080 node e2e/storm_touch.mjs
BASE_URL=http://127.0.0.1:8080 node e2e/storm.mjs       # on a fresh server
```

CI runs `smoke.mjs` but none of the Storm scripts. Adding `storm_colours.mjs`
in part 1 would be a good step, if it proves steady.

In each pull request, say what was checked, what wasn't, and what only a person
playing can judge.

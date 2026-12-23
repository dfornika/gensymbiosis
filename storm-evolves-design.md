# Storm evolves: one game out of three

A sketch to react to. The three-stage test is built (two colours); the rest isn't.

**Changed since, from playing it:** a bolt works best on its *own* colour, so a
storm turns into the colours you don't fire. No bolt is ever useless. Every
other hunter tries to be two-sided, amber and blue. Next idea: four colours in
the storm, two of which you carry into each stage.

## The idea

You fly a small ship through a storm of living cells. Whatever survives you
breeds the next storm, so the storm slowly becomes an answer to the way you
fly. When it's over, you can take your time finding out what happened.

## How the pieces fit

```
        FIGHT                    CHOOSE                     BREED
   (PC and gamepad)          (between stages)         (between stages)
   one short stage   ──►   take one power-up   ──►   survivors have young,
          ▲                                          with small mutations
          │                                                   │
          └───────────────  the next stage  ◄─────────────────┘
                                   │
                          after the last stage
                                   ▼
                             UNDERSTAND
                    report, family tree, experiments
                           (PC or phone)
                                   │
                                   ▼
                    pick a strain for a future storm (phone)
```

Only FIGHT is against the clock. Everything that needs reading or thinking
happens outside it.

## One game, played through

1. **Stage 1.** An easy storm of mixed cells. You have two kinds of bolt,
   amber and blue. You like amber and use little else.
2. **In between.** A few cells had slightly thicker amber coats. More of
   them lived, so more of the next storm comes from them. You're offered two
   power-ups and take one.
3. **Stage 2.** Many cells now wear a visible amber ring, and amber bolts
   take longer to set them off. Blue works well: a thick amber coat
   leaves a cell thin against blue.
4. **Stage 3.** You've mixed your shots, so the storm is mixed too. The
   shadow ship arrives as the boss, deciding for itself when to mirror you
   and when to hunt.
5. **Afterwards.** The family tree shows one branch taking over during
   stage 1, marked "you used amber for 9 shots in 10". You tap it, rerun
   stage 1 with more blue, and see whether the branch still wins.

The important part is step 3. You should *see* what the storm has learned,
and have a good answer to it. Otherwise it only feels harder.

## What a cell inherits

Few enough things to see at a glance:

| Trait | What you notice | Already there? |
|---|---|---|
| How it treats other cells | Clumps, swarms or drifts | Yes: every cell carries its own genes for this |
| Coat | An amber or blue ring; resists that bolt | New |
| Nose | How keenly it comes for you | Only as weather, not per cell |

A **strain** is a group of cells that share ancestors and look alike.

## Who does what

- **You** fly, and pick one power-up between stages.
- **The storm** breeds by simple rules. This always works, with or without me.
- **Claude** works behind the scenes, at the pace of stages, not seconds:
  studies how you fly, proposes an odd cross, sets up a surprise, and writes
  the report. Its changes follow the same limits as mutation, and the
  report owns up to them.

At first Claude would do this the way it steers Storm now, from a session you
have open. Having it always there means running it on the server, which costs
money; `server-agents-design.md` covers that.

## Afterwards

- **Report:** what was tried, what survived and why, with figures from the
  run. Measured facts and guesses are labelled as such.
- **Story:** the same run told as a tale, clearly separate from the report.
- **Family tree:** the strains, stage by stage.
- **Experiments:** change one thing and rerun a stage. The game's chances
  come from a seed, so a recorded run should be repeatable. Once something
  is changed, your recorded flying no longer fits exactly, so a simulated
  pilot takes over and the result is a comparison, not a replay.

## On the phone

No flying. You read reports, and you breed: three mutant strains swim about,
and you tap the one to put in a future storm. No clock and no sliders. You
could breed one on the couch for your son to face later.

## What happens to the other two games

- **Robots:** parked and left running. Coats, strains, family trees and
  outbreak reports carry over as ideas; factions and strategy don't.
- **Cells bench:** parked. Its physics is already Storm's. Watching strains
  with no goal, the "birdwatching" idea, could return on the phone.

## What to build first

A test of the one thing everything depends on: **can a player feel the storm
adapting?**

- Three stages of about a minute
- Two kinds of bolt
- Coats, shown as rings, inherited with mutations
- One choice between two power-ups
- A plain family tree at the end
- Each run's strains and results saved, for the reports and phone later

Not in the test: the phone, reports, experiments, the boss, or Claude
breeding.

**It passes** if you or your son, without being told, say something like
"they're getting used to my gun" and change how you play. **If nobody
notices,** we make the rings and resistance bolder once. If that fails too, we
keep Storm as it is, with stages and power-ups but no evolution.

## What could go wrong

- **Chain reactions kill everything alike.** They're the best part of Storm,
  but a blast that ignores coats leaves nothing to select. Coats probably
  have to slow a chain down too. I'd check this in simulation first.
- **Three stages may be too few generations.** Breeding may have to happen
  within a stage as well, with each new wave born from the cells alive then.
- **Two bolts mean another button.** The gamepad has room, but the controls
  you like must not change otherwise.
- **It could punish good play.** A better player selects harder. Power-ups
  have to keep pace.

## Questions for you

1. Two bolts you switch between, or one bolt that power-ups change? I lean
   to two: it lets you answer the storm straight away.
2. Do strains carry over from one game to the next? I lean to a fresh start
   each game, with an option to face a storm someone saved.
3. How close to real epidemiology should the reports be? You know this field
   and your colleagues; I'd start plain and let you push it.

## Four colours: creatures found so far

Found by searching in simulation (2026-12-22), with 240 cells, 60 of each
colour, and the storm's own physics. Types are amber, blue, pink, green; row i,
column j is how type i is drawn to type j. Bodies take 10 to 20 seconds to
form, are 20 to 40 cells, and shed and regrow parts when shot at. A bolt that
charges the 14 nearest cells spreads over several parts (about 55% one colour);
at 8 cells it's about 65-70%.

- **Caterpillar**: `[[0.38 0.27 0.04 0.96] [0.59 0.99 0.54 -0.21] [-0.10 0.80 0.68 0.72] [1.00 -0.83 0.30 1.00]]`
- **Comet**: `[[0.51 0.12 0.81 0.65] [-0.51 0.68 0.48 0.59] [-0.85 0.50 0.57 -0.12] [0.87 0.98 0.76 0.90]]`
- **Beetle**: `[[0.67 0.63 1.00 -0.56] [-0.15 -0.17 1.00 0.58] [-0.29 0.73 0.17 0.67] [-0.79 0.77 -0.14 0.90]]`
- **Worm**: `[[0.71 0.72 -0.18 0.85] [-0.94 0.76 0.80 0.01] [-0.54 0.40 0.55 0.54] [0.35 0.32 0.90 0.54]]`
- **Stack**: `[[0.02 -1.00 1.00 0.85] [-0.85 0.30 0.77 1.00] [0.22 -0.58 0.91 1.00] [-0.30 0.49 1.00 0.98]]`
- **Target**: `[[0.43 0.69 0.44 0.77] [-0.93 0.30 0.20 0.26] [1.00 0.41 0.91 0.56] [0.84 1.00 0.59 0.11]]`

### In the game (Four colours, 2026-12-22)

- Beetles then stacks, worms then caterpillars, stacks then eels (a longer
  body found by searching under fire). Comets and targets are left out: they
  scattered in real play.
- The cell a bolt hits decides how much gets in: the right colour bursts a
  body in about 9 bolts, a wrong one in about 17.
- In simulation, carrying the same two colours all through turns the storm
  about 75% into the other two; picking again each stage scores better.

### Ideas to try next (none built)

- **A matrix of bolts against cells** (Dan's), within the two bolts carried:
  each bolt strong on its own colour, middling on one other, weak on the rest.
- Leave the giant knots alone for now: they're fun.

Built 2026-12-22, in Four colours only: bolts are 0.7 to 1.5 as strong by how
full the meter is, it refills at 4 a second (was 3), and just after it's
full (0.3 s) it starts on a power shot, ready 1.5 s later (at first 1 s and 2
s, which felt slow; Dan uses it on purpose, to snipe). In simulation, from a
low meter, holding the trigger is quickest on a small creature (2 s against 4.5
s for waiting till it's full) and waiting is on a big knot (7 s against 9). My
pilots score about 10-40% more than before, so it's an easier game.

The power shot goes faster and further than a bolt (0.8 of the field against
0.43) and pushes the ship back a little.

Bonuses go to chains, not to "whole bugs": naming a glob as a thing would
suggest it was designed, when the point is that it wasn't (Dan). A chain of 50
cells or more earns 20 a cell, and one of 20 or more that a single power shot
set off earns 40 a cell. A cell that burns out scorches those within 0.07, so
a big blast can set off the next clump: in simulation, chains through three or
more clumps went from 2 a run to 4, and giant knots are about as tough.

For later, only decoration: more glow and sparkle, and screen shake in
proportion to the explosion (there's a little now, `jolt`, for chains over 5).

### Touch (2026-12-22)

The right thumb used to fire as soon as it moved, so keeping an aim ran the
bolts dry and a power shot never had time to build (Dan). Now a short drag aims
and a longer one (32 px, easing off at 23) fires. A round button by the right
thumb swaps bolts as it's touched, and the same thumb goes on to aim; the old
button needed a click, which a second finger never makes. Tablet first, since
thumbs hide less of the field there. Checked by `e2e/storm_touch.mjs`.

After playing it on a phone, Dan never wants to lift a thumb: the contact is
what makes it feel in control. So easing off and pushing straight out again
the same way, within 0.3 s, also swaps bolts, with a tick of vibration where
the phone can. The round button moved out from under the thumb, and the ring
round the thumb takes the loaded bolt's colour. To watch for: quick bursts of
fire swapping bolts by accident.

A phone on its side leaves the page only about 257 px of height in Chrome, so
starting a game there fills the screen, and the meters sit beside the field.
iPhones may not allow that; the game still plays, with a smaller field.

**Bolts match by themselves on touch.** The pump gesture and the round button
are gone: they spun the ship, stopped the shooting, worked only sometimes and
sometimes by accident, just when the right colour mattered most (Dan). Flying
and aiming take all a pilot's thumbs have to give. Now each shot, as it goes,
loads whichever of the two bolts carried suits the cell it's about to hit, so
aim is how you choose a colour, and picking two of four still matters. When a
hit could match, it does 91% of the time, in simulation and on the page (31% for
a pilot who never swaps), and simulated scores about double. The gamepad, mouse
and keys are as they were.

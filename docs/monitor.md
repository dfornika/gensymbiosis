# The monitoring centre

The **Monitor** tab watches the environments the way a network operations
centre would: only through samples. Every round (half a second) each
robot has a chance (`rate`, default 5%) of being sampled; the result, infected
or not and the firmware of what's infecting it, comes back `delay` rounds
later (default 8), and the estimate of prevalence is made from the last
`window` rounds of results (default 10). So estimates are noisy and late,
and the page draws each world's estimate (solid) beside the truth (dashed).

Interventions cost points from a budget that refills each round (40 to
start, 1 a round, 200 at most):

- **Patch:** a signature update, so a share of a world's robots learn a
  strain (2 points plus 20 times the share).
- **Shut gate / Open gate:** close a wormhole link out of a world (3), or
  put it back (free). A throttle cuts one to a fraction (1).
- **Lock down:** contact in a world down to a fraction for some rounds
  (half a point a round for the share it cuts).

A controller can do it by itself. It lives in the namespace
`gensymbiosis.control`, editable on the page or over the API with the
token, and defines `(control observation knobs)`, which returns actions.
The observation it's handed is only what the samples say (estimates,
trend, the commonest strain seen, gates, budget), not the truth. Modes:

- **off:** you act by hand.
- **rules:** the controller runs with its knobs as set. The default one
  patches the commonest strain when a world passes `alarm`, shuts its gates
  past `gate-at`, opens them again below half the alarm, and locks it down
  past `lockdown-at`.
- **ultrastable:** Ashby's homeostat. When the worst estimate stays past
  the essential `limit` for `patience` rounds, the knobs are drawn again at
  random (a step of the uniselector) until a setting keeps it in bounds.

**Fog of war** makes the canvas page's Environments panel show only the
estimates: no true counts, every world the same size. For now it hides only
that panel; the canvas census chart, `GET /api/environments` and the MCP
tools still tell the truth.

In a run of 300 rounds (10 ticks each, sampling at 10%), marsh averaged
33% infected with no controller; the rules controller brought it to 6%
with no delay, 4% with a delay of 8 rounds and 15% with a delay of 30,
spending more the later its news came. One ultrastable run at delay 8
took a single uniselector step and sat at 29%, so the homeostat needs
tuning. These are single runs, so read them as a sketch.

Endpoints: `GET /api/watch`, `POST /api/watch` (scheme, fog, income, mode,
knobs, ultrastable; token), `POST /api/watch/intervene` (token), `GET` and
`PUT /api/watch/controller` (token), `POST /api/watch/reset` (token). Over
MCP: `watch`, `intervene`, `set_watch` and `define_controller`. The settings
are saved with the rest of the state.

## Awareness and deep scans

Two more ideas from the [background reading](background/epidemiology.md), both on the Monitor tab:

- **Awareness**: robots keep apart by themselves as the infection they hear
  about rises. Each round, contact in a world is cut by
  1 - 1/(1 + (p/threshold)^k), where p is what the lab reports (or, with
  `source` set to `truth`, the true share). Robots tire of it: while they
  keep apart the threshold creeps up by `fatigue` a round, and it comes back
  down when they stop. Because the lab's numbers are late, this can swing
  back and forth. The default is off, with threshold 0.2, k 2 and fatigue
  0.002; switch it on with the Awareness box, `{"awareness": {"on": true}}`
  on `POST /api/watch`, or `set_watch` over MCP. Each world's card shows
  how far its robots are keeping apart.
- **Deep scans**: routine samples no longer see a virus asleep in the
  firmware (a provirus). A deep scan takes `n` robots apart (default 10):
  they're lost, but the results are back at once and show sleepers too. It
  costs 1 + 0.5 x n. Use the Deep scan button on a world's card, or
  `{"do": "deep-scan", "env": "marsh", "n": 10}` with `intervene`.

In six local runs of 300 rounds the results were noisy. With awareness on,
marsh's average infected share ranged from 0.09 to 0.29 (off: 0.22 and
0.32), and fatigue had pushed marsh's threshold to about 0.6-0.8 by the end,
so its robots had mostly stopped keeping apart.

## The pain signal

Stafford Beer's Viable System Model has an *algedonic channel*: a pain
signal that skips the usual reporting and goes straight to the top. Here
it skips the samples, their delay and the controller. Tick **Pain signal**
on the Monitor and, whenever the share of robots that are really infected
somewhere rises by more than the **Pain jump** (0.15 by default) over three
rounds, that place is locked down at once, for free, for 15 rounds. It
says where it hurts, not which strain, so it can't patch anything; it only
buys time. Alarms show in red in the log, and custom controllers see each
world's `:pain` in the observation.

In three paired runs of 500 rounds from the starters, with nothing else
switched on, the pain signal cut the mean infected share from 0.21-0.31
to 0.12-0.22 and the worst peak from 0.33-0.71 to about 0.23, with 3 to 9
alarms per run. Over `set_watch` it's `{"algedonic": {"on": true, "jump":
0.15, "span": 3, "factor": 0.3, "rounds": 15}}`.

Beer's channel also escalates: if nothing lower down fixes the pain, it
goes higher. Add `"escalate": true` and a place that hurts again within 15
rounds of its lockdown lifting locks every world down, and the log says
so in red. It's off by default because it didn't help. In three paired
runs of 500 rounds with the pain signal on, escalation fired 9 or 10
times per run, the mean infected share went from 0.006-0.11 to 0.08-0.21,
and the worlds held about 140 robots rather than 146-172. Locking worlds
that weren't hurting cost robots and bought nothing. A world that keeps
hurting probably needs a patch, not more lockdown.

## Coordination

Beer's System 2 is coordination: it damps the oscillation between parts
that each act sensibly on their own. Here the parts are the gates. Tick
**Coordinate gates** on the Monitor and a gate the controller has just
shut, opened or throttled holds for 10 rounds before the controller may
change it again; the controller's attempts in that time are refused and
counted as held back. A change you make by hand on the panel isn't held.
Whether coordination is on or not, the knobs line counts gate flaps: a
gate changed again within 10 rounds of its last change.

It's off by default, because there was little to damp. In three paired
runs of 500 rounds, the rules controller flapped a gate 1 or 2 times per
run (its gates shut above 45% and open below 15%, which is already a wide
gap), and the ultrastable controller never did. With coordination on, the
ultrastable controller was held back 35 to 325 times, mostly from
reopening gates, and the mean infected share was 0.11-0.18 against
0.06-0.16 without. A controller you write yourself, with a narrow gap
between shutting and opening, is where it should earn its keep.

## The dose rationer

Beer's System 3 hands out resources to the operating units. Tick **Ration
doses** on the Monitor and the centre's income is shared out between the
worlds every round: each gets an allowance that fills with its share,
which goes by how infected it's reported to be, plus a floor of 0.1 so a
quiet world still gets a little. The controller can't spend more on a
world than its allowance (a gate counts against the world it leads out
of); a refused action is counted as rationed. A hand on the panel isn't
rationed, and the knobs line shows each world's allowance.

It's off by default, because it did harm. In three paired runs of 500
rounds with the rules controller on, the mean infected share was 0.01-0.16
without it and 0.09-0.29 with it, worse in two of the three, and the
controller was refused 59 to 117 times. Sharing by reported need starves
the place where the next outbreak starts: by the time its samples show
the infection, its allowance is small and the patch it needs waits.
Rationing by what's coming (a forecast, or the trend) rather than what's
been reported might do better; that's a controller to write.

## Random audits

Beer's System 3* is the sporadic audit: now and then the centre goes and
looks for itself, so it can tell whether the reports it lives on are
honest. Tick **Random audits** on the Monitor and every 10 rounds the
centre pays 2 points to count every robot in one world picked at random,
there and then, with no delay. The count is filed with the samples, so a
stale or unlucky estimate there jumps towards the truth, and the log says
what was reported and what was really there.

In three paired runs of 500 rounds with the rules controller on, the
audits found the reports 4 to 9 points off on average and brought the
average error of the estimates from 4.5-6.9 points down to 4.5-5.7. They
didn't clearly change how many robots were infected: one audit every 10
rounds is a small share of what the controller sees. Over `set_watch`
it's `{"audit": {"on": true, "every": 10, "cost": 2}}`, and the
scoreboard races it as its own setup.

## The variety ledger

Ashby's law of requisite variety says only variety in the responses can
absorb variety in the disturbance. The Monitor tab keeps that ledger per
world, over the last 40 rounds, in bits (Shannon entropy):

- **Threats**: the kinds of virus seen in samples. Mutants that make the
  same proteins count as one kind.
- **Responses**: the kinds of response made there. A signature counts once
  per strain, a gate or throttle once per link, a lockdown or deep scan once.
  Doing the same thing again adds nothing.
- **Gap**: threats minus responses. The law says the outcome can't be held
  steadier than this, so above zero the regulator is outmatched.
- **Wobble**: how much the estimate moved, counted in tenths.

The same numbers are in `GET /api/watch` (each world's `variety`). In four
local runs of 200 rounds, marsh showed 11 to 21 kinds of threat (2.4 to 3.9
bits). With no controller its gap was the whole 2.4 to 3.3 bits; the rules
controller made 2 or 3 kinds of response there (0.9 to 1.6 bits) and still
left a gap of about 2.3 bits. One signature at a time can't keep up with a
swarm of mutants, which is the point Ashby would make.

## The scoreboard

The "model badge" idea: race the ways of running the centre
against each other. A setup is the controller's mode plus whichever of
awareness, the pain signal and leaky patches are on, like `rules + pain`.
Every round, the true share infected (averaged over the worlds) and the
points spent go to the current setup's row. The **Scoreboard** on the
Monitor lists the setups best first, in bold the one running now, and
once two have 20 rounds or more it names the leader. Change the
controller or the switches and the next rounds count for the new setup;
resetting the watch clears it. The rows are in `GET /api/watch` as
`:scores`, so an agent can race controllers too.

It compares setups run one after the other, on worlds that change
underneath them, so a lead over a few dozen rounds is a hint, not a
result. [Five futures](environments.md#five-futures) and [sweeps](environments.md#sweeps) are the fairer tests.

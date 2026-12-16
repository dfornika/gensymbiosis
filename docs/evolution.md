# Arms races and other knobs

## The Red Queen and leaky patches

Two knobs from the [background reading](background/biology.md), for seeing how arms races and patches
shape the viruses:

- **Coat fit** (`:fit-bits`, default 1): how many of the 4 bits a virus's
  coat may differ from a robot's receptor and still get in. At 0 it's a lock
  and key, so robots and viruses can chase each other's sites round and
  round (the Red Queen); at 4 any coat fits any receptor. Set it per world
  in an environment's `params`, with `(set-life-params! {:fit-bits 0})` on
  the server tab, or with `life_params` over MCP.
- **Leaky patches**: a signature update is blocking by default (the robot
  is immune to the strain). A leaky one only stops the crash: the strain
  still gets in and copies itself, but making virions costs the robot no
  energy, so it lives to spread it. With Marek's disease, leaky vaccines let
  the harshest strains spread. Switch it on the Monitor tab (Leaky patches),
  with `{"patch": "leaky"}` on `POST /api/watch`, `set_watch` over MCP, or
  `(vaccinate! v 0.5 :leaky)` and `vaccinate` with `leaky` for one go.

The census now counts `shed`, the virions made in the last tick, which the
Environments panel shows. In a few local runs the leaky patch made no clear
difference yet: robots make at most one virion a tick (`:max-virions`), so
there's little room for a harsher strain, and runs varied a lot. Raising
`:max-virions` is the next thing to try.

### The Red Queen chart

Under each world's line chart on the Environments panel there's a striped
strip: above, the receptor sites the robots carry; below, the coats the
free viruses wear, over the last 1200 ticks (about 10 minutes) with a
point every 10 ticks, since arms races are slower than the line chart's
window. The same colour is the same site, and grey is none (a virus with no coat gets into a robot with no
receptors). A line under it says which receptor and coat are commonest,
whether they fit, and how often the commonest coat changed. The census
has `:receptors` and `:coats` too.

In one 2000-tick run of marsh with `:fit-bits 0`, the chase showed: the
robots moved from receptor 5 to 3 to 13 and the viruses' commonest coat
followed them from 3 to 1 to 3 to 13. Then most robots dropped their
receptors altogether and the viruses dropped their coats after them,
until the robots took up receptor 8 and, with the viruses still coatless,
infection fell to nothing. With the default `:fit-bits 1` the commonest
coat changed more often (29 times against 12) but chased less clearly,
since a near miss gets in anyway.

## Ultrastable robots

The Monitor's ultrastable controller is Ashby's homeostat from the top
down. This is the same idea from the bottom up: a robot whose essential
variable (here, how much of what it takes in is food) stays out of bounds
starts to shake its own parameters, which for a robot are its genes.

Every robot carries a stress level. Each tick that less than `stress-at`
(default half) of the numbers it took were food, it rises; otherwise it
fades. When a stressed robot divides, its child mutates up to
1 + `stress-mutation` times as much as usual. The default `stress-mutation`
is 0, so nothing changes unless you turn it up; the census counts
`stressed` robots either way, and a sweep can try `stress-mutation`.

So far it shows no clear effect. In six local runs where the food moved
out of reach after 400 ticks, worlds with `stress-mutation` 4 averaged 43
to 83 robots over the last 600 ticks and worlds with 0 averaged 60 to 83,
which is within the noise.

## Cycle theft

Set `:cycle-theft` above 0 and an infected robot's virus takes a share of its CPU every tick: that share of `:cpu-budget` for a virus as long as the longest a virus can be (48 bytes), and less for a shorter one. The robot's firmware runs on what's left, and the robot still pays for the stolen steps. The stolen steps make virions: one more, as often as the share taken. This is virulence as cycle theft, an idea set out in the [background](background/epidemiology.md#virulence-and-cycle-theft), and it's free to evolve, because a virus's length changes as it picks up host bytes and mutates.

When it's on, the Environments panel shows the share of CPU stolen from infected robots and how long free viruses are, on average, and `cycle-theft` can be swept. It's off everywhere by default.

In two runs of 2400 ticks of the marsh each, free viruses ended at 31 bytes with theft at 0.01, at 45-47 bytes with theft at 0.5 and at 34-40 bytes with theft at 1. Theft at 0.5 or 1 also kept far more free viruses about (230-290 against 15-150) and the robots a little fewer. So viruses do get greedier when greed pays, though at full theft they stopped short of the longest; two runs can't say whether that's real.

## The slicer

Tierra's slicer hands out CPU time by size. Set `:slicer` to k and a
robot's CPU budget each tick is `:cpu-budget` times (its genome bytes /
32) to the power k, capped at four times `:cpu-budget`: at 1 a robot twice
the size gets twice the steps, so a long genome isn't held back by
running out of CPU; at 0, the default, everyone gets the same. It can be
swept.

In two runs of 2400 ticks at each of 0, 1 and 2, mean genome sizes were
all over the place (6 to 81 bytes) with no clear trend, and at 2 the home
station held fewer robots (41-47 against 64-89). Most robots' firmware is
short and stops well inside 64 steps, so more CPU rarely buys them
anything yet; a sum robot in the highlands is where it should matter.

## Parasites

As in Tom Ray's Tierra, some viruses can't copy themselves. A virus whose
own genes make no virions is a parasite: it can still get into a robot,
but it's only copied out again if the robot's firmware makes virions,
which in practice means a robot that also carries another virus, such as
an integrated rootkit. Parasites also arise by themselves, when a copy
loses its virion gene or swaps it for a host gene it picked up.

There's a fourth starter virus to show it: the **satellite**, which is a
coat (site 5, the rootkit's) and nothing else. The census counts
`parasites` (free viruses that can't copy themselves), the Environments
panel shows that number and tags parasite strains, and the Lab notes when a
virus on the bench is one. In two local runs of 3,000 ticks the parasites
died out in one and came to dominate the free viruses (118 of 145) in the
other.

## Bored antivirus

Gordon Pask's Musicolour got bored: a filter that kept firing raised its
own threshold and went quiet until it had rested. Set `:habituation` above
0 (with `life_params` or an environment's `params`) and the robots'
antivirus signatures do the same. Each time a signature stops a virus it
gets more bored, and fires with chance 1 / (1 + habituation x boredom);
boredom fades by `:boredom-decay` (0.02) each tick. So a strain that is
common can slip past signatures that were made for it, and a rare one
can't. The Environments panel says when a world's antivirus is bored. In
two local runs of 1,500 ticks at habituation 1 the worm got into the
signature-carrying wardens a little more often in one and no more in the
other, so the effect is small with the starters; it should matter more
once signatures are common.

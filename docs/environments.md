# Environments

The world of hosts and viruses is one of several **environments**, each a
world of its own ticking on the server, with its own numbers and its own
food. The canvas pages show one of them, `home` to start with: its census
is the chart in the corner. A fresh server also has:

- **marsh:** crowded and wet. Viruses meet hosts more than twice as often
  and last longer, and the food comes in small numbers (0 to 11), so hosts
  that add a lot to what they take do well.
- **highlands:** cold and sparse. Half the food, numbers that drift with
  four seasons of 50 seconds, and viruses that don't last.
- **dunes:** hot and bright. Plenty of food in big numbers (8 to 27), but
  viruses mutate twice as much and immunity is short.
- **canyon** (a placeholder name): red rock in steps. Middling food in
  middling numbers (4 to 19); viruses linger but pass between hosts
  less easily.

Each planet's gate opens into its own corner of the station (marsh
north-west, highlands north-east, canyon south-west, dunes south-east), and
the Command Deck in the middle is left empty. A server restored from a save
made before canyon existed gets it only after a reset.

These are ids, which the server, the API and saved worlds use. The names
players see come from one map, `places` in
`src/main/gensymbiosis/life/places.cljc`, along with each faction's colour,
floor and gate: to rename a place, change its `:name` there.

**Links** carry organisms between environments, one way: a link from A to B
with rate r moves one host or free virus with chance r every half second.
Home and each starter are linked both ways (0.05 and 0.03), so lineages and
epidemics spread between places that select for different genomes. In a
first run here the marsh grew dozens of viral strains, many with long
genomes, while the highlands stayed nearly free of viruses: strains that
moved there from the marsh, even many at once, didn't take off.

Each environment is defined by a small Clojure namespace,
`gensymbiosis.env.<id>`, that you can rewrite while it runs (real eval,
token only). It may define:

```clojure
(def about "Warm and shallow: food from 5 to 14.")   ; a line saying what it's like
(def params {:contact 0.1 :virus-ttl 20})            ; overrides for (life-params)
(defn food [tick] (range 5 15))                      ; what it puts out each tick
```

Hosts take their batches from what `food` returns (whole numbers; without
it, 0 to 19 evenly). Rewriting keeps the organisms; a new environment
starts with the seed organisms, and each counts its ids from its own
million so migrants never collide. A definition that doesn't evaluate,
names an unknown parameter, or whose `food` doesn't return numbers within
200 ms changes nothing. At most 8 environments. With XTDB, definitions,
links and every world are saved with the hosts and viruses.

From the server tab: `(environments)`, `(environment "marsh")`,
`(define-environment! "reef" "(def params {:contact 0.2})")`,
`(link-environments! "home" "reef" 0.1)`, `(remove-environment! "reef")`,
`(census-everywhere)`, `(reset-environments!)`, and `(in-env! "marsh")` to
point `(census)`, `(organisms)`, `(release! ...)` and the other life helpers
at another environment. Over MCP: `environments`, `environment`,
`define_environment`, `link_environments`, `remove_environment`,
`show_on_canvas`, and an optional `env` on every life tool.

### The Galaxy screen and the Environments panel

The **Galaxy** tab draws the station and the planets in pixel art, with
each side's gates as lines out from its world (brighter as they charge,
grey when shut), red specks on a planet for its share infected, and each
world's robots by side under its name. Beside the map are four charts: the
robots on the picked world by side over the last fifteen minutes, each
side's energy, every gate's charge, and the share of each world infected.
The server samples the galaxy every ten seconds for them. Pick a world to
see what it's like, its census and a chart of it lately (susceptible,
infected, recovered, free viruses), its commonest strains, its food and
overrides, its links, [five futures](#five-futures) and
[sweeps](#sweeps). **Go there** shows its battlefield on the canvas. With
the token, **Show on canvas** points every open page at it;
`(show-on-canvas! "marsh")` on the server tab and the `show_on_canvas` MCP
tool do the same.

The canvas page's **Environments** panel (top right; the toolbar button
hides it) shows only the world the page shows, in brief, with a button to
the Galaxy. The server sends the pages a view of every environment each
second, and the page's program can read it too, as `(page/environments)`.

## The bloom

Marsh grows its food in a Lenia bloom: a small continuous cellular
automaton (Chan's Lenia) on a 32 by 32 torus, in
`src/main/gensymbiosis/life/bloom.cljc`. Each tick every cell moves towards
or away from life by a bell-shaped function of a ring-weighted average of
its neighbours, and a few patches of noise grow into drifting spots and
worms that cover about a fifth of the field. The world makes `bloom` (1.4
in marsh) numbers of food per unit of it, and each number eaten takes
`graze` / `bloom` of a unit off it, evenly, so the pattern keeps its shape
while it thins. A bloom eaten bare starts again from spores. With `bloom`
above 0, `nutrients` goes unused; set `bloom` to 0 for the old food.

The canvas draws it as a pale green wash over the floor (in the
known-good canvas program; a page with its own saved program needs Reset
to pick it up), and the panel shows its size beside the census.

Graze is a tipping point. In two local runs of 1,500 ticks each at marsh's
0.03, marsh held 60 to 108 robots with the bloom near full grown (about
205). At 0.06 the robots stripped it and starved: down to the minimum of 8
in both runs, averaging 37 and 11 robots, with the bloom at 106 and 34.
`graze` is one of the settings a sweep can try.

## Genetic codes

Each world can read a few bytes its own way, like mitochondria reading a
stop codon as an amino acid. The parameter `:code` picks one of
`dna/codes`: 0 is the standard table, 1 is **ochre** (named after the
recoded E. coli that turns away viruses), where the coat bytes 144-147
read as receptors, and 2 is **mirror**, where map-inc and map-dec swap.
The highlands start in ochre.

When a world changes its code, everything living there is recoded byte by
byte so it makes the same proteins as before, and robots and viruses born
there afterwards are written for the local code. Newcomers from
another world aren't recoded, so a virus written in the standard code reaches the
ice moon with no coat and can't get into robots that have receptors. A
virus that already uses the other coat bytes (148-151), as the moon's own
do, gets through. In two local runs with a stream of viruses from a
crowded world, ochre cut the average number infected from about 11 to 4
in one, and made no difference in the other, where the viruses got
through anyway. The Environments panel names a world's code when it isn't
the standard one.

Code 3 is **marker**. It reads a spare `nop` (bytes 124-127) as `(mark k)`
and a spare `end` (232-235) as `(seek k)`, and `seek` jumps to just after
the next `(mark k)` in the program, wrapping round to the start. This is
Tierra's template addressing. A `(jmp -6)` counts instructions, so a
mutation that puts bytes into a loop sends it to the wrong place, while a
jump to a label still lands where it should. In the Lab, `(mark 5)` and
`(seek 5)` assemble only for a robot from a marker world. In four local
runs of 2,000 ticks, robots almost never evolved jumps of either kind (at
most 2 of about 70 robots had one), so this mostly matters for programs
written by hand or by dreams.

## Sums

As Avida pays its digital organisms for logic tasks, a world can pay its
robots for sums. At the end of each tick a robot's CPU memory is checked,
and a world pays the energy in its `reward-<task>` setting, every tick, to
each robot whose `m0` holds the answer:

- **echo**: this tick's `random` byte.
- **double**: twice the `random` byte (wrapping at 256).
- **sum**: `food` + `clock` (wrapping).

The rewards are 0 everywhere but the highlands, which pay 2 for `sum`: on a
cold moon with little food, a robot that can do sums can live on them. The
Environments panel says what a world pays for and how many robots are doing
one (the census's `solvers`); an organism's `solved` lists its tasks.

Nobody evolves it from scratch. In local runs of 3,000 to 4,000 ticks with
every reward at 3, no robot ever wrote to `m0`, and the odd one that
matched did so by chance. A robot written for it takes over, though. This
one, released six times into the highlands, filled the moon to its cap of
200 within 300 ticks in both of two runs, nearly all of them doing the sum;
with no reward the same six died out:

```clojure
[(map (+ 5)) (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide))
 (program (ld food) (add clock) (st m0)) (part :wheel) (receptor 3)]
```

Paste it into the Lab, or `POST /api/lab/release` with
`{"kind": "host", "env": "highlands", "genome": "<that text>"}`.

## Five futures

How much does a world's future hang on small chances? In the Environments
panel, **Five futures** copies the picked world five times and runs each
copy 200 ticks ahead with its own luck, without touching the real world.
The five lines are the share of robots infected in each future. If they
stay close (a spread under 0.03 at the end) the panel says the futures
agree, under 0.1 that they differ, and above that that they scatter, which
is a sign the world sits near the edge of chaos.

The same thing is `POST /api/lab/forecast {"env": "marsh", "runs": 5,
"ticks": 200}` and the MCP tool `forecast`. Runs go from 2 to 8 and ticks
from 10 to 400.

## Sweeps

Five futures says how unsettled a world is now; a **sweep** says where it
tips. Pick a setting under the futures in the Environments panel (contact,
mutation, virus-mutation, fit-bits, recovery or virus-ttl) and press
**Sweep**: for each of a handful of values it runs four futures of a copy
of the world for 150 ticks, and draws a bar for the mean share infected,
with a line from the lowest future to the highest. The red bar is the
value whose futures scatter most, the closest to the edge of chaos. The
world itself isn't touched. The same is `POST /api/lab/sweep {"env":
"marsh", "param": "contact"}` (with `values`, `runs` and `ticks` if you
like) and the MCP tool `sweep`. In one local trial on a crowded world (five
futures at each value), the spread grew with contact, from 3% at 0.01 to 17% at 0.5.

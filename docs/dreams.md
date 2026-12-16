# Day, night and dreams

Every world has days: 192 ticks of light, then 64 of night (`:day` and
`:night`), so a day is 256 ticks and a robot's `clock` sensor (the tick,
mod 256) tells it the hour. At night only 85% of the nutrients come out
(`:night-food`), so robots that rest at night, or carry less, can do
better.

At each nightfall the world dreams. It looks over up to 60 of its robots'
genomes (`:dream-sample`) for the run of 2 to 6 whole instructions that
would save the most bytes as one macro opcode, much as DreamCoder and
Stitch look for common subprograms. A run may leave one operand open, so
`(cmpi 22)` and `(cmpi 30)` share a word, the open byte following the
opcode. A run's worth is roughly its description length saved:

    gain = uses x (bytes - 1 - holes) - bytes

and it must turn up in at least 3 genomes and save at least 12 bytes
(`:dream-gain`). The best becomes a new macro in a free slot (bytes 242 to
255), named with `gensym` (`dream16097`, say), and every robot that says
the run is rewritten to use it. What the robots make doesn't change (a
robot keeps its old genome if anything would), but their genomes get
shorter, which costs less energy to carry, and from then on a single
mutation can land on a whole word. With every slot taken, the least used
word is forgotten: written out again wherever it's said.

Words belong to the world that learnt them. A robot or virus leaving
through a wormhole has its world's words written out in full, so it means
the same thing where it lands, and it may be taught that world's words on
the next night. A virus that brings its own macro in a slot overrides the
world's word for the robots it infects.

In a few local runs of 2,560 ticks, dreaming worlds learnt 7 to 10 words,
and mean genome length fell from about 50 bytes to between 12 and 31. These were
two runs each, and infection moved around a lot between them, so this
needs a closer look.

The Environments panel shows night, a world's words and its last dream,
and the canvas darkens when night falls in the world it shows. The server
tab has `(dreams)` and `(dream!)`; over MCP, `dreams` and `dream`. The
pure part is `gensymbiosis.life.dream` (`best`, `compress`, `inline`).

### Paralogs

A duplicated gene is free to change, because its twin keeps doing the old
job. Words can be duplicated too. With `:paralogs` above 0, each nightfall
after the dream there's that chance that a learnt word is copied into a
free slot under a fresh gensym, and half the robots that say it switch to
the copy. The copy means the same, so nobody changes. Then each night, with
chance `:word-drift`, each copy has one of its fixed bytes changed, and
every robot that says it is read again. Originals never drift, so the old
meaning lives on in the robots that kept it while selection tries the new
one. Marsh has both on (0.5 and 0.3), and its panel shows the last copies
and drifts under its dream.

In five paired local runs of 3,000 ticks, most copies dwindled to a few
speakers or none, but in two runs one spread to nearly every robot. Worlds
with paralogs on held 66 to 86 robots in their last 1,000 ticks, against
40 to 75 without. That's suggestive, not settled.

### The dream world

DreamCoder trains on fantasies as well as real tasks: programs sampled
from its library and run to see what they do. With `:fantasies` above 0
(highlands has 8), each nightfall a world dreams up that many robots,
each a copy of one of its best robots with one of its learnt words
written in at a gene boundary and three times the usual mutations. They
run for `:dream-ticks` (60) in a world of their own, with no viruses,
beside as many replays of the best real robots. Each scores its energy
plus 20 for every child still alive. The best fantasy walks out into the
real world if it scored at least as well as the middle replay. The
panel says how the last night went, and the census counts `dreamt`
robots still alive.

In three paired local runs of 2,600 ticks from the starters, 9 fantasies
walked out of 10 nights. In one run 41 of the 75 robots alive at the end
descended from them; in the other two, 2 and none did. Robot numbers
didn't change in any clear way. Many nights both sides hit the energy
cap, so a fantasy that merely survives can walk out; scoring by children
alone might be a stricter test.

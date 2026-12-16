# Program synthesis

A robot's genome is a program, and evolution writes it. Program synthesis
is the field that tries to write programs on purpose: from examples, from
specs, or by search. Two of its ideas fit the game well.

## Learning a library: DreamCoder and Stitch

Ellis et al.'s **DreamCoder** (PLDI, 2021) solves programming tasks and,
between rounds, looks back over its solutions for pieces of code worth
naming. It adds those to its library as new primitives, so later
solutions get shorter and easier to find. It alternates waking (solving
tasks) with sleeping (abstracting a library from them, and "dreaming" up
practice problems from the library). **Stitch** (Bowers et al., POPL 2023)
does the library-learning step much faster, by searching top-down for the
abstraction that most compresses a set of programs.

Here, each world [dreams at nightfall](../dreams.md). It looks over its
robots' genomes for the run of instructions that would save the most
bytes as one macro, much as Stitch scores a candidate abstraction:

    gain = uses x (bytes - 1 - holes) - bytes

The best run becomes a new word, a macro byte, and every robot that says
the run is rewritten to use it. What the robots make doesn't change, but
their genomes get shorter, and from then on a single mutation can land on
a whole word.

DreamCoder's fantasies are here too. In [the dream world](../dreams.md#the-dream-world),
a world makes up robots from its words, runs them in a world of their own,
and lets the best one walk out if it does as well as a real robot.

## Minimum description length

The gain formula is a description-length argument (Rissanen, 1978): the
best model of some data is the one that makes model plus data shortest. A
word costs bytes to define, and saves bytes every time it's used. Here
that shortness is also fitness, because robots pay energy to carry bytes.

## Words that differ between worlds

Because each world learns its own words, the same byte can mean different
things in different places, much as a [genetic code](biology.md#genetic-codes-that-differ)
can. A robot leaving through a wormhole has its world's words written out
in full, so it means the same thing where it lands, and it may pick up the
local words on its first night there.

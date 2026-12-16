# Artificial life

The robots and viruses belong to a family of "digital organisms":
programs that live in a computer, copy themselves with errors, and
compete for what the computer has to give.

## Core War

A. K. Dewdney's *Core War* (Scientific American, 1984) set programs
written in a tiny assembly language, Redcode, loose in a shared memory to
overwrite each other. Its classic warriors have names: the **imp** copies
itself one cell ahead forever, the **dwarf** bombs memory at regular
intervals, and **gemini** copies itself elsewhere and jumps there.

Here, the Lab's [classic viruses](../lab.md#classic-viruses) borrow
those names, but their behaviour comes from biology. The
[tournament](../lab.md#tournament) duels them, much as Core War hills
rank warriors.

## Tierra

Tom Ray's Tierra (1991) was the first system where self-copying machine
code evolved on its own in an open-ended way. Three of its ideas are here
almost unchanged:

- **The slicer.** Tierra hands out CPU time in slices whose size can
  depend on genome size. Here that's [the slicer](../evolution.md#the-slicer).
- **Parasites.** Tierra's most famous result was that, without anyone
  designing them, short programs evolved that couldn't copy themselves
  and borrowed a neighbour's copy loop instead. Then hosts evolved to
  resist them, and hyper-parasites evolved to prey on the parasites. Here
  a virus whose genes make no virions is a [parasite](../evolution.md#parasites)
  and needs another virus in the same robot to get copied.
- **Template addressing.** Tierra's jumps don't count instructions. They
  look for a matching pattern of no-op instructions, so inserting code
  doesn't break them. The [marker code](../environments.md#genetic-codes)
  (`mark` and `seek`) does the same.

## Avida

Avida (Ofria, Adami, Lenski and others) gives each digital organism its
own CPU and pays it extra CPU time for doing logic tasks on its inputs.
Lenski and colleagues used it to show complex features (like computing
EQU) evolving step by step from simpler ones (Nature, 2003). Here, worlds
can pay robots in energy for [sums](../environments.md#sums). Robots
don't evolve the ability from scratch, but a robot written to do it takes
over a world that pays for it.

Avida's per-organism CPU, with sensors and motors on memory-mapped ports,
is also the model for the [robots' programs](../life.md).

## Conway's Life and Lenia

Conway's Game of Life is one of the [habitat starters](../habitat.md).
Bert Chan's Lenia (Complex Systems, 2019) makes Life continuous: real
values in place of on and off, smooth kernels in place of counting
neighbours. It grows creature-like spots and worms that glide. The marsh
grows its food as a [Lenia bloom](../environments.md#the-bloom), so food
has a shape that moves and can be grazed bare.

## The edge of chaos

Chris Langton (Physica D, 1990) argued that computation is richest in
systems poised between order and chaos. In cellular automata that's
where small changes sometimes die out and sometimes spread. "Edge of
chaos" is a loose idea, but it's a useful question to ask of a world:
would it come out the same if you ran it again?
[Five futures](../environments.md#five-futures) and
[sweeps](../environments.md#sweeps) ask exactly that, by copying a world
and running the copies on with different luck.

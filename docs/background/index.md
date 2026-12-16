# Where the ideas come from

gensymbiosis started as a plain question about software: what if a
running service could be changed from the outside while it runs? A world
of robots and computer viruses grew on top of that, and then a public
health centre to look after them. Most of what's in it is borrowed. These
pages say where each piece comes from, what it was for in its own field,
and what it does here.

Six strands run through it:

- **[Live programming](live-programming.md).** A service whose behaviour
  is data you can rewrite while it runs, from a REPL, over HTTP, or by an
  agent. This is the soil everything else grows in.
- **[Artificial life](artificial-life.md).** Tierra, Avida, Core War and
  Lenia: programs that copy themselves, compete for CPU, and evolve.
  The robots and viruses are their descendants.
- **[Molecular biology](biology.md).** Genomes as bytes, a ribosome that
  reads them, genetic codes that differ by world, gene duplication,
  satellite viruses and proviruses. And the bioinformatics tools (BLAST,
  Mash, phylogenies) that the Lab uses to look at it all.
- **[Epidemiology](epidemiology.md).** S, I and R; surveillance that is
  late and noisy; people who keep apart when they hear things are bad;
  vaccines that stop disease but not spread.
- **[Cybernetics](cybernetics.md).** Ashby's homeostat and law of
  requisite variety, Beer's Viable System Model, Pask's Musicolour. These
  shape the monitoring centre and some of the robots.
- **[Program synthesis](program-synthesis.md).** DreamCoder and Stitch
  learn libraries of reusable code from the programs they've seen. Here,
  worlds dream at night and learn words for common runs of genome.

## How the ideas are used

Each idea goes in as a small, switchable mechanism. Most are off by
default, or on in one environment only, so you can compare a world with
it against a world without. Where the docs report results, they're from
a few local runs, and they say so. Many of the mechanisms had no clear
effect, and the docs record that too: an idea that did nothing here is
still worth knowing about.

The aim isn't a faithful model of any of these fields. It's a toy that's
rich enough that ideas from them have somewhere to land, so you can poke
at them and watch what happens.

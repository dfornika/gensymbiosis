# Hosts and viruses

The server keeps a world of living things that runs whether or not a page is
open: hosts, and computer viruses that infect them. It is a software
simulation, nothing more.

- **Genomes are bytes.** Hosts are robots and viruses are computer
  viruses, and each has a genome of bytes (0-255) that does nothing by
  itself. Each byte names one of about 40 opcodes, with many bytes to each
  opcode, laid out so that most single bit flips land on the same opcode or
  a related one (silent mutations). `start` and `stop` mark genes, some
  opcodes read the bytes after them as operands (so an insertion shifts the
  frame), and a few bytes do odd things: `halt` jams the reader, `skip`
  eats a byte, `echo` makes the last protein again. Bytes 240-255 are
  macros: `(macro reproduce 22)` expands into a whole gene before
  translation, like RNA processing. The world keeps its own macro table;
  two are written by hand for now.
- **The ribosome.** At birth a stack of transducers reads the bytes
  (decode, expand macros, translate genes) under a step budget and makes
  proteins. Three kinds: enzymes are the old gene vocabulary
  (`(map (+ 5))`, `(filter even?)`, `(tag odd? :virion)`...) chained to turn
  food into energy; structural proteins are body parts, receptors, virus
  coats, antivirus signatures, copy fidelity and integrase; program proteins
  run every tick on a tiny CPU each robot has, with registers and
  memory-mapped ports (`energy`, `food`, `crowd`... in; `eat`, `move`,
  `divide`, `shed`, `rest` out; `m0`-`m2` kept between ticks), under a step
  budget of its own.
- **Assembly.** `dna/assemble` turns mnemonics into bytes and
  `dna/disassemble` (or `listing`) goes back:
  `[(gene (map (+ 5))) (macro reproduce 22) (gene (part :wheel) (receptor 3))]`.
  The world starts from hand-written genomes built from modules
  (`gensymbiosis.life.modules`): hosts `tinker`, `drifter`, `warden`;
  viruses `worm` and `rootkit`. Anywhere a genome is asked for, hex, bytes,
  assembly or an old gene vector all work.
- **Living.** Every tick (half a second) each robot's programs run, then it
  gets a few numbers from its surroundings and runs them through its
  enzymes. Numbers that come out are food; bytes, proteins, CPU steps and
  moving cost energy; receptors help it feed but are how viruses get in.
  Dividing copies the bytes with mutation (bit flips, substitutions,
  insertions, deletions, duplications, inversions) and sometimes crossover
  with a neighbour where their sequences line up. Robots that starve or grow
  old die.
- **Infection (S/I/R).** A free virus whose coat fits one of a host's
  receptors (the same site or one bit off) splices its bytes into the
  host's genome at a gene boundary, unless the host carries an antivirus
  signature found in the virus. The infected host's ribosome now reads the
  virus's genes too: a `:virion` token or a `shed` from its program costs
  it energy and releases a new virus, which may pick up some of the
  host's bytes. Hosts recover (the viral bytes are cut out) and stay
  immune for a while, and remember viruses enough like the ones they've
  had. When things go quiet, a new virus spills over from the hosts' own
  genes, with a coat that fits them. Starters: `worm` (coat 3, sheds on
  odd numbers), `rootkit` (coat 5, integrase, a timed wake gene) and
  `phage` (coat 1, which fits most hosts, and a macro of its own).
- **Timed genes.** `(timer period jitter)` in a gene makes its proteins
  work only part of the time: for a sixth of every period x 16 ticks,
  shifted by up to jitter x 16 ticks per robot. With no jitter a whole
  lineage keeps time together. Drifters hibernate in season this way.
- **Latency.** A virus with integrase isn't cut out on recovery: it stays
  as a provirus, is passed on at division, and wakes up (the host is
  infected again) when one of its timed virion genes comes on, or now
  and then by itself (`:reactivation`). The census counts `latent` hosts.
- **Macros of their own.** A virus can carry macros, which the host's
  ribosome uses while it's infected (or holds the provirus), so one byte
  of the virus can stand for a whole gene. Each environment can read the
  macro bytes its own way too (`macros` in its namespace): on the
  highlands moon, `reproduce` doesn't divide when it's crowded, so the
  same migrant genome behaves differently there.
- **Through the portals.** While a page is open, now and then a host or a
  virus leaves the server's world through a portal and comes out on the
  canvas, drawn in its family's colour with a ring for its state (green
  susceptible, red infected, blue recovered); viruses are small squares. On
  the page, a virus that touches a susceptible host infects it. One that
  drifts into a portal's mouth goes back into the server's world. Ones left
  on the page when it closes are gone. The chart in the corner is the
  server's census.
- **Kept.** Lineage (who came from whom) is remembered, for family trees in
  Newick (`phylogeny`). With XTDB, the world is saved every minute and on
  shutdown, and comes back on start.
- **Playing.** From the server tab: `(census)`, `(organisms :kind :virus)`,
  `(organism "h12")`, `(strains)`, `(express '[(map inc) (tag even? :divide)] [1 2 3])`,
  `(disassemble "h12")`, `(assemble '[(gene (part :arm))])`, `(translate bytes)`,
  `(starters)`,
  `(phylogeny :virus)`, `(release! :virus '[(tag even? :virion)])`,
  `(vaccinate! "v40" 0.5)`, `(cull! "h12")`, `(life-params)`,
  `(set-life-params! {:contact 0.1})`, `(reset-life!)`. The page program
  sees the gene code as `life/...` and the census as `(page/census)`; its
  **life** cell can be rewritten like the rest. The canvas's Reset doesn't
  reset the server's world: `(reset-life!)` does.

### Names and profiles

Every robot is named at birth from its genome
(`src/main/gensymbiosis/life/names.cljc`): two syllables and an ending, each
picked by one third of its bytes, so a mutation changes at most one part
and relatives sound alike (Tavo, Tavek, Tamek). A virus written in later
doesn't rename it, and the name travels with it through portals. The API
and MCP show it as `name`; ids (serials) stay on tree labels and in logs.

Click a robot on the canvas for its profile: a big portrait, its name,
serial, parent and age, how it's doing (healthy, infected or recovered, and
hungry or well fed), and up to three traits read from its genes, each with
the reason (hover it). **Rename** gives it a name of your own; renames are
kept in this browser, so each player has their own. Escape or × closes it.

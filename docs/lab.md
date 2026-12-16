# The lab

The **Lab** tab is a repair bench. Pick an environment (and robots,
viruses or both) and it pulls a random sample of up to 60 organisms out of
the server's world, each with its sprite. Pick one and it's on the bench:

- **Firmware:** its genome as assembly, one instruction a line, ready to
  edit (hex or a vector of bytes work too). The sprite and everything below
  follow your edits.
- **Genome map:** the genome drawn the way a genome browser would: genes
  as arrow blocks on a line, pointing the way the ribosome reads, coloured
  by class (reproduction, coat or receptor, viral, timed, defence,
  behaviour, body, metabolism, and learnt dream words left outside any
  gene), with the gaps between them as bare line. Under it, one cell per
  byte in hex, aligned to the genes: operand bytes are grey, a tick marks
  where each instruction begins, and start and stop opcodes are boxed in
  green and red (▶ and ■), so each open reading frame runs from a green box
  to a red one. Pick a gene, or any byte, to see its assembly beside its
  bytes, line by line; hovering a line lights up its bytes in the track.
  There's one strand, so every arrow points right.
- **Genes:** an ORF finder and annotator: each gene with its bytes, what it
  makes and what that's for (digestion, reproduction, movement, body,
  receptor, coat, integrase, a timed gene...).
- **Distances:** each pulled organism shows its Mash distance from the
  genome on the bench (MinHash bottom sketches of 4-byte k-mers), so near
  relatives stand out.
- **Search sample:** BLAST style. Seeds are shared runs of four opcodes (so
  synonyms seed too); the 40 best-seeded genomes are lined up with
  Smith-Waterman, scoring the same byte 3, a synonym 2, a byte of the same
  opcode family 0 and anything else -2, with gaps -3. Each hit shows the
  alignment: `|` same byte, `:` synonym, `.` same family.
- **Binding:** how it meets the other side of the sample. For a virus, its
  coats against the receptors of the robots pulled; for a robot, its
  receptors against the viruses' coats. Each coat and receptor is a 4-bit
  site, drawn as a key over a lock: teeth where the coat has a 1, notches
  where the receptor has one, and shaded columns where they disagree. A
  coat binds if no more than the world's `fit-bits` columns disagree (no
  coat binds a robot with no receptors, and only that). The panel says how
  many of the sample it binds, grouped by site, and follows your edits, so
  changing a `(coat ...)` shows at once whom the virus can reach. Coats and
  receptors made on a timer aren't counted, and binding is only the first
  step: signatures and immunity can still keep a virus out.
- **Try in sandbox:** the server runs it for 300 ticks away from the world,
  a host alone, or five copies of a virus among a copy of the environment's
  robots, and the page draws hosts, infected, latent, free viruses and
  energy over time. Nothing leaves the sandbox.
- **Release into ...:** with the token, put it into that environment.

The analysis is `gensymbiosis.life.lab` (`annotate`, `genome-map`, `gene-class`, `sketch`, `distance`,
`align`, `alignment-text`, `search`), shared by the page and the server. The
server's side is `GET /api/lab/organisms`, `GET /api/lab/organism`, `POST
/api/lab/sandbox` and `POST /api/lab/release` (token), and over MCP the
`search` and `sandbox` tools, while `disassemble` now says what each gene is
for. The Workbench tab, for the server's own definitions, is still there.

**Tree** above the sample draws it as a family tree instead of a list:
UPGMA on the Mash distances between genomes, the root on the left, each
leaf the organism's picture and id (click one to put it on the bench).
Robots and viruses mostly form clumps of their own, and a virus that has
picked up robot genes can sit near robots.

Press **Listen** on the bench to hear the firmware as the ribosome reads
it, on a little square-wave chip: one note per instruction, the opcode's
family picking the note of a pentatonic scale, the upper half of a family
an octave up, instructions with operands held longer, start and stop in
the bass, macros high, and the bytes between genes rushed through quietly.
A silent mutation (a flip in the last two bits of an opcode) leaves the tune as it was.

While it plays, a ribosome (two subunits, large over small) moves along
the genome map in time with the notes, framing the bytes of each
instruction as it's read, and a line under the map says what the gene has
built so far: `(coat 3)`, then `(coat 3) (map (+ 2))`, and a program
protein growing one CPU instruction at a time. The ‹ and › buttons beside
Listen step the ribosome by hand, one instruction at a time, silently.
Listen reads the bytes as they come, one note per instruction before
macros are expanded, so a macro is one high note; what it expands to shows
in the proteins built.

### Classic viruses

The **classics** menu on the lab puts one of three hand-written viruses on
the bench, to try in the sandbox or release into a world. They're named
after Core War warriors, but what they do comes from biology:

- **imp:** greedy. Every positive number its host eats becomes a virion,
  where the worm takes only the odd ones.
- **dwarf:** a castrator. If it's spliced in after its host's own divide
  program it stops the host dividing, so the energy goes into virions, not
  children. Spliced in first, it does nothing.
- **gemini:** a hitchhiker. It never sheds; it writes itself into its
  host's genome and rides down to the children, waking now and then.

In three local sandbox runs of 400 ticks each, starting from a fresh home,
the imp kept 103 to 158 viruses about, against the worm's 54 to 121; the
dwarf took off in two runs and died out at once in the third; and the
gemini only ever reached 2 to 4 robots. On the server tab `(starters)`
includes them, and `gensymbiosis.life.modules/classics` has them with
their notes.

### Tournament

The lab's Tournament section duels the four classics and the worm against each other in a copy of one world's robots. Each game drops 20 of each virus into the copy (no free viruses already there, no spillover) and runs it, by default for 300 ticks, twice. A virus's score is how many free copies and infections of its family there are, on average, over the second half of the game; the family is every virus whose genome still holds at least half of the entrant's 3-mers, so picking up host bytes doesn't hide it. A side wins a game if it scores at least 1 and more than one and a half times the other side. The verdict names an outright winner, a rock-paper-scissors loop if there is one, or whoever won the most games.

It's also `POST /api/lab/tournament` with `env`, `runs` (1-4) and `ticks`. The world itself doesn't move.

Results are noisy. In the marsh one run gave a loop (imp beat worm, worm beat dwarf, dwarf beat imp), while others had dwarf beating imp and gemini losing most games, since it never sheds. Home and the highlands mostly ended in draws at zero: the highlands read classic coats in the ochre code. Running more games per pair helps less than you'd hope; the outcome turns on which robots happen to be near the start.

# Molecular biology

The robots and viruses are machines, but their genomes work much the way
a cell's do. Most of the mechanisms here are simplified copies of real
molecular biology, picked because each one gives evolution something
interesting to work with.

## Genomes, genes and the ribosome

In a cell, DNA is read in three-letter codons. Start and stop codons mark
where a gene begins and ends, and the ribosome translates each gene into
a protein. Here a genome is a string of bytes, `start` and `stop` opcodes
mark genes, and a "ribosome" (a stack of transducers) reads each gene into
proteins at birth. Three kinds come out: enzymes for metabolism,
structural proteins (body parts, receptors, coats), and programs for the
robot's CPU. See [Hosts and viruses](../life.md).

Real translation has a few quirks, and some made it in:

- **Reading frames.** Some opcodes read the next byte as an operand, so
  an insertion or deletion shifts how everything after it is read: a
  frameshift.
- **Silent mutations.** The genetic code is degenerate: several codons
  mean the same amino acid, so many point mutations change nothing. Here
  many bytes map to each opcode, laid out so that most single bit flips
  land on the same opcode or a related one.
- **RNA processing.** Real transcripts are spliced and edited before
  translation. Here macros (bytes 240-255) expand into whole genes before
  the ribosome reads them, and the world [learns new
  ones](program-synthesis.md) as it goes.

## Genetic codes that differ

The standard genetic code isn't quite universal. Mitochondria and some
microbes read a few codons differently, such as a stop codon read as
tryptophan. Synthetic biologists have gone further and rewritten whole
genomes. Grome et al. built **Ochre**, an *E. coli* that uses only one
stop codon and frees the others for new uses (Nature, 2025;
[doi:10.1038/s41586-024-08501-x](https://doi.org/10.1038/s41586-024-08501-x)).
A recoded organism can resist viruses written in the old code, because
their genes no longer translate properly.

Here each world can have its own [genetic code](../environments.md#genetic-codes).
The highlands use one called ochre, where the bytes that make viral
coats in the standard code make receptors. A virus that arrives from
another world has no coat there.

## Gene duplication

Susumu Ohno's *Evolution by Gene Duplication* (1970) argued that a
duplicated gene is free to change, because its twin keeps doing the old
job. Most new genes start this way. Duplications are one of the
mutations robots suffer, and the world's learnt words can be duplicated
too and drift apart: [paralogs](../dreams.md#paralogs).

## Viruses

The viruses borrow from several real kinds:

- **Coats and receptors.** A virus gets into a cell when its surface
  proteins fit a receptor on the cell. Here coats and receptors are
  4-bit sites, and a coat fits if no more than `fit-bits` of them
  differ. The [Lab's binding panel](../lab.md) draws this as a key and a
  lock.
- **Latency.** Retroviruses and herpesviruses can integrate into or hide
  in the host's genome and wake later. A virus with integrase here
  becomes a provirus, is inherited at division, and can reactivate.
  The **gemini** classic rides down to a robot's children this way, like
  an endogenous retrovirus.
- **Satellites.** Some real viruses, such as hepatitis delta, can't
  replicate alone and need a helper virus in the same cell. The
  **satellite** starter is a coat and nothing else. See
  [Parasites](../evolution.md#parasites).
- **Parasitic castration.** Some parasites stop their host reproducing
  and use the energy it saved. The **dwarf** classic stops a robot
  dividing, so its energy goes into virions.

## The Red Queen

Leigh Van Valen (1973) noticed that a species' chance of going extinct
doesn't fall with how long it has lasted. He explained it with the Red
Queen from *Through the Looking-Glass*: "it takes all the running you can
do, to keep in the same place." Hosts and parasites are the classic case.
Each adapts to the other, so neither gets ahead for long. With
`fit-bits` at 0, coats must match receptors exactly, and the robots and
viruses can be seen chasing each other's sites round. See
[The Red Queen](../evolution.md#the-red-queen-and-leaky-patches).

## Bioinformatics

The [Lab](../lab.md) is a small bioinformatics workbench, using the same
tools people use on real genomes, scaled down:

- **ORF finding and annotation:** finding the genes between start and
  stop, and saying what each is for.
- **Genome maps:** genes as arrows on a line, as in a genome browser.
- **Mash distances:** Ondov et al.'s Mash estimates the distance between
  genomes from MinHash sketches of their k-mers, without aligning them
  (Genome Biology, 2016;
  [doi:10.1186/s13059-016-0997-x](https://doi.org/10.1186/s13059-016-0997-x)).
- **BLAST-style search:** BLAST (Altschul et al., 1990) finds short
  shared seeds and extends them into alignments. Here the extension is
  Smith-Waterman local alignment (Smith and Waterman, 1981), scored so
  that synonymous bytes count as near matches.
- **Trees:** UPGMA (Sokal and Michener, 1958) clusters genomes by
  distance into a tree. The server's `phylogeny` tool draws the real
  family tree from remembered ancestry, in Newick format.

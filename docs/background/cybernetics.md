# Cybernetics

Cybernetics, the study of control and communication in animals and
machines, gave the [monitoring centre](../monitor.md) most of its
structure. It asks a question that fits public health well: how does a
regulator keep a system in bounds when it can't see or predict everything
that disturbs it?

## Ashby's homeostat and ultrastability

W. Ross Ashby's homeostat (*Design for a Brain*, 1952) was four
interlinked units that kept themselves stable. When an "essential
variable" went out of bounds, a uniselector switch stepped the unit's
parameters to a new random setting, and kept stepping until the system
settled. Ashby called this **ultrastability**: a system that, when its
ordinary feedback fails, changes its own feedback until something works.

It shows up twice here:

- **The ultrastable controller** on the Monitor redraws its knobs at
  random when infection stays past its limit for too long.
- **[Ultrastable robots](../evolution.md#ultrastable-robots)** do the same
  from the bottom up. A robot that can't find enough food gets stressed,
  and a stressed robot's children mutate more: it shakes its own genes.

## The law of requisite variety

Ashby's law (*An Introduction to Cybernetics*, 1956): only variety can
absorb variety. A regulator can only hold an outcome steady if it has at
least as many distinct responses as the disturbances have distinct forms.
The Monitor's [variety ledger](../monitor.md#the-variety-ledger) counts both
sides in bits. One signature at a time against a swarm of mutants leaves a
gap, and the law says that gap can't be closed by trying harder with the
same response.

## Beer's Viable System Model

Stafford Beer (*Brain of the Firm*, 1972) described any organisation that
survives as five nested systems. The ones used here:

- **System 2, coordination:** damping oscillation between parts that each
  act sensibly on their own. Here, [coordinated gates](../monitor.md#coordination)
  hold for a while after they change.
- **System 3, resource bargaining:** handing out resources to the operating
  parts. Here, the [dose rationer](../monitor.md#the-dose-rationer). It made
  things worse, which taught something: sharing by reported need starves the
  place where the next outbreak starts.
- **System 3\*, the audit:** sporadic direct inspection, to check the
  reports. Here, [random audits](../monitor.md#random-audits).
- **The algedonic channel:** a pain signal that bypasses the normal
  hierarchy and goes straight to the top. Here, [the pain signal](../monitor.md#the-pain-signal)
  locks a world down when its true infection jumps, without waiting for
  samples.

## Pask's Musicolour

Gordon Pask's Musicolour (1953 onwards) was a light show that responded to
a live musician, and got bored. A filter that kept firing on the same
input raised its threshold and stopped responding until it had rested, so
the performer had to keep changing to keep it interested.
[Bored antivirus](../evolution.md#bored-antivirus) does the same with the
robots' signatures. A signature that keeps firing tires, so a common strain
can slip past defences built for it.

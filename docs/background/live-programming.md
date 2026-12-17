# Live programming

The first commit had no robots in it. It was a Clojure service whose
endpoints were **definitions**: named forms, versioned, that could be
replaced over HTTP while the server ran. Everything since has kept that
shape: behaviour is data, it can be changed while it runs, and every
change is kept so it can be undone.

## Lisp images and the REPL

Lisp and Smalltalk systems have long been worked on from the inside: you
connect to the running image and redefine functions while it runs.
Clojure inherits this. The REPL (and nREPL, which editors like CIDER
speak) is how most Clojure programmers work, and it's how
gensymbiosis is meant to be worked on too. See
[Connecting your editor](../running.md#connecting-your-editor-nrepl).

What gensymbiosis adds is that the same kind of change can come from
outside, over HTTP or the [Model Context Protocol](../mcp.md), and be
guarded when it does.

## Code as data, guarded

A definition arrives as text and is read as data before anything runs.
That makes two things possible:

- **A guard.** The form is walked and every symbol is checked against an
  allowlist of pure functions before it's compiled (see
  [Safety](../safety.md)). This is a guard rail, not a sandbox.
- **Examples as a gate.** A new version goes live only if it gives the
  right output for each example it carries. This borrows from test-driven
  development and from programming by example: the examples are a small
  spec the code has to meet.

Every version is journaled, to XTDB when there is one, so a change can be
rolled back and a restart replays the history.

## Hiccup, SCI and code both ways

The habitat's view is [hiccup](https://github.com/weavejester/hiccup):
HTML written as Clojure vectors, so the server can send a page as data
and the browser draws it. Click handlers in it are data too: an event
map, not a function. So the server writes the page and the page writes
the server's world.

The canvas used to go further: its program was a handful of Clojure cells
run in the browser by [SCI](https://github.com/babashka/sci), the Small
Clojure Interpreter, so the server could send code to every open page and
pages could send code back. That was fun but slow, so the canvas is
compiled now ([The canvas](../canvas.md)). Code sent to the server (the
playground and evolved definitions) runs in Clojure's own `eval`, behind
the token, and never in public mode.

## Transducers as enzymes

Clojure's transducers are composable steps of a transformation, such as
`(map inc)` or `(filter even?)`, that don't care where the data comes
from. They're a good fit for enzymes. Each one does a small thing to what
passes through, and chaining them makes a pathway. A robot's metabolism
is literally a composed transducer over the numbers it eats. That's
where the genome model started, before the bytes and the ribosome came
along (see [Molecular biology](biology.md)).

## Agents in the loop

The [MCP server](../mcp.md) gives an agent the same levers a person has:
define and roll back, poke the habitat, and play epidemiologist on the
world. Tool errors, such as a failing example or a guard rejection, come
back as messages the agent can read and fix. The service is something a
person and an agent can both work on while it runs.

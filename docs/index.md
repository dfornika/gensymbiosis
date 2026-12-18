# gensymbiosis

![The canvas: robots and viruses on the home station, with the Environments panel](assets/canvas.png)

A world of robots and computer viruses that evolves on a server while you
watch, and a public health centre for looking after it. Robots have
genomes of bytes, read at birth by a ribosome into enzymes, body parts and
programs. Viruses splice themselves in. Worlds learn words in their
dreams. You can sample, sequence, patch, lock down, or rewrite the rules
while it all runs.

Underneath it's an experiment in a Clojure service that can be changed
while it runs: from a REPL, over HTTP, or by an agent over MCP.

## Where to start

- **[Running it](running.md):** start the server and the UI, connect an
  editor, keep state in XTDB.
- **[Hosts and viruses](life.md):** how genomes, the ribosome, infection and
  evolution work.
- **[Where the ideas come from](background/index.md):** the artificial life,
  biology, epidemiology, cybernetics and program synthesis the game borrows
  from, and what each piece does here.
- **[Driving it from Claude Code](mcp.md):** connect an agent and play
  epidemiologist.

## The pages

| | |
| --- | --- |
| **The world** | [Hosts and viruses](life.md), [Environments](environments.md), [Day, night and dreams](dreams.md), [Arms races and other knobs](evolution.md) |
| **Playing** | [The canvas](canvas.md), [The lab](lab.md), [The monitoring centre](monitor.md), [The server's own agents](agents.md), [The habitat](habitat.md) |
| **The service** | [Running it](running.md), [Logs, traces and metrics](observability.md), [HTTP endpoints](api.md), [MCP](mcp.md), [Code layout](architecture.md), [Safety](safety.md) |
| **Background** | [Live programming](background/live-programming.md), [Artificial life](background/artificial-life.md), [Molecular biology](background/biology.md), [Epidemiology](background/epidemiology.md), [Cybernetics](background/cybernetics.md), [Program synthesis](background/program-synthesis.md) |

## Building these docs

The site is built with [MkDocs](https://www.mkdocs.org/) and the
[Material](https://squidfunk.github.io/mkdocs-material/) theme, from
`mkdocs.yml` at the top of the repo:

```sh
pip install -r docs/requirements.txt
mkdocs serve          # http://127.0.0.1:8000, reloads as you edit
mkdocs build --strict # what CI runs: fails on broken links
```

CI builds the site on every push and pull request. Deploying it to GitHub
Pages is switched off until the repo variable `PAGES_ENABLED` is `true`
(and Pages is set to deploy from GitHub Actions in the repo's settings).

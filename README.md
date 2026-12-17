# gensymbiosis

![The canvas: robots and viruses on the home station, with the Environments panel](docs/assets/canvas.png)

A world of robots and computer viruses that evolves on a server while you
watch, and a public health centre for looking after it. Robots have
genomes of bytes, read at birth by a ribosome into enzymes, body parts and
programs; viruses splice themselves in; worlds learn new words in their
dreams. Sample and sequence them, patch and lock down, or rewrite the rules
while it all runs, by hand or with Claude over MCP.

Underneath, it's an experiment in a Clojure service that can be changed
while it runs: from a REPL, over HTTP, or by an agent.

```sh
npm install && npx shadow-cljs release app
clojure -M:run    # then open http://127.0.0.1:8080/ui/
```

**Docs** are in [`docs/`](docs/index.md): [running it](docs/running.md) (including [public mode and Google sign-in](docs/running.md#signing-in)),
[how the world works](docs/life.md), the [HTTP API](docs/api.md) and
[MCP tools](docs/mcp.md), and [where the ideas come from](docs/background/index.md).
To browse them as a site: `pip install -r docs/requirements.txt && mkdocs serve`.

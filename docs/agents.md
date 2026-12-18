# The server's own agents

Besides the players' own AI agents, which connect over [MCP](mcp.md), the
server can run agents of its own: language models on Amazon Bedrock that
check in on the game from time to time and act in it through tools. The
first is **the Overseer**. It reads the whole game, posts decrees on the
[Monitor](monitor.md), and keeps a private notebook. A Rebel Command for
the rebels' side comes next.

In Stafford Beer's terms (see [Cybernetics](background/cybernetics.md)),
the Monitor's controller is System 3, spending a budget on interventions,
and its audits are System 3*. The Overseer is System 5, the part that
decides what the whole is for.

## How a check-in works

An agent isn't watching all the time. Each check-in is one short
conversation with a model:

1. **It wakes** with its prompt, the notebook it wrote last time, and a
   briefing. The briefing covers every world, every side's robots and
   store, the rebels, who's playing, the Monitor's recent log, and its own
   recent decrees.
2. **It calls its tools** a few times.
3. **It ends** by writing its notebook again. The notebook is all it
   remembers.

There are three kinds of check-in. Each has its own model and length:

| Kind | When | Meant for |
|---|---|---|
| Daily | The first of the day, after a set hour (Pacific) | The long look: taking stock and setting a course |
| Broad | Every hour or so, whether anyone is playing or not | Seeing what's changed; broad moves |
| Quick | Every 15 minutes or so, while someone has a page open | Answering what's happening now |

## Turning them on and off

- **Nothing calls a model** unless the server runs with
  `GENSYMBIOSIS_AGENTS=true`. The deploy sets it; pass `-c agents=false`
  to `cdk deploy` to leave it off.
- **Each agent starts off.** An admin turns it on at **/auth/agents**,
  linked from the start page.

That page also shows each agent's check-ins, what they cost, its decrees
and its notebook, and lets you edit its prompt.

**Spending is capped.** Each agent has a daily cap, $1 to begin with, and
all agents share a monthly cap, $25. Spending is counted from the tokens
each answer reports, at the prices in `gensymbiosis.agents/models`. A
check-in stops once the day's money is gone, and none start until the
next day. Players never see costs.

## Prompts

Each agent's default prompt is in `resources/agents/<agent>.md`. The repo
is public, so the defaults are general. A server can have prompts of its
own: save one on the admin page and it's written to
`<GENSYMBIOSIS_AGENTS_DIR>/prompts/<agent>.md`, on the deployment's EFS
(`/data/agents`). Players can't read it. "Back to the default" deletes it.

## Models

Any model on Bedrock that does tool use through the Converse API will
work. The ones on offer are in `gensymbiosis.agents/models`:

- **Claude Haiku 5.5 and Sonnet 5.5.** Called through `ca.` inference
  profiles, so nothing leaves Canada.
- **Claude Haiku 4.5.** Available through a global profile only.
- **Amazon Nova Lite and Nova 2 Lite.**

Before an account can call Claude models, it has to:

- accept each model's AWS Marketplace agreement;
- submit Anthropic's use-case form.

Both are done once, in the Bedrock console.

USD per million tokens (input / output), ca-central-1, December 2026:

| Model | Input | Output | One check-in (8 turns) |
|---|---|---|---|
| Claude Haiku 5.5 | 0.11 | 0.55 | about $0.007 |
| Claude Sonnet 5.5 | 2.20 | 11.00 | about $0.13 |
| Claude Haiku 4.5 (global) | 1.00 | 5.00 | about $0.07 |
| Amazon Nova Lite | 0.064 | 0.256 | about $0.003 |
| Amazon Nova 2 Lite (global) | 0.32 | 2.67 | about $0.02 |

## Running agents locally

1. Set `GENSYMBIOSIS_AGENTS=true` and give the server AWS credentials that
   can call Bedrock.
2. If you sign in with `aws login`, export them first:
   `eval "$(aws configure export-credentials --format env)"`.
3. Without sign-in there's no admin page, so drive the agents from the
   REPL, for example:

```clojure
(require '[gensymbiosis.agents :as agents] '[gensymbiosis.playground :as pg])
(def sys @pg/system)
(agents/set-settings! (:agents sys) "overseer" {:daily {:model "nova-2-lite"}})
(agents/check-in! (:agents sys) sys "overseer" :daily)
```

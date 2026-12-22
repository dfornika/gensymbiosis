(ns gensymbiosis.mcp
  "A Model Context Protocol server over the genome, so an agent such as
  Claude can read, change and call definitions as tools.

  This namespace is transport-free: `handle` takes one decoded JSON-RPC
  message (keyword keys) and returns the response map, or nil for a
  notification. gensymbiosis.http.mcp-api puts it on POST /mcp
  (MCP's Streamable HTTP transport, plain JSON responses only)."
  (:require [clojure.string]
            [gensymbiosis.cells.storm-link :as storm]
            [gensymbiosis.cells.tools :as cells]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.http.limits :as limits]
            [gensymbiosis.life.cpu :as cpu]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.pilot :as pilot]
            [gensymbiosis.playground :as playground]
            [gensymbiosis.starters :as starters]
            [gensymbiosis.store :as store]
            [gensymbiosis.surveillance :as surveillance]
            [gensymbiosis.world :as world]))

(def supported-protocol-versions
  "Newest first. We answer with the client's version when we know it."
  ["2025-11-25" "2025-06-18" "2025-03-26"])

(def server-info {:name "gensymbiosis" :version "0.9.0"})

(def instructions
  (str "gensymbiosis is a running Clojure service whose behaviour lives in named definitions. "
       "Each definition is one Clojure form that evaluates to a function of one argument, "
       "called with {:query-params {...} :body <json> :state <app state>} (keyword keys) and returning data. "
       "Source is checked against an allowlist of pure clojure.core, clojure.string (alias str) and "
       "clojure.set (alias set) functions: no Java interop, eval, I/O or def. "
       "Give `define` examples so a broken version never goes live; use `rollback` to undo. "
       "There is also a habitat: a live world shaped by two definitions, habitat-step "
       "(fn [{:keys [world event]}] new-world) and habitat-view (fn [{:keys [world]}] hiccup). "
       "A person may be watching it in a browser, clicking things whose events come back to habitat-step. "
       "Hiccup in the view may use :on-click with an event map as its value. If the world has :tick-ms, "
       "habitat-step also gets {:type \"tick\"} that often. Use `habitat` to look at it, `habitat_event` "
       "to poke it, `set_world` to replace the world, and `load_starter` (see `list_starters`) for ready-made ones. "
       "Finally, `eval` runs any Clojure on the server, unguarded, in a namespace with helpers ((help) lists them): "
       "among them (program), (set-cell! id source) and (page-eval! form) reach the canvas page, whose own code "
       "is a program of SCI cells running in every open browser, and (every! k ms f) starts a loop. "
       "Last, and liveliest: a world of robots (hosts) and computer viruses runs on the server all the time, "
       "a software artificial-life simulation. Every organism has a genome of bytes (sent as hex). At birth "
       "a ribosome reads it, like a CPU: start and stop opcodes mark genes, and each gene makes proteins. "
       "Enzymes are small lists like (map (+ 3)) or (tag odd? :virion) that stand for transducers, composed "
       "in order over a batch of numbers each tick: numbers in the food band feed a host. Structural proteins "
       "are body parts, receptors, viral coats (a coat must fit a receptor to get in), antivirus signatures, "
       "fidelity and integrase. Programs like (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide)) "
       "run each tick on the robot's CPU, reading sensors and writing motors (eat, move, divide, shed, rest). "
       "Viral bytes written into a host make viral proteins there, and new viruses. Hosts are S, I or R. "
       "Genomes can be given as hex, as bytes, as assembly (a vector like [(gene (map (+ 6)) (receptor 3)) "
       "(macro reproduce 22)]) or as a vector of enzymes; `disassemble` turns bytes back into assembly. "
       "`census` shows how it's going, "
       "`wait` lets some ticks pass and shows what changed (use it after an intervention), `strains` "
       "lists the viral genomes going round, "
       "`sample` and `organism` let you look closely (with ancestry; the recently dead too), `phylogeny` draws the family "
       "tree in Newick, `express` tries a genome on numbers "
       "without touching the world, `disassemble` reads one, and `release`, `vaccinate`, `cull` and `life_params` change it. "
       "There are several environments, each its own world with its own numbers and food, defined by a "
       "small Clojure namespace you can rewrite (`environments`, `environment`, `define_environment`), "
       "joined by links that carry organisms between them (`link_environments`). The life tools take an "
       "optional `env` (default home, the world the pages see)." cells/instructions storm/instructions))

;; ---------------------------------------------------------------------------
;; Tools

(def ^:private name-schema
  {:type "string" :pattern (str evolve/name-pattern)
   :description "Definition name: lower-case letters, digits and dashes, starting with a letter."})

(def ^:private base-tools
  [{:name "list_definitions"
    :description "List every definition with its active version and number of versions."
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}

   {:name "get_definition"
    :description "One definition: the active version and every version's source, author, time and examples."
    :inputSchema {:type "object" :properties {:name name-schema} :required ["name"]}
    :annotations {:readOnlyHint true}}

   {:name "define"
    :description (str "Compile source and make it the new active version of a definition. "
                      "If examples are given, every one must pass (outputs compared as JSON) or the "
                      "new version is refused and the current one stays live.")
    :inputSchema {:type "object"
                  :properties {:name name-schema
                               :source {:type "string"
                                        :description "One Clojure form evaluating to (fn [input] ...)."}
                               :examples {:type "array"
                                          :maxItems evolve/max-examples
                                          :items {:type "object"
                                                  :properties {:input {:description "The function's argument."}
                                                               :output {:description "What it must return."}}
                                                  :required ["output"]}}}
                  :required ["name" "source"]}
    :annotations {:destructiveHint false :idempotentHint false}}

   {:name "call"
    :description (str "Call the active version of a definition, exactly as GET/POST /x/{name} would: "
                      "the function receives {:query-params query_params :body body :state <current state>}.")
    :inputSchema {:type "object"
                  :properties {:name name-schema
                               :body {:description "Passed as :body."}
                               :query_params {:type "object"
                                              :additionalProperties {:type "string"}
                                              :description "Passed as :query-params."}}
                  :required ["name"]}}

   {:name "rollback"
    :description "Make the version before the active one active again."
    :inputSchema {:type "object" :properties {:name name-schema} :required ["name"]}}

   {:name "log"
    :description "Every change to the genome, oldest first."
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}

   {:name "list_starters"
    :description "Ready-made sets of definitions (some with a habitat world) that load_starter can load."
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}

   {:name "load_starter"
    :description (str "Load a starter: replace the habitat's world with the starter's (if it has one) and "
                      "define its definitions as new versions. Existing versions stay in history, so rollback works.")
    :inputSchema {:type "object"
                  :properties {:name {:type "string" :description "A name from list_starters."}}
                  :required ["name"]}}

   {:name "habitat"
    :description "The habitat now: its world, the hiccup habitat-view rendered from it, the last error, and which genes exist."
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}

   {:name "habitat_event"
    :description (str "Send an event to habitat-step, as if someone clicked something, and return the habitat "
                      "after it has been applied (or after a second, whichever comes first).")
    :inputSchema {:type "object"
                  :properties {:event {:type "object" :description "Usually {\"type\": \"...\", ...}."}}
                  :required ["event"]}}

   {:name "set_world"
    :description "Replace the habitat's world. Returns the habitat once the new world has been rendered."
    :inputSchema {:type "object"
                  :properties {:world {:description "Any JSON value; usually an object."}}
                  :required ["world"]}}

   {:name "census"
    :description (str "How the world of hosts and viruses is doing now: hosts by state (S susceptible, "
                      "I infected, R recovered and immune), free viruses, mean proteins (genes), bytes and energy per host, "
                      "and the same counts for recent ticks (oldest first) so you can see the epidemic's shape.")
    :inputSchema {:type "object"
                  :properties {:ticks {:type "integer" :minimum 0 :maximum 240
                                       :description "How many recent ticks of history (default 40)."}}}
    :annotations {:readOnlyHint true}}

   {:name "wait"
    :description (str "Let some ticks pass (the world ticks twice a second by default), then return the census "
                      "before and after and every tick in between, as rows. Use it to watch what an intervention does.")
    :inputSchema {:type "object"
                  :properties {:ticks {:type "integer" :minimum 1 :maximum world/max-wait-ticks
                                       :description "How many ticks to wait (default 20)."}}}
    :annotations {:readOnlyHint true}}

   {:name "strains"
    :description (str "The viral genomes going round now, most common first: for each, how many free viruses "
                      "carry it and how many hosts it's infecting, and its share of both. Also how many distinct "
                      "genomes there are. Like sequencing every case.")
    :inputSchema {:type "object"
                  :properties {:n {:type "integer" :minimum 1 :maximum 100 :description "Default 10."}}}
    :annotations {:readOnlyHint true}}

   {:name "sample"
    :description (str "Organisms picked at random, as data: id, kind, state, genome (hex), its proteins (EDN text), "
                      "energy, parent, and for an infected host the viral bytes in it. Like taking swabs.")
    :inputSchema {:type "object"
                  :properties {:kind {:type "string" :enum ["host" "virus"]}
                               :state {:type "string" :enum ["S" "I" "R"]}
                               :n {:type "integer" :minimum 1 :maximum 100 :description "Default 10."}}}
    :annotations {:readOnlyHint true}}

   {:name "organism"
    :description (str "One organism by id (like h12 or v40): its genome as hex and as a disassembly listing, the "
                      "proteins its ribosome made, its line of ancestors back as far as the world "
                      "remembers, and for a living robot its energy budget: what it earns and spends a tick, "
                      "line by line, and so how long until it starves, can divide or dies of old age. "
                      "Recently dead or departed organisms are kept too, with alive false, the tick they "
                      "died and why (starved, old age, infected a host, expired, culled, left for another world...).")
    :inputSchema {:type "object" :properties {:id {:type "string"}} :required ["id"]}
    :annotations {:readOnlyHint true}}

   {:name "express"
    :description (str "Read a genome with the ribosome and run numbers through its enzymes, as a host would each "
                      "tick, and see what comes out (and how many steps it took), with its bytes, its proteins and "
                      "one run of its programs (motors written, from a robot with 20 energy that ate 4 last tick). "
                      "A lab bench: the world doesn't change. Numbers from "
                      genes/limit " down are kept; tokens are :divide and :virion.")
    :inputSchema {:type "object"
                  :properties {:genome {:type "string"
                                        :description (str "Hex bytes (\"04 28 05 0c\"), or EDN: assembly such as "
                                                          "\"[(gene (map (+ 5)) (tag (> 12) :divide)) (macro reproduce 22)]\", "
                                                          "or a plain vector of enzymes such as \"[(map (+ 5))]\".")}
                               :inputs {:type "array" :items {:type "integer"} :maxItems 64
                                        :description "Default: 8 random numbers from 0 to 19, as the world gives."}}
                  :required ["genome"]}
    :annotations {:readOnlyHint true}}

   {:name "disassemble"
    :description (str "A genome as a disassembly listing (offset, bytes, assembly; a dot marks bytes outside any "
                      "gene), its genes, the proteins the ribosome makes from it, and assembly you can edit and "
                      "pass to `release` or `express`. Give an organism's id, or a genome. Also the macro table.")
    :inputSchema {:type "object"
                  :properties {:id {:type "string" :description "An organism, alive or recently dead."}
                               :genome {:type "string" :description "Hex bytes, or EDN assembly or enzymes."}}}
    :annotations {:readOnlyHint true}}

   {:name "search"
    :description (str "Find organisms in the world like a genome, BLAST style: a random sample (up to n) is "
                      "seeded on shared runs of four opcodes, then the best are lined up with Smith-Waterman "
                      "(same byte 3, a synonym 2, same opcode family 0, else -2; gaps -3). Each hit has its "
                      "score, the share of aligned bytes that are the same opcode, the Mash distance from the "
                      "query's sketch, and the alignment (| same byte, : synonym, . same family).")
    :inputSchema {:type "object"
                  :properties {:id {:type "string" :description "Search with this organism's genome."}
                               :genome {:type "string" :description "Or with this genome (hex, or EDN assembly)."}
                               :kind {:type "string" :enum ["host" "virus"] :description "Default both."}
                               :n {:type "integer" :minimum 1 :maximum 400 :description "How many to sample (default 200)."}
                               :hits {:type "integer" :minimum 1 :maximum 20 :description "Default 5."}}}
    :annotations {:readOnlyHint true}}

   {:name "sandbox"
    :description (str "Try a genome on the bench without touching the world: a host alone (the world's "
                      "numbers, food and macros, no viruses), or five copies of a virus among a copy of the "
                      "world's hosts. Runs up to 400 ticks and returns a census row every `every` ticks.")
    :inputSchema {:type "object"
                  :properties {:kind {:type "string" :enum ["host" "virus"]}
                               :id {:type "string" :description "Use this organism's genome."}
                               :genome {:type "string" :description "Or this genome (hex, or EDN assembly)."}
                               :ticks {:type "integer" :minimum 1 :maximum 400 :description "Default 200."}
                               :every {:type "integer" :minimum 1 :description "Default 20."}}
                  :required ["kind"]}
    :annotations {:readOnlyHint true}}

   {:name "forecast"
    :description (str "How predictable is a world? Runs a few copies of it forward (runs, default 5, at "
                      "most 8; ticks, default 200, at most 400), each with its own luck, without touching "
                      "it, and returns each future's infected share over time and how far apart they end "
                      "up (mean, spread, low, high). Futures that agree mean an orderly world; ones that "
                      "scatter mean it's near chaos.")
    :inputSchema {:type "object"
                  :properties {:runs {:type "integer" :minimum 2 :maximum 8}
                               :ticks {:type "integer" :minimum 10 :maximum 400}}}
    :annotations {:readOnlyHint true}}

   {:name "tournament"
    :description (str "Viruses duel in pairs, round robin, each pair among its own copy of a world's robots "
                      "(with none of its free viruses), 20 of each let loose together. A virus scores its "
                      "free copies plus the robots it's infecting, averaged over the second half, and its "
                      "descendants count for it while they're at least half alike; it wins a pair by scoring "
                      "at least 1 and half again what the other does. Enter your own: entrants maps a name "
                      "to a genome (hex or EDN assembly, at most 48 bytes) or to the id of a virus in that "
                      "world, to try the strain going round. The lab's classics (imp, dwarf, gemini) and the "
                      "worm join unless classics is false; at most 6 entrants in all. Returns every game and "
                      "the standings (2 points a win, 1 a draw), and each entrant's proteins, with a warning if it can't "
                      "infect or copy itself. Duels are chancy: run it more than once before trusting a ranking. "
                      "The world itself isn't changed.")
    :inputSchema {:type "object"
                  :properties {:entrants {:type "object" :additionalProperties {:type "string"}
                                          :description "Name -> genome (hex or assembly) or a virus id."}
                               :classics {:type "boolean" :description "Include the classics and the worm (default true)."}
                               :runs {:type "integer" :minimum 1 :maximum 2 :description "Duels per pair, default 2."}
                               :ticks {:type "integer" :minimum 20 :maximum 300 :description "Default 200."}}}
    :annotations {:readOnlyHint true}}

   {:name "sweep"
    :description (str "Where does a world tip? Tries one setting (param: contact, mutation, virus-mutation, "
                      "fit-bits, recovery or virus-ttl) at several values (default a spread of them, at "
                      "most 8), runs a few futures of a copy of the world for each (runs default 4, ticks "
                      "default 150), and returns how each ends: mean infected share and spread. wildest is "
                      "the value whose futures scatter most, the closest to the edge of chaos. The world "
                      "itself isn't changed.")
    :inputSchema {:type "object"
                  :properties {:param {:type "string" :enum ["contact" "mutation" "virus-mutation" "fit-bits"
                                                             "recovery" "virus-ttl"]}
                               :values {:type "array" :items {:type "number" :minimum 0} :maxItems 8}
                               :runs {:type "integer" :minimum 2 :maximum 8}
                               :ticks {:type "integer" :minimum 10 :maximum 400}}
                  :required ["param"]}
    :annotations {:readOnlyHint true}}

   {:name "phylogeny"
    :description (str "A family tree of living organisms in Newick: up to n hosts or viruses picked at "
                      "random, joined through their remembered ancestors. Branch lengths are in ticks; "
                      "single lines of descent are folded into branches.")
    :inputSchema {:type "object"
                  :properties {:kind {:type "string" :enum ["host" "virus"] :description "Default virus."}
                               :n {:type "integer" :minimum 2 :maximum 100 :description "Default 20."}}}
    :annotations {:readOnlyHint true}}

   {:name "release"
    :description (str "Put a new host or virus with the given genome into the world. Returns it. Hosts need "
                      "a program or a (tag ... :divide) to reproduce, and receptors to be infected (and fed better); "
                      "viruses need a coat that fits a receptor. `disassemble` a living one to start from.")
    :inputSchema {:type "object"
                  :properties {:kind {:type "string" :enum ["host" "virus"]}
                               :genome {:type "string" :description "Hex bytes, or EDN assembly or enzymes."}}
                  :required ["kind" "genome"]}}

   {:name "vaccinate"
    :description (str "Give a share of the hosts an immune memory of a virus, as if they'd had it. Hosts "
                      "stay immune to viruses with enough bytes in common. Returns how many hosts.")
    :inputSchema {:type "object"
                  :properties {:virus {:type "string" :description "A virus's id, or a genome (hex, or EDN)."}
                               :share {:type "number" :minimum 0 :maximum 1}
                               :leaky {:type "boolean" :description (str "A leaky patch: the virus still gets in and copies, "
                                                                          "but no longer costs the host energy. Default false (immune).")}}
                  :required ["virus" "share"]}}

   {:name "dreams"
    :description (str "What the world has learnt in its dreams: at each nightfall it looks over its robots' "
                      "genomes for the run of instructions that would save the most bytes as one macro, names it "
                      "with gensym and rewrites the robots that say it. Lists the words (slot, assembly, how many "
                      "robots say them) and the last nights' dreams.")
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}

   {:name "dream"
    :description "Make the world dream now, whatever the hour. Returns what it learnt (or that it found nothing worth a word)."
    :inputSchema {:type "object" :properties {}}}

   {:name "cull"
    :description "Take one organism out of the world."
    :inputSchema {:type "object" :properties {:id {:type "string"}} :required ["id"]}
    :annotations {:destructiveHint true}}

   {:name "life_params"
    :description (str "The numbers that shape the world (food, costs, contact, recovery and so on). "
                      "With `changes`, set some of them first. Returns them all.")
    :inputSchema {:type "object"
                  :properties {:changes {:type "object" :additionalProperties {:type "number"}}}}}

   {:name "environments"
    :description (str "Every environment, home first: what it's like, its parameter overrides, whether it has "
                      "its own food, its census, and its links out (rate = chance per half second that one "
                      "organism moves; moved = how many have).")
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}

   {:name "environment"
    :description "One environment with the Clojure source of its namespace."
    :inputSchema {:type "object" :properties {:id {:type "string"}} :required ["id"]}
    :annotations {:readOnlyHint true}}

   {:name "define_environment"
    :description (str "Create an environment, or rewrite one while it runs, from the text of its namespace "
                      "(real Clojure, evaluated on the server). It may define `about` (a string), `params` "
                      "(overrides for the numbers life_params shows) and `(defn food [tick] ...)` returning "
                      "the whole numbers the environment puts out that tick (hosts take their batches from "
                      "them; default 0 to 19 evenly). A new environment starts with the seed organisms; link "
                      "it to others to let organisms in. On an error nothing changes. At most "
                      environments/max-environments " environments.")
    :inputSchema {:type "object"
                  :properties {:id {:type "string" :description "Lowercase letters, digits and dashes, like \"reef\"."}
                               :source {:type "string"
                                        :description "e.g. \"(def about \\\"Warm and shallow\\\")\n(def params {:contact 0.1})\n(defn food [tick] (range 5 15))\""}}
                  :required ["id" "source"]}}

   {:name "link_environments"
    :description (str "Set how fast organisms move from one environment to another: rate is the chance per "
                      "half second that one host or free virus moves (0 removes the link). Links go one way.")
    :inputSchema {:type "object"
                  :properties {:from {:type "string"} :to {:type "string"}
                               :rate {:type "number" :minimum 0 :maximum 1}}
                  :required ["from" "to" "rate"]}}

   {:name "watch"
    :description (str "The monitoring centre: robots are sampled at random each round (about a second), "
                      "results come back `delay` rounds late, and prevalence is estimated from the last "
                      "`window` rounds. Returns the scheme, the intervention budget, per environment the "
                      "estimate and its recent history (and the truth beside it, unless fog is on), strains "
                      "seen, shut gates, lockdowns, the controller (mode, knobs, ultrastable steps) and a "
                      "log of actions.")
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}

   {:name "intervene"
    :description (str "Act on what surveillance says, paid from the budget: "
                      "{do: signature, env, strain (hex, as watch shows it), share} patches a share of a "
                      "place's robots against a strain (2 + 20 x share); {do: close-gate, from, to} shuts a "
                      "link (3) and {do: open-gate, from, to} puts it back (0); {do: throttle, from, to, "
                      "factor} cuts a link to a fraction (1); {do: lockdown, env, factor, rounds} cuts "
                      "contact in a place for a while (0.5 x rounds x (1 - factor)); {do: deep-scan, env, n} takes n "
                      "robots apart (they're lost) and reports them at once, including viruses asleep in "
                      "the firmware, which routine samples miss (1 + 0.5 x n).")
    :inputSchema {:type "object"
                  :properties {:do {:type "string" :enum ["signature" "close-gate" "open-gate" "throttle" "lockdown" "deep-scan"]}
                               :env {:type "string"} :strain {:type "string"} :share {:type "number"}
                               :from {:type "string"} :to {:type "string"} :factor {:type "number"}
                               :rounds {:type "integer"} :n {:type "integer"}}
                  :required ["do"]}}

   {:name "set_watch"
    :description (str "Change surveillance: the sampling scheme {rate (0-1 per robot per round), delay "
                      "(rounds), window (rounds), max_per_round}, fog (pages see only estimates), the "
                      "budget's income per round, and the controller: mode off, rules (runs the "
                      "controller with its knobs) or ultrastable (Ashby's homeostat: when the worst "
                      "estimate stays past limit for patience rounds, the knobs are redrawn at random), "
                      "knobs {alarm share gate_at lockdown_at}, ultrastable {limit patience}.")
    :inputSchema {:type "object"
                  :properties {:scheme {:type "object"} :fog {:type "boolean"} :income {:type "number"}
                               :patch {:type "string" :enum ["blocking" "leaky"]
                                       :description "How signature updates work: blocking (immune) or leaky (no crash, still copies)."}
                               :mode {:type "string" :enum ["off" "rules" "ultrastable"]}
                               :knobs {:type "object"} :ultrastable {:type "object"}
                               :audit {:type "object"
                                       :description (str "Random audits (Beer's System 3*): every `every` rounds, pay "
                                                         "`cost` points to count every robot in one world picked at random "
                                                         "and file the count with the samples: {on, every, cost}.")}
                               :ration {:type "object"
                                        :description (str "Dose rationer (Beer's System 3): each world's allowance fills "
                                                          "every round with its share of the income, by how infected it's "
                                                          "reported to be plus a `floor`; the controller can't spend more "
                                                          "on a world than its allowance: {on, floor}.")}
                               :coordination {:type "object"
                                              :description (str "Coordination (Beer's System 2): a gate the controller "
                                                                "changed holds for `hold` rounds before it may change it "
                                                                "again, so gates don't flap: {on, hold}.")}
                               :awareness {:type "object"
                                           :description (str "Robots keep apart by themselves as the infection they hear "
                                                             "about rises: {on, threshold (where they start to worry), k "
                                                             "(how sharply), fatigue (how fast the threshold creeps up while "
                                                             "they keep apart), source (estimate or truth)}.")}
                               :algedonic {:type "object"
                                           :description (str "The pain signal (Beer's algedonic channel): when the true "
                                                             "share infected somewhere rises by more than jump over span "
                                                             "rounds, that place is locked down at once, free, skipping "
                                                             "the samples and the controller. With escalate (off by default), a place that "
                                                             "hurts again soon after its lockdown locks every world down: "
                                                             "{on, jump, span, factor, rounds, escalate}.")}}}}

   {:name "define_controller"
    :description (str "Rewrite the controller, the namespace gensymbiosis.control: Clojure defining "
                      "(control observation knobs) -> actions, each a map like intervene takes (with "
                      ":do as a keyword). Without source, returns the current source, which documents "
                      "the observation.")
    :inputSchema {:type "object" :properties {:source {:type "string"}}}}

   {:name "show_on_canvas"
    :description (str "Point the canvas pages at an environment: from then on its census is the chart in the "
                      "corner. Home "
                      "is the default; the environments panel on the page shows the rest either way.")
    :inputSchema {:type "object" :properties {:env {:type "string"}} :required ["env"]}}

   {:name "remove_environment"
    :description "Take an environment away, with its organisms and links. Home can't be removed."
    :inputSchema {:type "object" :properties {:id {:type "string"}} :required ["id"]}
    :annotations {:destructiveHint true}}

   {:name "eval"
    :description (str "Evaluate Clojure on the server: real eval, no guard, in the gensymbiosis.playground "
                      "namespace, where (help) lists the helpers for the habitat, the genome, the canvas page's "
                      "program, pushing code to open pages, and loops. Returns the printed value of the last form "
                      "and anything printed, or the error. Gives up waiting after 5 seconds.")
    :inputSchema {:type "object"
                  :properties {:code {:type "string" :description "One or more Clojure forms."}}
                  :required ["code"]}
    :annotations {:destructiveHint true}}])

(def ^:private life-tools
  #{"census" "wait" "strains" "sample" "organism" "disassemble" "search" "sandbox" "phylogeny" "release"
    "vaccinate" "cull" "life_params" "dreams" "dream" "forecast" "sweep" "tournament"})

(def tools
  "The tools, with an optional `env` on every one that looks at or changes
  a world of hosts and viruses, the cells bench's (gensymbiosis.cells.tools) and
  Storm's (gensymbiosis.cells.storm-link)."
  (-> (mapv (fn [t]
              (if (life-tools (:name t))
                (assoc-in t [:inputSchema :properties :env]
                          {:type "string" :description "Which environment (default home); see `environments`."})
                t))
            base-tools)
      (into cells/tools)
      (into storm/tools)))

(def public-tool-names
  "What an agent may use on a public server, acting for a signed-in person:
  what that person can do in the browser. It can look at the worlds and run
  experiments on copies of them, but not change them, and nothing in it runs
  code sent from outside."
  #{"census" "wait" "strains" "sample" "organism" "phylogeny" "disassemble" "express" "search"
    "sandbox" "forecast" "sweep" "tournament" "dreams" "environments" "environment" "watch"})

(def public-max-wait-ticks
  "`wait` holds a request open while the world ticks: on a public server,
  not for long."
  40)

(def public-tools
  "The tools a public server lists: the public tools, the pilot's
  (gensymbiosis.pilot), the cells bench's (gensymbiosis.cells.tools) and
  Storm's (gensymbiosis.cells.storm-link)."
  (-> (into []
            (comp (filter (comp public-tool-names :name))
                  (map (fn [t]
                         (if (= "wait" (:name t))
                           (assoc-in t [:inputSchema :properties :ticks :maximum] public-max-wait-ticks)
                           t))))
            tools)
      (into pilot/tools)
      (into cells/tools)
      (into storm/tools)))

(def public-instructions
  (str "gensymbiosis is an artificial-life game on a shared server: worlds of robots (hosts) and computer "
       "viruses that run all the time, watched by the people signed in. You act for one of them, and can "
       "do what they can: look, experiment on copies, and drive their side's robots. Apart from driving "
       "robots, nothing you do here changes the live worlds. "
       "Every organism has a genome of bytes (sent as hex). At birth a ribosome reads it, like a CPU: start "
       "and stop opcodes mark genes, and each gene makes proteins. Enzymes are small lists like (map (+ 3)) "
       "or (tag odd? :virion) that stand for transducers, run over a batch of numbers each tick: numbers in "
       "the food band feed a host. Structural proteins are body parts (dish lasers, arm claws, panel armour, "
       "tanks, wheels), receptors, viral coats (a coat must fit a receptor to get in), antivirus signatures, "
       "fidelity and integrase. Programs like (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide)) run "
       "each tick on the robot's CPU. Hosts are S, I or R. A robot takes its parent's faction wherever it's "
       "born (the ones a world makes itself belong to that world; a child born on a rival's world sometimes "
       "joins the locals), keeps it for life, moves between worlds through links, and fights robots of "
       "other factions. "
       "`environments` lists the worlds (home first) and how they're linked; `census` and `wait` show how one "
       "is doing; `strains`, `sample`, `organism`, `phylogeny` and `search` look closely; `disassemble` and "
       "`express` read a genome; `sandbox`, `forecast` and `sweep` run experiments on copies; `dreams` shows "
       "the macros a world has learnt; `watch` shows the monitoring centre. The life tools take an optional "
       "`env` (default home). Your player's agents share " (:calls limits/public-limits) " requests a minute, "
       (:in-flight limits/public-limits) " at a time, across every tool; past that a request is turned away "
       "with HTTP 429 and you can try again a few seconds later." pilot/instructions cells/instructions storm/instructions))

(defn- tool-result
  "Wrap a tool's data in an MCP CallToolResult. `encode` turns data into a
  JSON string for the text content; `image`, a base64 PNG, comes after it."
  ([ctx data error?] (tool-result ctx data error? nil))
  ([{:keys [encode]} data error? image]
   (cond-> {:content (cond-> [{:type "text" :text (encode data)}]
                       image (conj {:type "image" :data image :mimeType "image/png"}))
            :isError (boolean error?)}
     (map? data) (assoc :structuredContent data))))

(defn- bad-name [def-name]
  (when-not (and (string? def-name) (re-matches evolve/name-pattern def-name))
    {:error (str "invalid definition name: " (pr-str def-name))}))

(defn- summarize [defs]
  (into (sorted-map)
        (map (fn [[k {:keys [active versions]}]]
               [k {:active active :versions (count versions)}]))
        defs))

(defn- habitat-data [{:keys [json-safe] :or {json-safe identity}} snapshot]
  (-> snapshot (update :world json-safe) (update :view json-safe)))

(defn- after-change
  "Run `f` (which queues something for the habitat) and return the snapshot
  once the habitat has moved past its current version, or after a second."
  [hab f]
  (let [v (:version (habitat/snapshot hab))]
    (f)
    (habitat/await-snapshot hab #(> (:version %) v) 1000)))

(defn- hexish [g] (if (dna/byte-genome? g) (dna/hex g) (pr-str g)))

(defn- proteins-in
  "The proteins `genome` makes in world state `s` (nil: the defaults), read
  as that world's ribosomes read it: with its learnt words, any macros
  `o` carries (a virus's, or one it brought), and its genetic code.
  Without them a dreamt word reads as nothing."
  ([s genome] (proteins-in s nil genome))
  ([s o genome]
   (if s
     (binding [dna/*code* (world/code s)]
       (dna/proteins (vec genome) (if o (world/organism-macros s o) (world/macros s))))
     (dna/proteins (vec genome)))))

(defn- life-data
  "An organism for an agent to read: bytes as hex and proteins as EDN
  text, since JSON has no lists or symbols. Give the world state `s` so
  the proteins are read with the world's words and code."
  ([o] (life-data nil o))
  ([s o]
   (cond-> o
     (:genome o)    (-> (update :genome hexish)
                        (assoc :proteins (pr-str (proteins-in s o (:genome o)))))
     (:memory o)    (update :memory #(mapv hexish %))
     (:infection o) (update-in [:infection :genes] hexish)
     (:provirus o)  (update-in [:provirus :genes] hexish)
     (:macros o)    (update :macros (fn [ms] (into {} (map (fn [[k m]] [(+ dna/macro-base k) (str (:name m))])) ms)))
     (:kind o)      (update :kind name)
     (:state o)     (update :state name))))

(def ^:private census-columns ["tick" "hosts" "S" "I" "R" "viruses" "genes" "bytes" "energy" "latent"])
(def ^:private census-row (juxt :tick :hosts :S :I :R :viruses :genes :bytes :energy #(:latent % 0)))

(defn- read-genome
  "-> {:genome bytes} or {:error ...}"
  ([text] (read-genome text dna/default-macros))
  ([text macros]
   (if-not (string? text)
     {:error "genome must be text: hex bytes, or EDN assembly such as \"[(gene (map inc) (tag odd? :divide))]\""}
     (let [g (dna/as-bytes text macros)]
       (cond
         (map? g) g
         (> (count g) dna/max-bytes) {:error (str "a genome is at most " dna/max-bytes " bytes")}
         :else {:genome g})))))

(defn genome-report
  "What an agent wants to see of a genome: the bytes, the listing, the
  genes, the proteins and editable assembly."
  [g macros]
  (let [{:keys [proteins steps spent?]} (dna/translate g {:macros macros})]
    {:bytes    (dna/hex g)
     :length   (count g)
     :listing  (dna/listing g macros)
     :genes    (mapv (fn [{:keys [from to function macro]}]
                       (cond-> {:from from :to to :function function} macro (assoc :macro (str macro))))
                     (lab/annotate g macros))
     :proteins (mapv pr-str proteins)
     :translation {:steps steps :spent spent?}
     :assembly (pr-str (dna/disassemble-asm g macros))}))

(declare call-tool*)

(defn call-tool
  "Run one tool. Returns {:data x :error? bool}, or ::unknown. A life tool
  with `env` acts on that environment's world. With :public? in `ctx`, only
  the public tools exist, and `wait` is kept short."
  [ctx tool-name args]
  (let [env  (:env args)
        args (cond-> args
               (and (:public? ctx) (= "wait" tool-name))
               (update :ticks #(min public-max-wait-ticks (if (integer? %) % 20))))]
    (cond
      (cells/tool-names tool-name) (cells/call ctx tool-name args)
      (storm/tool-names tool-name) (storm/call ctx tool-name args)
      (and (:public? ctx) (pilot/tool-names tool-name)) (pilot/call ctx tool-name args)
      (and (:public? ctx) (not (public-tool-names tool-name))) ::unknown
      (not (and (life-tools tool-name) (some? env))) (call-tool* ctx tool-name args)
      (nil? (:environments ctx)) {:data {:error "no environments here"} :error? true}
      :else
      (if-let [w (environments/world-of (:environments ctx) (str env))]
        (call-tool* (assoc ctx :world w) tool-name args)
        {:data {:error (str "no environment " (pr-str env) "; there are "
                            (pr-str (sort (environments/ids (:environments ctx)))))}
         :error? true}))))

(defn- call-tool*
  [{:keys [genome store equiv] hab :habitat :as ctx} tool-name {def-name :name :as args}]
  (let [genome-call
        (fn [f]
          (if-let [e (bad-name def-name)]
            {:data e :error? true}
            (let [r (f)]
              {:data r :error? (contains? r :error)})))]
    (case tool-name
      "list_definitions"
      {:data {:definitions (summarize (evolve/describe genome))}}

      "get_definition"
      (genome-call #(or (some-> (get (evolve/describe genome) def-name) (assoc :name def-name))
                        {:error "no such definition"}))

      "define"
      (genome-call #(cond
                      (not (string? (:source args)))
                      {:error "source must be a string"}

                      (and (some? (:examples args))
                           (not (and (sequential? (:examples args))
                                     (<= (count (:examples args)) evolve/max-examples)
                                     (every? (fn [e] (and (map? e) (contains? e :output))) (:examples args)))))
                      {:error (str "examples must be a list of at most " evolve/max-examples
                                   " objects, each with an output")}

                      :else
                      (evolve/define! genome def-name (:source args)
                                      {:author "mcp"
                                       :examples (vec (:examples args))
                                       :equiv (or equiv =)})))

      "call"
      (genome-call #(let [r (evolve/invoke genome def-name
                                           {:query-params (update-keys (or (:query_params args) {}) keyword)
                                            :body (:body args)
                                            :state (store/value store)})]
                      (if-let [e (:error r)]
                        {:error (case e
                                  :not-found "no such definition"
                                  :timeout "evolved function timed out"
                                  (str "exception: " (:message r)))}
                        r)))

      "rollback"
      (genome-call #(evolve/rollback! genome def-name {:author "mcp"}))

      "log"
      {:data {:events (evolve/event-log genome)}}

      "list_starters"
      {:data {:starters (starters/catalog)}}

      "load_starter"
      (let [r (if (string? def-name)
                (starters/load! genome hab def-name {:equiv (or equiv =) :author "mcp (starter)"})
                {:error "name must be a string"})]
        {:data r :error? (contains? r :error)})

      "habitat"
      {:data (habitat-data ctx (habitat/snapshot hab))}

      "habitat_event"
      (if (contains? args :event)
        {:data (habitat-data ctx (after-change hab #(habitat/send! hab (:event args))))}
        {:data {:error "event is required"} :error? true})

      "set_world"
      (if (contains? args :world)
        {:data (habitat-data ctx (after-change hab #(habitat/set-world! hab (:world args))))}
        {:data {:error "world is required"} :error? true})

      "census"
      (if-let [w (:world ctx)]
        (let [n (or (:ticks args) 40)
              s (world/state w)]
          ;; History as rows, not maps: an agent reads every token.
          {:data {:census  (world/census-of s)
                  :history {:columns census-columns
                            :rows    (mapv census-row (take-last (max 0 (min 240 n)) (:history s)))}}})
        {:data {:error "no world"} :error? true})

      "wait"
      (if-let [w (:world ctx)]
        (let [{:keys [from to history]} (world/wait-ticks! w (or (:ticks args) 20))]
          {:data {:from from :to to
                  :history {:columns census-columns
                            :rows (mapv census-row history)}}})
        {:data {:error "no world"} :error? true})

      "strains"
      (if-let [w (:world ctx)]
        (let [s (world/state w)]
          {:data (update (world/strains s (max 1 (min 100 (or (:n args) 10))))
                         :strains (fn [rows] (mapv #(-> %
                                                        (update :genome dna/hex)
                                                        (assoc :proteins (pr-str (proteins-in s (:genome %)))))
                                                   rows)))})
        {:data {:error "no world"} :error? true})

      "sample"
      (if-let [w (:world ctx)]
        {:data {:organisms (mapv (partial life-data (world/state w)) (world/organisms w
                                                            :kind (some-> (:kind args) keyword)
                                                            :state (some-> (:state args) keyword)
                                                            :n (max 1 (min 100 (or (:n args) 10)))))}}
        {:data {:error "no world"} :error? true})

      "organism"
      (if-let [o (some-> (:world ctx) (world/organism (str (:id args))))]
        {:data (-> (life-data (world/state (:world ctx)) o)
                   (cond-> (dna/byte-genome? (:genome o))
                     (assoc :listing (dna/listing (:genome o) (world/macros (world/state (:world ctx))))))
                   (update :ancestors (fn [as] (mapv #(cond-> % (:kind %) (update :kind name)) as))))}
        {:data {:error (str "no organism " (pr-str (:id args)) " (not alive, and not among the recently dead)")} :error? true})

      "tournament"
      (if-let [w (:world ctx)]
        (let [s (world/state w)
              {:keys [entrants error]} (world/tournament-entrants s (:entrants args) (:classics args))]
          (if error
            {:data {:error error} :error? true}
            (let [r (world/tournament s entrants :runs (min 2 (or (:runs args) 2)) :ticks (min 300 (or (:ticks args) 200)))]
              {:data (assoc r
                            :standings (world/standings r)
                            :entrants (into {} (for [[k g] entrants
                                                     :let [ps (:proteins (world/read-organism s {:genome g}))
                                                           coat? (some #(and (seq? %) (= 'coat (first %))) ps)]]
                                                 [k (cond-> {:hex (dna/hex g) :proteins (mapv pr-str ps)}
                                                      (not coat?)
                                                      (assoc :warning (str "it makes no coat, so it can't get into any robot. "
                                                                           "Proteins are only made inside genes: put (coat n) "
                                                                           "in a (gene ...)."))
                                                      (and coat? (not (lab/replicator? ps)))
                                                      (assoc :warning "it can't make virions with its own genes, so it can only spread by riding along (integrase) or not at all."))])))})))
        {:data {:error "no world"} :error? true})

      "sweep"
      (if-let [w (:world ctx)]
        (let [r (world/sweep (world/state w) (:param args) :values (:values args)
                             :runs (:runs args) :ticks (:ticks args))]
          {:data r :error? (boolean (:error r))})
        {:data {:error "no world"} :error? true})

      "forecast"
      (if-let [w (:world ctx)]
        {:data (world/forecast (world/state w) :runs (:runs args) :ticks (:ticks args))}
        {:data {:error "no world"} :error? true})

      "express"
      (let [macros (or (some-> (:world ctx) world/state world/macros) dna/default-macros)
            {:keys [genome error]} (read-genome (:genome args) macros)
            inputs (or (:inputs args) (vec (repeatedly 8 #(rand-int 20))))]
        (cond
          error {:data {:error error} :error? true}
          (not (and (sequential? inputs) (every? int? inputs) (<= (count inputs) 64)))
          {:data {:error "inputs must be at most 64 whole numbers"} :error? true}
          :else
          (let [ps  (dna/proteins genome macros)
                t   (dna/traits ps)
                r   (genes/express (:enzymes t) inputs)
                cpu (when (seq (:programs t))
                      (let [{:keys [mem steps]} (cpu/run (:programs t)
                                                         (merge (zipmap cpu/sensors (repeat 0))
                                                                '{energy 20 food 4 eat 8}
                                                                (zipmap '[move divide shed rest] (repeat 0))))]
                        {:motors (into {} (map (fn [k] [k (get mem k 0)])) cpu/motors) :steps steps}))]
            {:data (cond-> {:bytes    (dna/hex genome)
                            :proteins (mapv pr-str ps)
                            :inputs   inputs
                            :out      (mapv #(if (keyword? %) (str %) %) (:out r))
                            :steps    (:steps r)
                            :spent    (:spent? r)
                            :receptors (vec (sort (:receptors t)))
                            :coats    (vec (sort (:coats t)))}
                     cpu (assoc :cpu (update cpu :motors update-keys str)))})))

      "disassemble"
      (binding [dna/*code* (some-> (:world ctx) world/state world/code)]
      (let [w      (:world ctx)
            macros (or (some-> w world/state world/macros) dna/default-macros)
            from-id (when-let [id (:id args)]
                      (some-> w (world/organism (str id)) :genome vec))
            {:keys [genome error]} (cond
                                     from-id {:genome from-id}
                                     (:id args) {:error (str "no organism " (pr-str (:id args)))}
                                     (:genome args) (read-genome (:genome args) macros)
                                     :else {:error "give an organism's id or a genome"})]
        (if error
          {:data {:error error} :error? true}
          {:data (assoc (genome-report genome macros)
                        :macros (mapv (fn [[id {:keys [name doc] :as m}]]
                                        {:byte (+ dna/macro-base id) :name (str name) :doc doc
                                         :holes (count (filter #{:_} (:bytes m)))})
                                      (sort-by key macros)))})))

      ("search" "sandbox")
      (if-let [w (:world ctx)]
        (let [s       (world/state w)
              macros  (world/macros s)
              from-id (when-let [id (:id args)] (some-> (world/organism w (str id)) :genome vec))
              {:keys [genome error]} (cond
                                       from-id {:genome from-id}
                                       (:id args) {:error (str "no organism " (pr-str (:id args)))}
                                       (:genome args) (read-genome (:genome args) macros)
                                       :else {:error "give an organism's id or a genome"})
              kind    (case (:kind args) "host" :host "virus" :virus nil)]
          (cond
            error {:data {:error error} :error? true}

            (= "search" tool-name)
            (let [db   (world/organisms w :kind kind :n (max 1 (min 400 (or (:n args) 200))))
                  qs   (lab/sketch genome)
                  hits (lab/search genome (remove #(= (str (:id args)) (:id %)) db)
                                   {:n (max 1 (min 20 (or (:hits args) 5)))})
                  by-id (into {} (map (juxt :id identity)) db)]
              {:data {:query {:length (count genome) :genes (count (dna/orfs genome macros))}
                      :sampled (count db)
                      :hits (mapv (fn [{:keys [id] :as h}]
                                    (-> h
                                        (update :kind #(some-> % name))
                                        (update :state #(some-> % name))
                                        (dissoc :hue)
                                        (assoc :distance (lab/distance qs (lab/sketch (:genome (by-id id)))))))
                                  hits)}})

            (nil? kind) {:data {:error "kind is host or virus"} :error? true}

            :else
            (let [r     (world/sandbox s kind genome (:ticks args))
                  every (max 1 (or (:every args) 20))
                  rows  (:rows r)]
              (if (:error r)
                {:data r :error? true}
                {:data (assoc r :kind (name kind)
                              :rows (cond-> (vec (keep-indexed (fn [i r] (when (zero? (mod (inc i) every)) r)) rows))
                                      (pos? (mod (count rows) every)) (conj (peek rows)))
                              :proteins (mapv pr-str (:proteins r)))}))))
        {:data {:error "no world"} :error? true})

      "phylogeny"
      (if-let [w (:world ctx)]
        (let [kind (if (= "host" (:kind args)) :host :virus)
              n    (max 2 (min 100 (or (:n args) 20)))]
          {:data {:kind (name kind) :newick (world/phylogeny (world/state w) kind n)}})
        {:data {:error "no world"} :error? true})

      "release"
      (let [{:keys [genome error]} (read-genome (:genome args)
                                                (or (some-> (:world ctx) world/state world/macros) dna/default-macros))
            r (cond
                error error
                (nil? (:world ctx)) "no world"
                :else (world/release! (:world ctx) (keyword (:kind args)) genome))]
        (if (map? r)
          {:data (if (:error r) r (life-data (world/state (:world ctx)) r)) :error? (contains? r :error)}
          {:data {:error r} :error? true}))

      "vaccinate"
      (let [r (some-> (:world ctx) (world/vaccinate! (str (:virus args)) (double (or (:share args) 0))
                                                     :leaky? (true? (:leaky args))))]
        (if (number? r)
          {:data {:vaccinated r}}
          {:data (or r {:error "no world"}) :error? true}))

      "dreams"
      (if-let [w (:world ctx)]
        {:data (world/dreams (world/state w))}
        {:data {:error "no world"} :error? true})

      "dream"
      (if-let [w (:world ctx)]
        {:data (let [d (world/dream! w)] (cond-> d (:learnt d) (update :learnt str) (:forgot d) (update :forgot str)))}
        {:data {:error "no world"} :error? true})

      "cull"
      {:data {:culled (boolean (some-> (:world ctx) (world/cull! (str (:id args)))))}}

      "life_params"
      (if-let [w (:world ctx)]
        (let [changes (update-keys (or (:changes args) {}) keyword)
              r (if (seq changes) (world/set-params! w changes) (world/params w))]
          {:data (if (:error r) r {:params r}) :error? (contains? r :error)})
        {:data {:error "no world"} :error? true})

      "environments"
      (if-let [es (:environments ctx)]
        {:data {:environments (environments/describe es) :canvas (environments/canvas es)}}
        {:data {:error "no environments here"} :error? true})

      "environment"
      (if-let [d (some-> (:environments ctx) (environments/describe-one (str (:id args))))]
        {:data d}
        {:data {:error (str "no environment " (pr-str (:id args)))} :error? true})

      "define_environment"
      (if-let [es (:environments ctx)]
        (let [r (environments/define! es (:id args) (:source args))]
          {:data r :error? (contains? r :error)})
        {:data {:error "no environments here"} :error? true})

      "link_environments"
      (if-let [es (:environments ctx)]
        (let [r (environments/link! es (str (:from args)) (str (:to args)) (:rate args))]
          (if (:error r)
            {:data r :error? true}
            {:data {:links (environments/links es)}}))
        {:data {:error "no environments here"} :error? true})

      ("watch" "intervene" "set_watch" "define_controller")
      (if-let [es (:environments ctx)]
        (let [snake->kebab (fn [m] (into {} (for [[k v] m] [(keyword (clojure.string/replace (name k) "_" "-")) v])))
              r (case tool-name
                  "watch" (surveillance/report es)
                  "intervene" (surveillance/intervene! es (-> args snake->kebab (update :do keyword)) :agent)
                  "set_watch"
                  (or (when-let [sc (:scheme args)]
                        (let [r (surveillance/set-scheme! es (snake->kebab sc))] (when (:error r) r)))
                      (when (some args [:mode :knobs :ultrastable])
                        (let [r (surveillance/set-controller! es {:mode (:mode args)
                                                                  :knobs (some-> (:knobs args) snake->kebab)
                                                                  :ultrastable (:ultrastable args)})]
                          (when (:error r) r)))
                      (do (when (some? (:fog args)) (surveillance/set-fog! es (:fog args)))
                          (when (#{"blocking" "leaky"} (:patch args)) (surveillance/set-patch! es (:patch args)))
                          (when (number? (:income args)) (surveillance/set-budget! es {:income (:income args)}))
                          (when (map? (:audit args)) (surveillance/set-audit! es (:audit args)))
                          (when (map? (:coordination args)) (surveillance/set-coordination! es (:coordination args)))
                          (when (map? (:ration args)) (surveillance/set-ration! es (:ration args)))
                          (when (map? (:awareness args)) (surveillance/set-awareness! es (:awareness args)))
                          (when (map? (:algedonic args)) (surveillance/set-algedonic! es (:algedonic args)))
                          (dissoc (surveillance/report es) :envs :log)))
                  "define_controller"
                  (if (contains? args :source)
                    (surveillance/define-controller! es (:source args))
                    {:source (surveillance/controller-source es)}))]
          {:data r :error? (boolean (and (map? r) (:error r)))})
        {:data {:error "no environments here"} :error? true})

      "show_on_canvas"
      (if-let [es (:environments ctx)]
        (let [r (environments/set-canvas! es (str (:env args)))]
          {:data r :error? (contains? r :error)})
        {:data {:error "no environments here"} :error? true})

      "remove_environment"
      (if-let [es (:environments ctx)]
        (let [r (environments/remove! es (str (:id args)))]
          (if (map? r)
            {:data r :error? true}
            {:data {:removed r}}))
        {:data {:error "no environments here"} :error? true})

      "eval"
      (if (string? (:code args))
        (let [r (playground/eval-string (:code args))]
          {:data r :error? (contains? r :error)})
        {:data {:error "code must be a string"} :error? true})

      ::unknown)))

;; ---------------------------------------------------------------------------
;; JSON-RPC

(defn- response [id result] {:jsonrpc "2.0" :id id :result result})

(defn- error-response [id code message]
  {:jsonrpc "2.0" :id id :error {:code code :message message}})

(defn- negotiate-version [requested]
  (if (some #{requested} supported-protocol-versions)
    requested
    (first supported-protocol-versions)))

(defn handle
  "Handle one decoded JSON-RPC message. Returns a response map, or nil for
  notifications (messages without an id). `ctx` holds :genome, :store,
  :equiv (how define compares example outputs) and :encode (data -> JSON
  string, for tool results)."
  [ctx msg]
  (let [{:keys [id method params]} (when (map? msg) msg)]
    (cond
      (not (map? msg))
      (error-response nil -32600 "invalid request")

      ;; Notifications (initialized, cancelled, ...) need no answer.
      (not (contains? msg :id)) nil

      (not (and (= "2.0" (:jsonrpc msg)) (string? method)))
      (error-response id -32600 "invalid request")

      :else
      (case method
        "initialize"
        (response id {:protocolVersion (negotiate-version (:protocolVersion params))
                      :capabilities {:tools {:listChanged false}}
                      :serverInfo server-info
                      :instructions (if (:public? ctx) public-instructions instructions)})

        "ping"
        (response id {})

        "tools/list"
        (response id {:tools (if (:public? ctx) public-tools tools)})

        "tools/call"
        (let [tool-name (:name params)
              {:keys [data error? image] :as r} (call-tool ctx tool-name (or (:arguments params) {}))]
          (if (#{::unknown ::cells/unknown} r)
            (error-response id -32602 (str "unknown tool: " tool-name))
            (response id (tool-result ctx data error? image))))

        (error-response id -32601 (str "method not found: " method))))))

(defn handle-payload
  "Handle a single message or a batch (vector). Returns what to send back,
  or nil when there is nothing to send."
  [ctx payload]
  (if (sequential? payload)
    (not-empty (into [] (keep #(handle ctx %)) payload))
    (handle ctx payload)))

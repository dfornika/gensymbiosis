(ns gensymbiosis.mcp
  "A Model Context Protocol server over the genome, so an agent such as
  Claude can read, change and call definitions as tools.

  This namespace is transport-free: `handle` takes one decoded JSON-RPC
  message (keyword keys) and returns the response map, or nil for a
  notification. gensymbiosis.http.mcp-api puts it on POST /mcp
  (MCP's Streamable HTTP transport, plain JSON responses only)."
  (:require [gensymbiosis.environments :as environments]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.playground :as playground]
            [gensymbiosis.starters :as starters]
            [gensymbiosis.store :as store]
            [gensymbiosis.world :as world]))

(def supported-protocol-versions
  "Newest first. We answer with the client's version when we know it."
  ["2025-11-25" "2025-06-18" "2025-03-26"])

(def server-info {:name "gensymbiosis" :version "0.8.0"})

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
       "The canvas has portals: motes that fall into one travel here as data, go through its guarded "
       "function, and come back out changed; (portal-list), (add-portal! kind), (connect! from to) and "
       "(throw! id motes) play with them. "
       "Last, and liveliest: a world of hosts and (computer) viruses runs on the server all the time, "
       "a software artificial-life simulation. Every organism has a genome, a vector of genes; each gene "
       "is a small list like (map (+ 3)) or (tag odd? :virion) that stands for a transducer, and the genome "
       "is expressed by composing them in order over a batch of numbers. Numbers in the food band feed a "
       "host, :divide makes it reproduce with mutation, and viral genes spliced into a host make :virion, "
       "new viruses. Hosts are S, I or R. Genomes travel as EDN text. `census` shows how it's going, "
       "`wait` lets some ticks pass and shows what changed (use it after an intervention), `strains` "
       "lists the viral genomes going round, "
       "`sample` and `organism` let you look closely (with ancestry; the recently dead too), `phylogeny` draws the family "
       "tree in Newick, `express` tries a genome on numbers "
       "without touching the world, and `release`, `vaccinate`, `cull` and `life_params` change it. "
       "Organisms also leave through portals onto open pages and come back. "
       "There are several environments, each its own world with its own numbers and food, defined by a "
       "small Clojure namespace you can rewrite (`environments`, `environment`, `define_environment`), "
       "joined by links that carry organisms between them (`link_environments`). The life tools take an "
       "optional `env` (default home, the world the pages see)."))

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
                      "I infected, R recovered and immune), free viruses, mean genes and energy per host, "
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
    :description (str "Organisms picked at random, as data: id, kind, state, genome (EDN text), energy, "
                      "parent, and for an infected host the viral genes in it. Like taking swabs.")
    :inputSchema {:type "object"
                  :properties {:kind {:type "string" :enum ["host" "virus"]}
                               :state {:type "string" :enum ["S" "I" "R"]}
                               :n {:type "integer" :minimum 1 :maximum 100 :description "Default 10."}}}
    :annotations {:readOnlyHint true}}

   {:name "organism"
    :description (str "One organism by id (like h12 or v40), with its line of ancestors back as far as the world "
                      "remembers. Recently dead or departed organisms are kept too, with alive false, the tick they "
                      "died and why (starved, old age, infected a host, expired, culled, left through a portal...).")
    :inputSchema {:type "object" :properties {:id {:type "string"}} :required ["id"]}
    :annotations {:readOnlyHint true}}

   {:name "express"
    :description (str "Run numbers through a genome, as a host would each tick, and see what comes out "
                      "(and how many steps it took). A lab bench: the world doesn't change. Numbers from "
                      genes/limit " down are kept; tokens are :divide and :virion.")
    :inputSchema {:type "object"
                  :properties {:genome {:type "string"
                                        :description "EDN text of a vector of genes, e.g. \"[(map (+ 5)) (tag (> 12) :divide)]\"."}
                               :inputs {:type "array" :items {:type "integer"} :maxItems 64
                                        :description "Default: 8 random numbers from 0 to 19, as the world gives."}}
                  :required ["genome"]}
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
    :description "Put a new host or virus with the given genome into the world. Returns it."
    :inputSchema {:type "object"
                  :properties {:kind {:type "string" :enum ["host" "virus"]}
                               :genome {:type "string" :description "EDN text of a vector of genes."}}
                  :required ["kind" "genome"]}}

   {:name "vaccinate"
    :description (str "Give a share of the hosts an immune memory of a virus, as if they'd had it. Hosts "
                      "stay immune to viruses with enough genes in common. Returns how many hosts.")
    :inputSchema {:type "object"
                  :properties {:virus {:type "string" :description "A virus's id, or EDN text of a genome."}
                               :share {:type "number" :minimum 0 :maximum 1}}
                  :required ["virus" "share"]}}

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

   {:name "show_on_canvas"
    :description (str "Point the canvas pages at an environment: from then on its census is the chart in the "
                      "corner, and its organisms are the ones that come and go through the portals. Home "
                      "is the default; the environments panel on the page shows the rest either way.")
    :inputSchema {:type "object" :properties {:env {:type "string"}} :required ["env"]}}

   {:name "remove_environment"
    :description "Take an environment away, with its organisms and links. Home can't be removed."
    :inputSchema {:type "object" :properties {:id {:type "string"}} :required ["id"]}
    :annotations {:destructiveHint true}}

   {:name "eval"
    :description (str "Evaluate Clojure on the server: real eval, no guard, in the gensymbiosis.playground "
                      "namespace, where (help) lists the helpers for the habitat, the genome, the canvas page's "
                      "program, pushing code to open pages, portals, and loops. Returns the printed value of the last form "
                      "and anything printed, or the error. Gives up waiting after 5 seconds.")
    :inputSchema {:type "object"
                  :properties {:code {:type "string" :description "One or more Clojure forms."}}
                  :required ["code"]}
    :annotations {:destructiveHint true}}])

(def ^:private life-tools
  #{"census" "wait" "strains" "sample" "organism" "phylogeny" "release" "vaccinate" "cull" "life_params"})

(def tools
  "The tools, with an optional `env` on every one that looks at or changes
  a world of hosts and viruses."
  (mapv (fn [t]
          (if (life-tools (:name t))
            (assoc-in t [:inputSchema :properties :env]
                      {:type "string" :description "Which environment (default home); see `environments`."})
            t))
        base-tools))

(defn- tool-result
  "Wrap a tool's data in an MCP CallToolResult. `encode` turns data into a
  JSON string for the text content."
  [{:keys [encode]} data error?]
  (cond-> {:content [{:type "text" :text (encode data)}]
           :isError (boolean error?)}
    (map? data) (assoc :structuredContent data)))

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

(defn- life-data
  "An organism for an agent to read: genes as EDN text, since JSON has no
  lists or symbols."
  [o]
  (cond-> o
    (:genome o)    (update :genome pr-str)
    (:memory o)    (update :memory #(mapv pr-str %))
    (:infection o) (update-in [:infection :genes] pr-str)
    (:kind o)      (update :kind name)
    (:state o)     (update :state name)))

(def ^:private census-columns ["tick" "hosts" "S" "I" "R" "viruses" "genes" "energy"])
(def ^:private census-row (juxt :tick :hosts :S :I :R :viruses :genes :energy))

(defn- read-genome [text]
  (if-not (string? text)
    {:error "genome must be EDN text, like \"[(map inc) (tag odd? :divide)]\""}
    (try (let [g (binding [*read-eval* false] (read-string text))]
           (if (sequential? g) {:genome (vec g)} {:error "a genome is a vector of genes"}))
         (catch Exception e {:error (str "not EDN: " (ex-message e))}))))

(declare call-tool*)

(defn call-tool
  "Run one tool. Returns {:data x :error? bool}. A life tool with `env`
  acts on that environment's world."
  [ctx tool-name args]
  (let [env (:env args)]
    (cond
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
        {:data (update (world/strains (world/state w) (max 1 (min 100 (or (:n args) 10))))
                       :strains (fn [rows] (mapv #(update % :genome pr-str) rows)))}
        {:data {:error "no world"} :error? true})

      "sample"
      (if-let [w (:world ctx)]
        {:data {:organisms (mapv life-data (world/organisms w
                                                            :kind (some-> (:kind args) keyword)
                                                            :state (some-> (:state args) keyword)
                                                            :n (max 1 (min 100 (or (:n args) 10)))))}}
        {:data {:error "no world"} :error? true})

      "organism"
      (if-let [o (some-> (:world ctx) (world/organism (str (:id args))))]
        {:data (-> (life-data o)
                   (update :ancestors (fn [as] (mapv #(cond-> % (:kind %) (update :kind name)) as))))}
        {:data {:error (str "no organism " (pr-str (:id args)) " (not alive, and not among the recently dead)")} :error? true})

      "express"
      (let [{:keys [genome error]} (read-genome (:genome args))
            inputs (or (:inputs args) (vec (repeatedly 8 #(rand-int 20))))]
        (cond
          error {:data {:error error} :error? true}
          (not (and (sequential? inputs) (every? int? inputs) (<= (count inputs) 64)))
          {:data {:error "inputs must be at most 64 whole numbers"} :error? true}
          :else
          (let [r (genes/express genome inputs)]
            {:data {:inputs inputs
                    :out    (mapv #(if (keyword? %) (str %) %) (:out r))
                    :steps  (:steps r)
                    :spent  (:spent? r)
                    :duds   (mapv pr-str (filter genes/dud? genome))}})))

      "phylogeny"
      (if-let [w (:world ctx)]
        (let [kind (if (= "host" (:kind args)) :host :virus)
              n    (max 2 (min 100 (or (:n args) 20)))]
          {:data {:kind (name kind) :newick (world/phylogeny (world/state w) kind n)}})
        {:data {:error "no world"} :error? true})

      "release"
      (let [{:keys [genome error]} (read-genome (:genome args))
            r (cond
                error error
                (nil? (:world ctx)) "no world"
                :else (world/release! (:world ctx) (keyword (:kind args)) genome))]
        (if (map? r)
          {:data (if (:error r) r (life-data r)) :error? (contains? r :error)}
          {:data {:error r} :error? true}))

      "vaccinate"
      (let [r (some-> (:world ctx) (world/vaccinate! (str (:virus args)) (double (or (:share args) 0))))]
        (if (number? r)
          {:data {:vaccinated r}}
          {:data (or r {:error "no world"}) :error? true}))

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
                      :instructions instructions})

        "ping"
        (response id {})

        "tools/list"
        (response id {:tools tools})

        "tools/call"
        (let [tool-name (:name params)
              {:keys [data error?] :as r} (call-tool ctx tool-name (or (:arguments params) {}))]
          (if (= ::unknown r)
            (error-response id -32602 (str "unknown tool: " tool-name))
            (response id (tool-result ctx data error?))))

        (error-response id -32601 (str "method not found: " method))))))

(defn handle-payload
  "Handle a single message or a batch (vector). Returns what to send back,
  or nil when there is nothing to send."
  [ctx payload]
  (if (sequential? payload)
    (not-empty (into [] (keep #(handle ctx %)) payload))
    (handle ctx payload)))

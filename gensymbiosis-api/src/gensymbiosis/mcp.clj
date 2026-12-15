(ns gensymbiosis.mcp
  "A Model Context Protocol server over the genome, so an agent such as
  Claude can read, change and call definitions as tools.

  This namespace is transport-free: `handle` takes one decoded JSON-RPC
  message (keyword keys) and returns the response map, or nil for a
  notification. gensymbiosis.http.mcp-api puts it on POST /mcp
  (MCP's Streamable HTTP transport, plain JSON responses only)."
  (:require [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.playground :as playground]
            [gensymbiosis.starters :as starters]
            [gensymbiosis.store :as store]))

(def supported-protocol-versions
  "Newest first. We answer with the client's version when we know it."
  ["2025-11-25" "2025-06-18" "2025-03-26"])

(def server-info {:name "gensymbiosis" :version "0.4.0"})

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
       "(throw! id motes) play with them."))

;; ---------------------------------------------------------------------------
;; Tools

(def ^:private name-schema
  {:type "string" :pattern (str evolve/name-pattern)
   :description "Definition name: lower-case letters, digits and dashes, starting with a letter."})

(def tools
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

   {:name "eval"
    :description (str "Evaluate Clojure on the server: real eval, no guard, in the gensymbiosis.playground "
                      "namespace, where (help) lists the helpers for the habitat, the genome, the canvas page's "
                      "program, pushing code to open pages, portals, and loops. Returns the printed value of the last form "
                      "and anything printed, or the error. Gives up waiting after 5 seconds.")
    :inputSchema {:type "object"
                  :properties {:code {:type "string" :description "One or more Clojure forms."}}
                  :required ["code"]}
    :annotations {:destructiveHint true}}])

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

(defn call-tool
  "Run one tool. Returns {:data x :error? bool}."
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

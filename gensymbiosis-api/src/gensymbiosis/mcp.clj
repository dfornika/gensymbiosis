(ns gensymbiosis.mcp
  "A Model Context Protocol server over the genome, so an agent such as
  Claude can read, change and call definitions as tools.

  This namespace is transport-free: `handle` takes one decoded JSON-RPC
  message (keyword keys) and returns the response map, or nil for a
  notification. gensymbiosis.http.mcp-api puts it on POST /mcp
  (MCP's Streamable HTTP transport, plain JSON responses only)."
  (:require [gensymbiosis.evolve :as evolve]
            [gensymbiosis.store :as store]))

(def supported-protocol-versions
  "Newest first. We answer with the client's version when we know it."
  ["2025-11-25" "2025-06-18" "2025-03-26"])

(def server-info {:name "gensymbiosis" :version "0.3.0"})

(def instructions
  (str "gensymbiosis is a running Clojure service whose behaviour lives in named definitions. "
       "Each definition is one Clojure form that evaluates to a function of one argument, "
       "called with {:query-params {...} :body <json> :state <app state>} (keyword keys) and returning data. "
       "Source is checked against an allowlist of pure clojure.core, clojure.string (alias str) and "
       "clojure.set (alias set) functions: no Java interop, eval, I/O or def. "
       "Give `define` examples so a broken version never goes live; use `rollback` to undo."))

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
    :annotations {:readOnlyHint true}}])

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

(defn call-tool
  "Run one tool. Returns {:data x :error? bool}."
  [{:keys [genome store equiv]} tool-name {def-name :name :as args}]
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

(ns gensymbiosis.evolve
  "The self-modification mechanism.

  The running app keeps a 'genome': named definitions whose source is plain
  data (a string of Clojure). Each definition has a full version history, and
  every change is appended to an event log. Definitions are compiled into
  functions of one argument, data in and data out, and the HTTP layer exposes
  them at /x/{name}.

  Everything here except the compiled functions is plain EDN, so the genome
  can be inspected, diffed, persisted or replayed."
  (:require [gensymbiosis.evolve.guard :as guard]
            [clojure.string]
            [clojure.set])
  (:import [java.time Instant]
           [java.util.concurrent TimeoutException TimeUnit]))

(def sandbox-ns-name 'gensymbiosis.evolve.sandbox)

(defn sandbox-ns
  "The namespace evolved code is read and compiled in. It refers clojure.core
  and has `str` and `set` aliases for clojure.string and clojure.set."
  []
  (or (find-ns sandbox-ns-name)
      (let [ns (create-ns sandbox-ns-name)]
        (binding [*ns* ns]
          (refer 'clojure.core)
          (alias 'str 'clojure.string)
          (alias 'set 'clojure.set))
        ns)))

(defn create
  "Create an empty genome. Options:
   :guard?      check source against the allowlist before compiling (default true)
   :timeout-ms  how long an evolved function may run per call (default 2000)"
  [{:keys [guard? timeout-ms] :or {guard? true timeout-ms 2000}}]
  {:opts  {:guard? guard? :timeout-ms timeout-ms}
   :lock  (Object.)
   :state (atom {:defs {} :log [] :compiled {}})})

(defn- now [] (str (Instant/now)))

(defn compile-source
  "Read, check and compile `source`. Returns {:fn f :form form} or
  {:error msg :problems [...]}. Has no effect on any genome."
  [source {:keys [guard?] :or {guard? true}}]
  (let [ns (sandbox-ns)
        {:keys [form error]} (guard/read-one ns source)]
    (if error
      {:error error}
      (let [problems (when guard? (guard/check ns form))]
        (if (seq problems)
          {:error "source failed the guard check" :problems problems}
          (try
            (let [f (binding [*ns* ns *read-eval* false] (eval form))]
              (if (fn? f)
                {:fn f :form form}
                {:error "source must evaluate to a function of one argument"}))
            (catch Throwable t
              {:error (str "compile error: " (ex-message (or (ex-cause t) t)))})))))))

(defn define!
  "Compile `source` and, if it compiles, make it the new active version of
  `def-name`. Returns {:name :version} or {:error ...}."
  [{:keys [opts lock state]} def-name source {:keys [author]}]
  (let [{f :fn :as result} (compile-source source opts)]
    (if-not f
      (dissoc result :form)
      (locking lock
        (let [version (inc (count (get-in @state [:defs def-name :versions])))
              entry   {:version version :source source :author author :at (now)}]
          (swap! state
                 (fn [s]
                   (-> s
                       (update-in [:defs def-name :versions] (fnil conj []) entry)
                       (assoc-in [:defs def-name :active] version)
                       (assoc-in [:compiled [def-name version]] f)
                       (update :log conj {:event :define :name def-name :version version
                                          :author author :at (:at entry)}))))
          {:name def-name :version version})))))

(defn rollback!
  "Make the version before the active one active again. Returns
  {:name :version} or {:error ...}."
  [{:keys [lock state]} def-name {:keys [author]}]
  (locking lock
    (let [active (get-in @state [:defs def-name :active])]
      (cond
        (nil? active) {:error "no such definition"}
        (<= active 1) {:error "already at the first version"}
        :else
        (let [version (dec active)]
          (swap! state
                 (fn [s]
                   (-> s
                       (assoc-in [:defs def-name :active] version)
                       (update :log conj {:event :rollback :name def-name :version version
                                          :author author :at (now)}))))
          {:name def-name :version version})))))

(defn describe
  "The genome as plain data: every definition with its active version and
  history. Leaves out the compiled functions."
  [{:keys [state]}]
  (:defs @state))

(defn event-log [{:keys [state]}]
  (:log @state))

(defn lookup
  "The compiled function for the active version of `def-name`, or nil."
  [{:keys [state]} def-name]
  (let [s @state]
    (when-let [active (get-in s [:defs def-name :active])]
      (get-in s [:compiled [def-name active]]))))

(defn invoke
  "Call the active version of `def-name` with `input` on another thread,
  waiting at most :timeout-ms. Returns one of
  {:result x}, {:error :not-found}, {:error :timeout}, {:error :exception :message m}.

  On timeout the thread is interrupted, but a tight loop that never checks
  for interruption keeps running: the JVM can't kill it."
  [{:keys [opts] :as genome} def-name input]
  (if-let [f (lookup genome def-name)]
    (let [fut (future (f input))]
      (try
        {:result (.get ^java.util.concurrent.Future fut (long (:timeout-ms opts)) TimeUnit/MILLISECONDS)}
        (catch TimeoutException _
          (future-cancel fut)
          {:error :timeout})
        (catch java.util.concurrent.ExecutionException e
          {:error :exception :message (ex-message (or (ex-cause e) e))})))
    {:error :not-found}))

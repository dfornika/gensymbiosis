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

(def name-pattern
  "Definition names: lower-case letters, digits and dashes, starting with a letter."
  #"^[a-z][a-z0-9-]{0,62}$")

(def max-examples
  "Most examples one new version may carry."
  50)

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

(defn- call-with-timeout
  "Call `f` with `input` on another thread, waiting at most `timeout-ms`.
  Returns {:result x}, {:error :timeout} or {:error :exception :message m}.

  On timeout the thread is interrupted, but a tight loop that never checks
  for interruption keeps running: the JVM can't kill it."
  [f input timeout-ms]
  (let [fut (future (f input))]
    (try
      {:result (.get ^java.util.concurrent.Future fut (long timeout-ms) TimeUnit/MILLISECONDS)}
      (catch TimeoutException _
        (future-cancel fut)
        {:error :timeout})
      (catch java.util.concurrent.ExecutionException e
        {:error :exception :message (ex-message (or (ex-cause e) e))}))))

(defn run-examples
  "Run `f` on each example's :input and compare with its :output using
  `equiv` (a function of expected and actual). Returns a vector of failures,
  empty when every example passed. A failure has :index, :input, :expected
  and either :actual or :error."
  [f examples {:keys [timeout-ms equiv] :or {timeout-ms 2000 equiv =}}]
  (into []
        (keep-indexed
         (fn [i {:keys [input output]}]
           (let [{:keys [result error message]} (call-with-timeout f input timeout-ms)
                 failure {:index i :input input :expected output}]
             (cond
               error                       (assoc failure :error (if message (str "exception: " message) (name error)))
               (not (equiv output result)) (assoc failure :actual result)
               :else                       nil))))
        examples))

(defn define!
  "Compile `source` and, if it compiles and passes its examples, make it the
  new active version of `def-name`. Returns {:name :version} or {:error ...}.

  Options:
   :author    who made the change, for the log
   :examples  [{:input x :output y} ...]: the new version only goes live if
              (f x) gives y for every example. They are kept with the version.
   :equiv     how to compare expected and actual output (default =). The
              HTTP layer compares as JSON, so :ok and \"ok\" count as equal."
  [{:keys [opts lock state]} def-name source {:keys [author examples equiv]}]
  (let [{f :fn :as result} (compile-source source opts)
        failures (when (and f (seq examples))
                   (run-examples f examples (cond-> {:timeout-ms (:timeout-ms opts)}
                                              equiv (assoc :equiv equiv))))]
    (cond
      (not f)
      (dissoc result :form)

      (seq failures)
      {:error (str (count failures) " of " (count examples) " examples failed")
       :failures failures}

      :else
      (locking lock
        (let [version (inc (count (get-in @state [:defs def-name :versions])))
              entry   (cond-> {:version version :source source :author author :at (now)}
                        (seq examples) (assoc :examples (vec examples)))]
          (swap! state
                 (fn [s]
                   (-> s
                       (update-in [:defs def-name :versions] (fnil conj []) entry)
                       (assoc-in [:defs def-name :active] version)
                       (assoc-in [:compiled [def-name version]] f)
                       (update :log conj (cond-> {:event :define :name def-name :version version
                                                  :author author :at (:at entry)}
                                           (seq examples) (assoc :examples-passed (count examples)))))))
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

(defn events-since
  "Log events after the first `after` ones, waiting up to `timeout-ms` for
  at least one to appear. Returns {:events [...] :next n}, where `n` is the
  `after` to pass next time. For long polling."
  [{:keys [state]} after timeout-ms]
  (let [after (max 0 after)
        p     (promise)
        k     (gensym "events-since")]
    (add-watch state k (fn [_ _ _ new-state]
                         (when (> (count (:log new-state)) after)
                           (deliver p true))))
    (try
      ;; Only wait when the caller is up to date. An `after` past the end
      ;; (the server restarted) returns at once so the caller can resync.
      (when (= (count (:log @state)) after)
        (deref p timeout-ms nil))
      (finally
        (remove-watch state k)))
    (let [log (:log @state)
          n   (count log)]
      {:events (if (< after n) (subvec log after) [])
       :next   n})))

(defn lookup
  "The compiled function for the active version of `def-name`, or nil."
  [{:keys [state]} def-name]
  (let [s @state]
    (when-let [active (get-in s [:defs def-name :active])]
      (get-in s [:compiled [def-name active]]))))

(defn invoke
  "Call the active version of `def-name` with `input`, waiting at most
  :timeout-ms. Returns one of {:result x}, {:error :not-found},
  {:error :timeout}, {:error :exception :message m}."
  [{:keys [opts] :as genome} def-name input]
  (if-let [f (lookup genome def-name)]
    (call-with-timeout f input (:timeout-ms opts))
    {:error :not-found}))

(defn restore!
  "Put back a version (an entry with :version :source, and maybe :author :at
  :examples) exactly as it was recorded, without re-running its examples:
  they passed when it went live. For replaying a journal. A version that no
  longer compiles is kept in the history but can't be called. Returns
  {:name :version} or {:name :version :error e}."
  [{:keys [opts lock state]} def-name {:keys [version source] :as entry}]
  (let [{f :fn error :error} (compile-source source opts)
        entry (select-keys entry [:version :source :author :at :examples])]
    (locking lock
      (swap! state
             (fn [s]
               (-> s
                   ;; In order, so this appends; a version out of order replaces.
                   (update-in [:defs def-name :versions]
                              (fn [vs]
                                (let [vs (or vs [])]
                                  (if (<= (dec version) (count vs)) (assoc vs (dec version) entry) vs))))
                   (assoc-in [:defs def-name :active] version)
                   (cond-> f (assoc-in [:compiled [def-name version]] f))
                   (update :log conj {:event :restore :name def-name :version version
                                      :author (:author entry) :at (:at entry)})))))
    (cond-> {:name def-name :version version}
      error (assoc :error error))))

(defn restore-active!
  "Make `version` of `def-name` active again, for replaying a rollback."
  [{:keys [lock state]} def-name version]
  (locking lock
    (when (get-in @state [:defs def-name :versions (dec version)])
      (swap! state assoc-in [:defs def-name :active] version))))

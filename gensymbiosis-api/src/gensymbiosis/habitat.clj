(ns gensymbiosis.habitat
  "The habitat: a small world that lives on the server and is shaped by two
  evolvable definitions.

    habitat-step  (fn [{:keys [world event]}] new-world)
    habitat-view  (fn [{:keys [world]}] hiccup)

  Events come in from browsers, agents and a heartbeat, queue on a
  core.async channel, and one loop folds them into the world with
  habitat-step. After every change habitat-view renders the world to hiccup,
  which is only data, and the new snapshot is broadcast on a mult to anyone
  watching (the web UI over a WebSocket). The UI draws the hiccup, and the
  events it sends back are data the view put there, so code and data go
  round in a loop: the server's code writes the page, the page writes the
  server's world, and anyone with the token can rewrite either function
  while it runs.

  If the world has a :tick-ms, a heartbeat sends {:type \"tick\"} that often
  (no faster than min-tick-ms), so the world can change on its own.

  Only this namespace's loop changes the world, so updates never race."
  (:require [clojure.core.async :as a]
            [clojure.tools.logging :as log]
            [gensymbiosis.evolve :as evolve]))

(def step-gene "habitat-step")
(def view-gene "habitat-view")
(def min-tick-ms 50)

(defn create
  "A habitat over `genome`, not yet running."
  [genome]
  (let [changes (a/chan (a/sliding-buffer 1))]
    {:genome  genome
     :state   (atom {:version 0 :world {} :view nil :error nil})
     ;; Dropping, so a flood of events can never block a sender.
     :inbox   (a/chan (a/dropping-buffer 1024))
     :changes changes
     :mult    (a/mult changes)
     :stop    (a/chan)
     :watch-key (keyword "gensymbiosis.habitat" (str (gensym "genes")))}))

(defn- genes [{:keys [genome]}]
  {:step (some? (evolve/lookup genome step-gene))
   :view (some? (evolve/lookup genome view-gene))})

(defn snapshot
  "The habitat as data: {:version :world :view :error :genes}."
  [{:keys [state] :as habitat}]
  (assoc @state :genes (genes habitat)))

(defn- problem [gene {:keys [error message]}]
  (str gene " "
       (case error
         :timeout "timed out"
         :exception (str "threw: " message)
         (name error))))

(defn- render
  "World -> {:view v} or {:view nil :error e}. No view gene, no view."
  [{:keys [genome]} world]
  (if (evolve/lookup genome view-gene)
    (let [r (evolve/invoke genome view-gene {:world world})]
      (if (contains? r :result)
        {:view (:result r)}
        {:view nil :error (problem view-gene r)}))
    {:view nil}))

(defn- step
  "World and event -> {:world w} or {:world old :error e}."
  [{:keys [genome]} world event]
  (if (evolve/lookup genome step-gene)
    (let [r (evolve/invoke genome step-gene {:world world :event event})]
      (if (contains? r :result)
        {:world (:result r)}
        {:world world :error (problem step-gene r)}))
    {:world world}))

(defn- handle
  "Apply one inbox message to the state value. Messages are
  {::kind :event :event e}, {::kind :set-world :world w} or
  {::kind :rerender}."
  [habitat s {::keys [kind] :as msg}]
  (let [{:keys [world error]} (case kind
                                :event     (step habitat (:world s) (:event msg))
                                :set-world {:world (:world msg)}
                                :rerender  {:world (:world s)})
        rendered (render habitat world)]
    {:version (inc (:version s))
     :world   world
     :view    (:view rendered)
     :error   (or error (:error rendered))}))

(defn tick-ms
  "How often the world asks to be ticked, or nil."
  [world]
  (let [ms (when (map? world) (:tick-ms world))]
    (when (and (number? ms) (pos? ms))
      (max min-tick-ms (long ms)))))

(defn start!
  "Start the loop, the heartbeat and the gene watcher. Returns the habitat."
  [{:keys [state inbox changes stop genome] :as habitat}]
  ;; The loop. A real thread, since evolved functions block.
  (a/thread
    (loop []
      (let [[msg ch] (a/alts!! [stop inbox] :priority true)]
        (when (and msg (= ch inbox))
          (try
            (let [s (swap! state #(handle habitat % msg))]
              (a/put! changes (assoc s :genes (genes habitat))))
            (catch Throwable t
              (log/warn t "habitat loop: message failed")))
          (recur)))))
  ;; The heartbeat. Reads the world's :tick-ms every beat, so a step can
  ;; speed it up, slow it down or stop it.
  (a/go-loop []
    (let [ms (tick-ms (:world @state))
          [_ ch] (a/alts! [stop (a/timeout (or ms 250))])]
      (when-not (= ch stop)
        (when ms (a/>! inbox {::kind :event :event {:type "tick"}}))
        (recur))))
  ;; When someone redefines or rolls back a gene, re-render so watchers see
  ;; the new code at once.
  (add-watch (:state genome) (:watch-key habitat)
             (fn [_ _ old new]
               (when (not= (select-keys (:defs old) [step-gene view-gene])
                           (select-keys (:defs new) [step-gene view-gene]))
                 (a/put! inbox {::kind :rerender}))))
  habitat)

(defn stop! [{:keys [stop genome watch-key] :as habitat}]
  (remove-watch (:state genome) watch-key)
  (a/close! stop)
  habitat)

(defn send!
  "Queue an event (any data, usually a map with a :type) for habitat-step."
  [{:keys [inbox]} event]
  (a/put! inbox {::kind :event :event event}))

(defn set-world!
  "Queue a replacement world."
  [{:keys [inbox]} world]
  (a/put! inbox {::kind :set-world :world world}))

(defn watch!
  "A channel that gets every new snapshot (latest only, if the reader falls
  behind). Close it with unwatch!."
  [{:keys [mult]}]
  (let [ch (a/chan (a/sliding-buffer 1))]
    (a/tap mult ch)
    ch))

(defn unwatch! [{:keys [mult]} ch]
  (a/untap mult ch)
  (a/close! ch))

(defn await-snapshot
  "Block until (pred snapshot) is true or `timeout-ms` passes. Returns the
  latest snapshot either way. For tests and tools."
  [habitat pred timeout-ms]
  (let [ch (watch! habitat)
        deadline (a/timeout timeout-ms)]
    (try
      (loop []
        (let [s (snapshot habitat)]
          (if (pred s)
            s
            (let [[_ port] (a/alts!! [ch deadline])]
              (if (= port deadline)
                (snapshot habitat)
                (recur))))))
      (finally (unwatch! habitat ch)))))

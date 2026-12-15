(ns gensymbiosis.ui.page.engine
  "Runs the page's program against its world.

  The world is a DataScript connection. Every frame the engine calls the
  program's `step` (and transacts what it returns) and `draw` (and returns
  the shapes). Calls are guarded: if a hook throws, the error goes on the
  cell that defined it and the engine goes back to the last version of that
  hook that ran cleanly, so a bad edit can't take the page down.

  The program can also reach out: the `page` namespace it sees (page-ns
  below) has helpers to change its own cells, send code to the server, and
  run things on a timer. Code the server pushes runs in the same context
  (eval-pushed!)."
  (:require [cljs.reader]
            [clojure.string :as str]
            [datascript.core :as d]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.ui.page.console :as console]
            [gensymbiosis.ui.page.program :as program]
            [sci.core :as sci]))

(def storage-key "gensymbiosis-page-program")

;; What the UI shows, kept small so React only re-renders on real changes:
;; {:cells [...] :errors {id msg} :owners {hook id} :controls [...]
;;  :settings {id value} :dirty? bool}
(defonce !ui (atom {:cells [] :errors {} :owners {} :controls [] :settings {}}))

;; What the frame loop uses. Not watched by React.
;; {:conn conn :live {hook value} :good {hook value} :t seconds}
(defonce !run (atom nil))

;; How the engine reaches the server; gensymbiosis.ui.page.wire fills it in:
;; {:eval (fn [code]) :report (fn [data]) :share (fn [cells]) :reset (fn [])}
(defonce !link (atom {}))

(defn- link! [k & args]
  (when-let [f (get @!link k)] (apply f args)))

(defn- set-error!
  "Put an error on a cell, or in the console when it's code the server
  pushed rather than a cell's."
  [cell-id msg]
  (if (some #(= cell-id (:id %)) (:cells @!ui))
    (swap! !ui assoc-in [:errors cell-id] msg)
    (console/add! :error msg)))

(defn- default-schema [] {:setting/id {:db/unique :db.unique/identity}})

(defn settings-of
  "Every control's value, {id value}, read from the world."
  [db]
  (into {} (d/q '[:find ?k ?v :where [?e :setting/id ?k] [?e :setting/value ?v]] db)))

(defn- sync-controls!
  "Give every control a setting in the world, keeping existing values."
  [conn controls]
  (let [have (settings-of @conn)
        tx   (for [{:keys [id value]} controls
                   :when (and (keyword? id) (not (contains? have id)))]
               {:setting/id id :setting/value (or value 0)})]
    (when (seq tx) (d/transact! conn (vec tx)))
    (swap! !ui assoc :controls (vec (filter (comp keyword? :id) controls))
           :settings (settings-of @conn))))

(defn- save! [cells]
  (try (.setItem js/localStorage storage-key (pr-str cells)) (catch :default _ nil)))

(defn saved-cells
  "The program saved in this browser, or nil."
  []
  (try
    (some-> (.getItem js/localStorage storage-key) cljs.reader/read-string vec not-empty)
    (catch :default _ nil)))

(defn- guarded
  "Call hook `k` with `args`. On an exception: put the error on the cell that
  owns `k`, fall back to the last good version, and return ::failed."
  [k & args]
  (let [{:keys [live]} @!run]
    (if-let [f (get live k)]
      (try
        (apply f args)
        (catch :default e
          (set-error! (get-in @!ui [:owners k] "?") (str (name k) " threw: " (program/describe-error e)))
          (swap! !run (fn [r] (assoc-in r [:live k] (get-in r [:good k]))))
          ::failed))
      ::missing)))

(defn- as-tx
  "A hook's result: tx-data, or {:tx [...] :notes [...]}. -> [tx notes]."
  [result]
  (cond
    (map? result)        [(vec (:tx result)) (vec (:notes result))]
    (sequential? result) [(vec result) []]
    :else                [[] []]))

(defn- apply-result!
  "Transact a hook's result. A bad transaction counts as the hook failing."
  [k result]
  (let [[tx notes] (as-tx result)]
    (try
      (when (seq tx) (d/transact! (:conn @!run) tx))
      notes
      (catch :default e
        (set-error! (get-in @!ui [:owners k] "?") (str (name k) " returned a bad transaction: " (ex-message e)))
        (swap! !run (fn [r] (assoc-in r [:live k] (get-in r [:good k]))))
        []))))

(defn- fresh-world!
  "Empty the world and run setup."
  []
  (let [{:keys [conn live]} @!run
        schema (let [s (:schema live)] (if (map? s) s (default-schema)))]
    (d/reset-conn! conn (d/empty-db (merge (default-schema) schema)))
    (sync-controls! conn (:controls live))
    (let [result (guarded :setup (settings-of @conn))]
      (when-not (keyword? result) (apply-result! :setup result)))))

(declare page-ns)

(defn load!
  "Evaluate `cells` and make them the page's program. Hooks a cell failed to
  define keep their last good version. With :fresh? the world starts over."
  [cells {:keys [fresh?]}]
  (let [cells (vec cells)
        {:keys [values owners errors ctx]} (program/evaluate cells (page-ns))]
    (when-not @!run
      (reset! !run {:conn (d/create-conn (default-schema)) :live {} :good {} :t 0}))
    ;; New hooks go live at once; :good stays what last ran cleanly, so a
    ;; new hook that throws falls back to the one before it.
    (swap! !run (fn [r] (assoc r :live (merge (:good r) values) :ctx ctx)))
    (swap! !ui assoc :cells cells :errors errors :owners owners)
    (save! cells)
    (if fresh?
      (fresh-world!)
      (sync-controls! (:conn @!run) (:controls (:live @!run))))
    errors))

(defn apply-cell!
  "Replace (or add) one cell's source and reload the program, keeping the
  world. With the token, every other open page gets it too."
  [id source]
  (load! (cells/set-cell (:cells @!ui) id source) {})
  (link! :share (:cells @!ui)))

(defn adopt!
  "Run a program the server shared, keeping the world (or starting one, if
  the page hasn't started yet). Nothing to do if it's already running."
  [cells]
  (cond
    (not @!run)                    (load! cells {:fresh? true})
    (not= (vec cells) (:cells @!ui)) (load! cells {})))

;; ---------------------------------------------------------------------------
;; Timers the program can start with page/every!

(defonce !timers (atom {}))

(defn stop-timer! [k]
  (when-let [id (get @!timers k)] (js/clearInterval id))
  (swap! !timers dissoc k)
  nil)

(defn stop-timers! []
  (doseq [k (keys @!timers)] (stop-timer! k)))

(defn every!
  "Call (f) every `seconds` (at least 0.05) until (page/stop! k)."
  [k seconds f]
  (stop-timer! k)
  (let [last-error (atom nil)
        id (js/setInterval
            (fn []
              (try (f)
                   (catch :default e
                     (let [m (str k " threw: " (program/describe-error e))]
                       (when (not= m @last-error)
                         (reset! last-error m)
                         (console/add! :error m))))))
            (max 50 (* 1000 seconds)))]
    (swap! !timers assoc k id)
    k))

(defn reset-here!
  "Back to the known-good program and a fresh world, with no timers, in
  this page only."
  []
  (stop-timers!)
  (when @!run (swap! !run assoc :good {}))
  (load! program/known-good {:fresh? true}))

(defn reset-page!
  "reset-here!, and with the token the server stops its loops and every
  open page goes back too."
  []
  (reset-here!)
  (link! :reset))

(defn start!
  "Load the saved program (or the known-good one) once per page load."
  []
  (when-not @!run
    (load! (or (saved-cells) program/known-good) {:fresh? true})))

(defn set-setting! [id value]
  (d/transact! (:conn @!run) [{:setting/id id :setting/value value}])
  (swap! !ui assoc-in [:settings id] value))

(defn frame!
  "One frame: step, then draw. Returns {:shapes [...] :notes [...]
  :background colour}."
  [{:keys [dt width height]}]
  (let [t      (+ (:t @!run) dt)
        _      (swap! !run assoc :t t)
        frame  {:t t :dt dt :width width :height height
                :settings (settings-of @(:conn @!run))}
        result (guarded :step @(:conn @!run) frame)
        notes  (if (keyword? result) [] (apply-result! :step result))
        shapes (guarded :draw @(:conn @!run) frame)
        ok?    (and (not= ::failed result) (not= ::failed shapes))]
    ;; A frame that ran cleanly makes what ran the new last-good.
    (when ok?
      (swap! !run (fn [r] (assoc r :good (:live r)))))
    {:shapes     (if (keyword? shapes) [] shapes)
     :notes      notes
     :background (get-in @!run [:live :background])}))

(defn tap!
  "A click or touch at x, y (pixels). Returns notes to play."
  [{:keys [x y width height]}]
  (let [frame  {:t (:t @!run) :dt 0 :x x :y y :width width :height height
                :settings (settings-of @(:conn @!run))}
        result (guarded :tap @(:conn @!run) frame)]
    (if (keyword? result) [] (apply-result! :tap result))))

(defn clear-error! [id]
  (swap! !ui update :errors dissoc id))

;; ---------------------------------------------------------------------------
;; Reaching out

(def max-sends-per-second
  "page/send! and page/report! together. More than this and they're dropped,
  so a step that sends every frame can't flood the server."
  20)

(defonce ^:private !rate (atom {:second 0 :n 0 :warned 0}))

(defn- allow-send? []
  (let [now (js/Math.floor (/ (js/Date.now) 1000))
        {:keys [n warned]} (swap! !rate (fn [{:keys [second] :as r}]
                                          (if (= second now) (update r :n inc) (assoc r :second now :n 1))))]
    (or (<= n max-sends-per-second)
        (do (when (not= warned now)
              (swap! !rate assoc :warned now)
              (console/add! :error (str "more than " max-sends-per-second
                                        " sends a second; dropping some")))
            false))))

(defn- show [x] (if (string? x) x (pr-str x)))

(defn page-ns
  "What the program sees as `page`."
  []
  {'db           (fn [] @(:conn @!run))
   'transact!    (fn [tx] (d/transact! (:conn @!run) tx) nil)
   'settings     (fn [] (settings-of @(:conn @!run)))
   'set-setting! (fn [k v] (set-setting! k v) nil)
   'cells        (fn [] (:cells @!ui))
   'cell         (fn [id] (cells/cell (:cells @!ui) id))
   'set-cell!    (fn [id source] (apply-cell! id source) nil)
   'log!         (fn [& xs] (console/add! :log (str/join " " (map show xs))) nil)
   'send!        (fn [code] (when (allow-send?) (link! :eval (show code))) nil)
   'report!      (fn [data] (when (allow-send?) (link! :report data)) nil)
   'every!       every!
   'stop!        stop-timer!
   'stop-all!    stop-timers!})

(defn eval-pushed!
  "Evaluate code (text) in the running program's context, as the server
  asked. Hooks it defines go live at once, until the program next loads.
  Returns {:value v} or {:error msg}."
  [code]
  (if-let [ctx (:ctx @!run)]
    (try
      (let [before  (program/snapshot ctx)
            value   (sci/eval-string* ctx code)
            after   (program/snapshot ctx)
            changed (for [[k f] after :when (not (identical? f (get before k)))] k)]
        (when (seq changed)
          (swap! !run update :live merge (select-keys after changed))
          (swap! !ui update :owners merge (zipmap changed (repeat "server")))
          (when (some #{:controls} changed)
            (sync-controls! (:conn @!run) (:controls after))))
        {:value value})
      (catch :default e {:error (program/describe-error e)}))
    {:error "the page isn't running yet"}))

(ns gensymbiosis.ui.page.engine
  "Runs the page's program against its world.

  The world is a DataScript connection. Every frame the engine calls the
  program's `step` (and transacts what it returns) and `draw` (and returns
  the shapes). Calls are guarded: if a hook throws, the error goes on the
  cell that defined it and the engine goes back to the last version of that
  hook that ran cleanly, so a bad edit can't take the page down."
  (:require [cljs.reader]
            [datascript.core :as d]
            [gensymbiosis.ui.page.program :as program]))

(def storage-key "gensymbiosis-page-program")

;; What the UI shows, kept small so React only re-renders on real changes:
;; {:cells [...] :errors {id msg} :owners {hook id} :controls [...]
;;  :settings {id value} :dirty? bool}
(defonce !ui (atom {:cells [] :errors {} :owners {} :controls [] :settings {}}))

;; What the frame loop uses. Not watched by React.
;; {:conn conn :live {hook value} :good {hook value} :t seconds}
(defonce !run (atom nil))

(defn- set-error! [cell-id msg]
  (swap! !ui assoc-in [:errors cell-id] msg))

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

(defn load!
  "Evaluate `cells` and make them the page's program. Hooks a cell failed to
  define keep their last good version. With :fresh? the world starts over."
  [cells {:keys [fresh?]}]
  (let [cells (vec cells)
        {:keys [values owners errors]} (program/evaluate cells)]
    (when-not @!run
      (reset! !run {:conn (d/create-conn (default-schema)) :live {} :good {} :t 0}))
    ;; New hooks go live at once; :good stays what last ran cleanly, so a
    ;; new hook that throws falls back to the one before it.
    (swap! !run (fn [r] (assoc r :live (merge (:good r) values))))
    (swap! !ui assoc :cells cells :errors errors :owners owners)
    (save! cells)
    (if fresh?
      (fresh-world!)
      (sync-controls! (:conn @!run) (:controls (:live @!run))))
    errors))

(defn apply-cell!
  "Replace one cell's source and reload the program, keeping the world."
  [id source]
  (load! (mapv #(if (= id (:id %)) (assoc % :source source) %) (:cells @!ui)) {}))

(defn reset-page!
  "Back to the known-good program and a fresh world."
  []
  (when @!run (swap! !run assoc :good {}))
  (load! program/known-good {:fresh? true}))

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

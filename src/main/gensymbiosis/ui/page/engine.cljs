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
  (eval-pushed!).

  Portals live on the server; the engine keeps a copy of them in the world
  as :portal/... entities. Motes the program throws (:throw from step or
  tap) go out in small batches; motes coming back go to its `emerge`."
  (:require [cljs.reader]
            [clojure.string :as str]
            [datascript.core :as d]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.life.station :as station]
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
;; {:eval (fn [code]) :report (fn [data]) :share (fn [cells]) :reset (fn [])
;;  :through (fn [portal motes]) -> true if sent
;;  :portal-update (fn [id changes]) -> true if sent}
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

(defn- default-schema []
  {:setting/id {:db/unique :db.unique/identity}
   :portal/id  {:db/unique :db.unique/identity}})

;; ---------------------------------------------------------------------------
;; Portals, as the server last said (or these two, until it does)

(def local-portals
  [{:id "p1" :kind "prism" :x 0.22 :y 0.3 :ox 0.78 :oy 0.72}
   {:id "p2" :kind "transpose" :x 0.78 :y 0.3 :ox 0.22 :oy 0.72}])

;; {:portals [...] :auto? bool :kinds [{:kind :about}] :from-server? bool}
(defonce !portals (atom {:portals local-portals :auto? false :kinds [] :from-server? false}))

(defn- portal->entity [{:keys [id kind x y ox oy to]}]
  (cond-> {:portal/id id :portal/kind (or kind "custom")
           :portal/x x :portal/y y :portal/ox ox :portal/oy oy}
    to (assoc :portal/to to)))

(defn- sync-portals!
  "Make the world's :portal/... entities match `ps`."
  [conn ps]
  (let [db    @conn
        ids   (set (map :id ps))
        stale (for [[e id] (d/q '[:find ?e ?id :where [?e :portal/id ?id]] db)
                    :when (not (contains? ids id))]
                e)
        unlink (for [{:keys [id to]} ps
                     :when (nil? to)
                     :let [e (d/entid db [:portal/id id])]
                     :when e
                     :let [old (:portal/to (d/entity db e))]
                     :when old]
                 [:db/retract e :portal/to old])]
    (d/transact! conn (vec (concat (for [e stale] [:db/retractEntity e])
                                   unlink
                                   (map portal->entity ps))))))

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

(defn- realized
  "A hook's result with its lazy parts (a lazy seq of shapes, or the :tx,
  :notes and :throw of a map) made real, so an error in them is caught
  here and lands on the cell, not in the browser console."
  [r]
  (cond
    (map? r) (reduce-kv (fn [m k v] (if (seq? v) (assoc m k (vec v)) m)) r r)
    (seq? r) (vec r)
    :else    r))

(defn- guarded
  "Call hook `k` with `args`. On an exception: put the error on the cell that
  owns `k`, fall back to the last good version, and return ::failed."
  [k & args]
  (let [{:keys [live]} @!run]
    (if-let [f (get live k)]
      (try
        (realized (apply f args))
        (catch :default e
          (set-error! (get-in @!ui [:owners k] "?") (str (name k) " threw: " (program/describe-error e)))
          (swap! !run (fn [r] (assoc-in r [:live k] (get-in r [:good k]))))
          ::failed))
      ::missing)))

(defn- as-tx
  "A hook's result: tx-data, or {:tx [...] :notes [...] :throw [...]}.
  -> [tx notes throws]."
  [result]
  (cond
    (map? result)        [(vec (:tx result)) (vec (:notes result))
                          (vec (filter #(and (map? %) (string? (:portal %)) (seq (:motes %)))
                                       (:throw result)))]
    (sequential? result) [(vec result) [] []]
    :else                [[] [] []]))

;; Motes thrown since the last batch went out: [{:portal id :motes [...]}]
(defonce !outbox (atom []))
;; Motes that came back, waiting for the next frame: [{:portal id :motes [...]}]
(defonce !inbox (atom []))

(defonce ^:private !compiled (atom {}))

;; How many motes this page has thrown into portals and seen come out.
(defonce !traffic (atom {:thrown 0 :emerged 0}))

(def max-motes-out
  "Per batch, so a page can't send a flood."
  48)

(defn- apply-result!
  "Transact a hook's result. A bad transaction counts as the hook failing."
  [k result]
  (let [[tx notes throws] (as-tx result)]
    (try
      (when (seq tx) (d/transact! (:conn @!run) tx))
      (when (seq throws) (swap! !outbox into throws))
      notes
      (catch :default e
        (set-error! (get-in @!ui [:owners k] "?") (str (name k) " returned a bad transaction: " (ex-message e)))
        (swap! !run (fn [r] (assoc-in r [:live k] (get-in r [:good k]))))
        []))))

(defn- fresh-world!
  "Empty the world, start its clock again, and run setup."
  []
  (swap! !run assoc :t 0 :sent-at 0)
  (let [{:keys [conn live]} @!run
        schema (let [s (:schema live)] (if (map? s) s (default-schema)))]
    (d/reset-conn! conn (d/empty-db (merge (default-schema) schema)))
    (sync-controls! conn (:controls live))
    (sync-portals! conn (:portals @!portals))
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
    (reset! !compiled {})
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
  (reset! !outbox [])
  (reset! !inbox [])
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

(defn- emerge-here!
  "Motes come out of `portal` in this page, as they went in (for when the
  server can't be reached)."
  [portal motes]
  (js/setTimeout #(swap! !inbox conj {:portal portal :motes motes}) 500))

(def batch-seconds 0.2)

(defn- send-thrown!
  "Every few frames, send what fell into portals since the last batch."
  [t]
  (when (and (seq @!outbox) (>= (- t (:sent-at @!run 0)) batch-seconds))
    (swap! !run assoc :sent-at t)
    (let [[batch] (reset-vals! !outbox [])]
      (doseq [[portal throws] (group-by :portal batch)
              :let [motes (vec (take max-motes-out (mapcat :motes throws)))]]
        (swap! !traffic update :thrown + (count motes))
        (when-not (link! :through portal motes)
          (emerge-here! portal motes))))))

(defn- take-emerged!
  "Hand every batch of motes that came back to the program's `emerge`.
  Returns notes to play."
  [frame]
  (let [[batches] (reset-vals! !inbox [])]
    (vec (mapcat (fn [{:keys [portal motes]}]
                   (let [result (guarded :emerge @(:conn @!run) (assoc frame :portal portal :motes motes))]
                     (if (keyword? result) [] (apply-result! :emerge result))))
                 batches))))

(defn emerge!
  "Motes came out of `portal` (from the server). They join the world on the
  next frame, through the program's `emerge`."
  [portal motes]
  (when (and (string? portal) (sequential? motes))
    (swap! !traffic update :emerged + (count motes))
    (swap! !inbox conj {:portal portal :motes (vec motes)})))

(defn set-portals!
  "The server's portals. They go into the world at once."
  [{:keys [portals auto? kinds]}]
  (swap! !portals assoc :portals (vec portals) :auto? (boolean auto?)
         :kinds (vec kinds) :from-server? true)
  (when-let [conn (:conn @!run)]
    (sync-portals! conn (vec portals))))

(defonce !census (atom nil))

(defn set-census!
  "The server's latest count of its world of hosts and viruses,
  {:census {...} :history [[S I R viruses] ...]}."
  [c]
  (reset! !census c))

(defonce !environments (atom nil))

(defn set-environments!
  "The server's latest view of its environments: {:canvas id :links [...]
  :envs [{:id :about :census :history :strains :top ...}]}."
  [v]
  (reset! !environments v))

(defn counts
  "For the browser tests: how many motes, organisms and portals are in the
  world, where each portal's mouth is, the portal traffic, and the errors
  showing on cells."
  []
  (merge
   @!traffic
   (if-let [conn (:conn @!run)]
     {:motes   (count (d/q '[:find ?e :where [?e :mote/x]] @conn))
      :organisms (count (d/q '[:find ?e :where [?e :mote/organism]] @conn))
      :portals (count (d/q '[:find ?e :where [?e :portal/id]] @conn))
      ;; The server's robots (gensymbiosis.ui.page.battlefield), and any
      ;; the canvas program has of its own.
      :robots  (into (mapv (fn [[_ x y]] [x y]) (battlefield/positions))
                     (for [[x y o] (d/q '[:find ?x ?y ?o :where [?e :mote/organism ?o]
                                          [?e :mote/x ?x] [?e :mote/y ?y]] @conn)
                           :when (= :host (keyword (:kind o)))]
                       [x y]))
      :where   (into {} (for [[id x y] (d/q '[:find ?id ?x ?y :where [?e :portal/id ?id]
                                              [?e :portal/x ?x] [?e :portal/y ?y]] @conn)]
                          [id [x y]]))}
     {:motes 0 :organisms 0 :portals 0 :robots [] :where {}})
   {:errors (vec (vals (:errors @!ui)))
    :census (some? @!census)}))

(declare !picked)

(defn frame!
  "One frame: step, then draw. Returns {:shapes [...] :notes [...]
  :background colour}."
  [{:keys [dt width height pixel view-width view-height]}]
  (let [t      (+ (:t @!run) dt)
        _      (swap! !run assoc :t t)
        frame  {:t t :dt dt :width width :height height :pixel (or pixel 1)
                :view-width (or view-width width) :view-height (or view-height height)
                :settings (settings-of @(:conn @!run))
                :picked (:eid @!picked)}
        back   (take-emerged! frame)
        result (guarded :step @(:conn @!run) frame)
        notes  (into back (if (keyword? result) [] (apply-result! :step result)))
        _      (send-thrown! t)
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
  (let [frame  {:t (or (:t @!run) 0) :dt 0 :x x :y y :width width :height height
                :settings (settings-of @(:conn @!run))}
        result (guarded :tap @(:conn @!run) frame)]
    (if (keyword? result) [] (apply-result! :tap result))))

;; ---------------------------------------------------------------------------
;; Picking a robot

;; The robot whose profile is open: {:eid n} or nil.
(defonce !picked (atom nil))

(def pick-radius
  "How close to a robot's middle a click picks it, in pixels."
  24)

(defn pick-at
  "The world's entity id of the robot nearest x, y (pixels), within
  pick-radius, or nil."
  [{:keys [x y width height]}]
  (when-let [conn (:conn @!run)]
    (->> (d/q '[:find ?e ?mx ?my ?o :where [?e :mote/organism ?o] [?e :mote/x ?mx] [?e :mote/y ?my]] @conn)
         (keep (fn [[e mx my o]]
                 (when (= :host (keyword (:kind o)))
                   (let [dist (js/Math.hypot (- x (* width mx)) (- y (* height my)))]
                     (when (< dist pick-radius) [dist e])))))
         (sort-by first)
         first
         second)))

;; A robot being carried: {:eid :from [x y] :moved? bool}.
(defonce !carry (atom nil))

(defn pick-robot!
  "Open the profile of the server's robot at x, y (see
  gensymbiosis.ui.page.battlefield), if there is one. Returns true when a
  robot was picked."
  [at]
  (when-let [id (battlefield/pick at pick-radius)]
    (reset! !picked {:eid id})
    true))

(defn pick!
  "Open the profile of the robot at x, y, if there is one, and take hold
  of it, so dragging carries it. Returns true when a robot was picked."
  [at]
  (when-let [e (pick-at at)]
    (reset! !picked {:eid e})
    (let [m (d/entity @(:conn @!run) e)]
      (reset! !carry {:eid e :from [(:mote/x m) (:mote/y m)] :moved? false}))
    true))

(defn carrying? [] (some? @!carry))

(defn carry!
  "Pointer moved to x, y (pixels) while holding a robot: it comes along."
  [{:keys [x y width height]}]
  (when-let [{:keys [eid]} @!carry]
    (swap! !carry assoc :moved? true)
    (d/transact! (:conn @!run)
                 [{:db/id eid :mote/x (max 0.01 (min 0.99 (/ x width))) :mote/y (max 0.01 (min 0.99 (/ y height)))
                   :mote/vx 0 :mote/vy 0 :mote/path [] :mote/paused true :mote/until (+ 1 (or (:t @!run) 0))}])))

(defn put-down!
  "Let go of a carried robot. On the station it has to land on the floor;
  dropped on a wall, it goes back where it was picked up."
  []
  (when-let [{:keys [eid from moved?]} @!carry]
    (reset! !carry nil)
    (when moved?
      (when-let [m (d/entity @(:conn @!run) eid)]
        (when (and (= "home" (or (:canvas @!environments) "home"))
                   (not (station/walkable? (:mote/x m) (:mote/y m))))
          (d/transact! (:conn @!run) [{:db/id eid :mote/x (first from) :mote/y (second from)}]))))
    moved?))

(defn picked-organism
  "The picked robot's organism map as the world has it now, or nil once it
  has gone (fallen through a portal, crowded out)."
  [eid]
  (if (string? eid)
    (battlefield/organism eid)
    (when-let [conn (:conn @!run)]
      (:mote/organism (d/pull @conn [:mote/organism] eid)))))

;; ---------------------------------------------------------------------------
;; Dragging portals

(defonce ^:private !drag (atom nil))

(def grab-slack
  "How far outside a ring still grabs it, as a multiple of the mouth."
  1.3)

(defn- mouth-size
  "The known-good program's portal mouth, in pixels."
  [width height]
  (* 0.045 (min width height)))

(defn grab!
  "Pointer down at x, y (pixels): if it's on a portal's mouth or far side,
  start dragging it and return true."
  [{:keys [x y width height]}]
  (when-let [conn (:conn @!run)]
    (let [r    (* grab-slack (mouth-size width height))
          hits (for [[id px py ox oy] (d/q '[:find ?id ?x ?y ?ox ?oy
                                            :where [?e :portal/id ?id] [?e :portal/x ?x] [?e :portal/y ?y]
                                            [?e :portal/ox ?ox] [?e :portal/oy ?oy]]
                                          @conn)
                     [end cx cy] [[:mouth px py] [:far ox oy]]
                     :let [dist (js/Math.hypot (- x (* width cx)) (- y (* height cy)))]
                     :when (< dist r)]
                 [dist id end])]
      (when-let [[_ id end] (first (sort-by first hits))]
        (reset! !drag {:id id :end end})
        true))))

(defn dragging? [] (some? @!drag))

(defn- clamp01 [v] (max 0.02 (min 0.98 v)))

(defn drag!
  "Pointer moved to x, y (pixels) while dragging: move that end."
  [{:keys [x y width height]}]
  (when-let [{:keys [id end]} @!drag]
    (let [[kx ky] (if (= end :mouth) [:portal/x :portal/y] [:portal/ox :portal/oy])]
      (d/transact! (:conn @!run) [{:portal/id id kx (clamp01 (/ x width)) ky (clamp01 (/ y height))}]))))

(defn drop!
  "Pointer up: stop dragging, and tell the server where the portal is now
  (with the token; otherwise it stays moved here only)."
  [& _]
  (when-let [{:keys [id]} @!drag]
    (reset! !drag nil)
    (let [e (d/entity @(:conn @!run) [:portal/id id])
          changes {:x (:portal/x e) :y (:portal/y e) :ox (:portal/ox e) :oy (:portal/oy e)}]
      (swap! !portals update :portals (fn [ps] (mapv #(if (= id (:id %)) (merge % changes) %) ps)))
      (link! :portal-update id changes))))

(defn clear-error! [id]
  (swap! !ui update :errors dissoc id))

;; ---------------------------------------------------------------------------
;; Reaching out

(def max-compiled 500)

(defn- compile-source
  "Source text (or a form) -> whatever it evaluates to in the program's
  context, cached by its text. Code that doesn't compile is nil."
  [source]
  (let [text (if (string? source) source (pr-str source))
        hit  (get @!compiled text ::none)]
    (if (not= ::none hit)
      hit
      (let [v (try (some-> (:ctx @!run) (sci/eval-string* text))
                   (catch :default _ nil))]
        (when (> (count @!compiled) max-compiled) (reset! !compiled {}))
        (swap! !compiled assoc text v)
        v))))

(defn- read-edn [s]
  (if (string? s)
    (try (cljs.reader/read-string s) (catch :default _ nil))
    s))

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
   'stop-all!    stop-timers!
   'read         read-edn
   'compile      compile-source
   'census       (fn [] @!census)
   'environments (fn [] @!environments)})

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

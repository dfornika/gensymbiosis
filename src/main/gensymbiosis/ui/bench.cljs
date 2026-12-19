(ns gensymbiosis.ui.bench
  "The learning bench: one consortium alone in a dish, for learning how to
  steer cells.

  A ladder of goals (stick together, reach the food, split in two, spin a
  colony, travel as a group) each teaches one lever and unlocks the next.
  Levers are coarse readings of the matrix (gensymbiosis.cells.levers);
  tapping the dish leaves a scent cells drift toward; gauges show what each
  change did (gensymbiosis.cells.gauges).

  The dish keeps its last ten seconds. Rewind pauses it so you can scrub
  back and forth, and resume from any moment. Because the dish draws all
  its random numbers from its own seeded generator and every change you
  made is replayed at the moment you made it, resuming repeats the old run
  exactly, unless you tick \"change the past a little\", which nudges every
  cell a hair's breadth. A ghost of the old run is drawn beside the new one,
  and the divergence gauge shows how far they drift apart."
  (:require [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.levers :as levers]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.ui.cells :as cells]
            [uix.core :as uix :refer [defui $]]))

(def cfg config/bench)

(def start-unlocked #{:rows :cols :drive})

(defn- fresh []
  (let [w (sim/make-world cfg [config/bench-start])]
    {:world    w
     :genome   config/bench-start
     :tuned-at 0.0
     :next-tick 1.0
     :scents   []          ;; [{:x :y :t}]
     :steps    0
     :frames   []          ;; the last ten seconds, oldest first
     :log      []          ;; your changes in that time: {:t :genome} or {:t :scent [x y]}
     :pending  []          ;; changes to replay after a resume
     :mode     :live       ;; or :scrub
     :scrub    0
     :ghost    nil         ;; frames of the run you rewound, still to come
     :noise?   false
     :divergence nil
     :store    (:store-max cfg)
     :undo     nil         ;; {:t :prev :cost} of your last lever change
     :goal     0
     :held     0.0
     :unlocked start-unlocked
     :reading  nil
     :mark     nil         ;; {:t :reading} at your last change
     :settle   nil         ;; {:since :samples :done}
     :readings-at 0.0}))

(defonce !bench (atom nil))
(defn bench [] (or @!bench (reset! !bench (fresh))))

;; ---------------------------------------------------------------------------
;; The timeline

(defn- clock [] (sim/clock (:world (bench))))

(defn- live-scents
  "Scents still in the air at `t`, as [x y strength]."
  [scents t]
  (keep (fn [{:keys [x y] st :t}]
          (let [s (- 1.0 (/ (- t st) (:scent-life cfg)))]
            (when (pos? s) [x y s])))
        scents))

(defn- frame
  "A moment of the timeline: the dish and everything that steers it."
  [b]
  (assoc (select-keys b [:genome :tuned-at :next-tick :scents])
         :t (sim/clock (:world b))
         :snap (sim/snapshot (:world b))))

(defn- apply-input [b {:keys [genome scent t]}]
  (cond-> b
    genome (assoc :genome genome :tuned-at t)
    scent  (update :scents #(->> (conj % {:x (first scent) :y (second scent) :t t})
                                 (take-last (:scents-max cfg))
                                 vec))))

(defn- step-once
  "One step of the dish, with drift and replayed changes. Deterministic:
  everything random comes from the world's own generator."
  [b]
  (let [w  (:world b)
        t  (sim/clock w)
        ;; replay changes from the old run that are due
        [due later] (split-with #(<= (:t %) (+ t 1e-9)) (:pending b))
        b  (reduce apply-input (assoc b :pending (vec later)) due)
        g  (:genome b)]
    (sim/step! w cfg [g] (live-scents (:scents b) t))
    (let [t' (sim/clock w)
          b  (update b :steps inc)
          b  (if (>= t' (:next-tick b))
               (assoc b
                      :genome (sim/drift-genome g (sim/drift-rate cfg (- t' (:tuned-at b))) 1.0
                                                #(sim/rand! w))
                      :next-tick (+ (:next-tick b) 1.0)
                      :scents (filterv #(< (- t' (:t %)) (:scent-life cfg)) (:scents b)))
               b)]
      (if (zero? (mod (:steps b) (:snapshot-every cfg)))
        (let [keep-from (- t' (:history-seconds cfg))]
          (-> b
              (update :frames #(conj (filterv (fn [f] (>= (:t f) keep-from)) %) (frame b)))
              (update :log #(filterv (fn [e] (>= (:t e) keep-from)) %))))
        b))))

(defn- ghost-at
  "The old run's frame for time `t`, dropping the ones already passed."
  [b]
  (let [t (clock)
        g (drop-while #(< (:t %) (- t 1e-9)) (:ghost b))]
    (assoc b :ghost (when (seq g) (vec g)))))

(defn- read-now
  "Gauges, goals and settling, a few times a second of dish time."
  [b]
  (let [w   (:world b)
        t   (sim/clock w)
        r   (gauges/read-dish w cfg)
        dt  (- t (:readings-at b))
        {:keys [goal held unlocked]} b
        g   (get gauges/goals goal)
        ok? (and g ((:test g) r cfg))
        held (if ok? (+ held dt) 0.0)
        done? (and g (>= held (:hold g)))
        ;; settling: after a change, wait for order to hold steady
        st  (:settle b)
        st  (when st
              (if (:done st)
                st
                (let [samples (conj (filterv #(>= (first %) (- t (:settle-hold cfg))) (:samples st))
                                    [t (:order r)])
                      os      (map second samples)
                      steady? (and (>= (- t (:since st)) (:settle-hold cfg))
                                   (<= (- (apply max os) (apply min os)) (* 2 (:settle-band cfg))))]
                  (cond-> (assoc st :samples samples)
                    steady? (assoc :done (max 0.0 (- t (:settle-hold cfg) (:since st))))))))
        ]
    (cond-> (assoc b :reading r :readings-at t :held (if done? 0.0 held) :settle st)
      done? (-> (update :goal inc)
                (assoc :unlocked (into unlocked (:unlocks g)))
                (assoc :just-done [(:name g) t])))))

(defn- compare-ghost
  "When the old run has a frame for this very moment, measure how far the
  new run has drifted from it."
  [b]
  (let [gh (first (:ghost b))
        w  (:world b)]
    (if (and gh (< (js/Math.abs (- (:t gh) (sim/clock w))) 1e-9))
      (assoc b :divergence (gauges/divergence (gauges/occupancy (:snap gh) (:divergence-bins cfg))
                                              (gauges/occupancy w (:divergence-bins cfg))))
      b)))

(defn advance!
  "Run the dish for one animation frame (unless paused to scrub)."
  []
  (let [b (bench)]
    (when (= :live (:mode b))
      (let [b (reduce (fn [b _] (step-once b)) b (range (:steps-per-frame cfg)))
            b (compare-ghost (ghost-at b))
            b (update b :store #(min (:store-max cfg) (+ % (* (:store-regen cfg) (:dt cfg) (:steps-per-frame cfg)))))
            b (if (>= (- (sim/clock (:world b)) (:readings-at b)) 0.25) (read-now b) b)]
        (reset! !bench b)))))

(defn- note-change
  "Remember a change you made: it's logged for replay, it ends any replay
  of the old run, and the gauges mark where they stood."
  [b input]
  (let [t (sim/clock (:world b))
        input (assoc input :t t)]
    (-> b
        (apply-input input)
        (update :log conj input)
        (assoc :pending [])
        (assoc :mark {:t t :reading (:reading b)})
        (assoc :settle {:since t :samples []}))))

(defn pull-lever!
  "Move `lever` to `v`, paying for the size of the change. True if paid."
  [lever v]
  (let [b     (bench)
        g     (:genome b)
        delta (- v (if (= lever [:drive]) (:drive g) (levers/read-lever g lever)))
        cost  (levers/cost cfg delta)
        g'    (if (= lever [:drive])
                (sim/clamp-genome (assoc g :drive v))
                (levers/set-lever g lever v))]
    (when (and (= :live (:mode b)) (>= (:store b) cost))
      (reset! !bench (-> b
                         (note-change {:genome g'})
                         (update :store - cost)
                         (assoc :undo {:t (clock) :prev g :cost cost})))
      true)))

(defn undo! []
  (let [b (bench) {:keys [prev cost t]} (:undo b)]
    (when (and prev (<= (- (clock) t) (:refund-window cfg)))
      (reset! !bench (-> b
                         (note-change {:genome prev})
                         (update :store #(min (:store-max cfg) (+ % cost)))
                         (assoc :undo nil))))))

(defn scent! [[x y]]
  (let [b (bench)]
    (when (= :live (:mode b))
      (reset! !bench (note-change b {:scent [x y]})))))

(defn rewind!
  "Pause and start scrubbing, at the latest frame."
  []
  (swap! !bench (fn [b] (if (seq (:frames b))
                          (assoc b :mode :scrub :scrub (dec (count (:frames b))))
                          b))))

(defn scrub! [i] (swap! !bench assoc :scrub i))

(defn back-to-now! [] (swap! !bench assoc :mode :live))

(defn resume!
  "Carry on from the frame being scrubbed. The changes you made after it
  are replayed at the same moments; with :noise? every cell first moves a
  hair's breadth. The old future becomes the ghost."
  []
  (let [b  (bench)
        i  (:scrub b)
        fs (:frames b)
        f  (nth fs i)
        w  (:world b)]
    (sim/restore! w (:snap f))
    (when (:noise? b)
      (let [xs (:xs w) ys (:ys w) e (:replay-noise cfg)]
        (dotimes [c (sim/live-count w)]
          (aset xs c (+ (aget xs c) (* e (- (* 2 (js/Math.random)) 1))))
          (aset ys c (+ (aget ys c) (* e (- (* 2 (js/Math.random)) 1)))))))
    (reset! !bench (-> b
                       (merge (select-keys f [:genome :tuned-at :next-tick :scents]))
                       (assoc :mode :live
                              :frames (subvec fs 0 (inc i))
                              :ghost (vec (subvec fs (inc i)))
                              ;; a change logged at the frame's own moment came after it
                              :pending (vec (filter #(>= (:t %) (:t f)) (sort-by :t (:log b))))
                              :log (filterv #(< (:t %) (:t f)) (:log b))
                              :divergence 0.0
                              :readings-at (:t f)
                              :steps (* (:snapshot-every cfg) (js/Math.round (/ (:t f) (* (:dt cfg) (:snapshot-every cfg))))))))))

(defn ^:export debug []
  (let [b (bench) r (:reading b)]
    (clj->js {:n (sim/live-count (:world b)) :clock (clock) :goal (:goal b)
              :unlocked (sort (map name (:unlocked b))) :store (:store b)
              :frames (count (:frames b)) :ghost (count (:ghost b)) :divergence (:divergence b)
              :reading (dissoc r :occ)})))

;; ---------------------------------------------------------------------------
;; View

(defn- on-frame [canvas]
  (advance!)
  (let [b (bench)]
    (if (= :scrub (:mode b))
      (let [f (nth (:frames b) (:scrub b))]
        (cells/draw-world! canvas (:snap f) cfg {:scents (live-scents (:scents f) (:t f)) :clear? true}))
      (cells/draw-world! canvas (:world b) cfg
                         {:scents (live-scents (:scents b) (clock))
                          :ghost (:snap (first (:ghost b)))}))))

(defn- controls
  "The parts of the bench that buttons and boxes show, so a press shows at
  once instead of at the next refresh."
  [b]
  (select-keys b [:mode :noise? :scrub :goal :unlocked :undo]))

(defn use-bench
  "The bench, re-read a few times a second, and at once when a control
  changes."
  []
  (let [[b set-b!] (uix/use-state bench)]
    (uix/use-effect
     (fn []
       (let [id (js/setInterval #(set-b! (bench)) 300)]
         (add-watch !bench ::panel (fn [_ _ o n] (when (not= (controls o) (controls n)) (set-b! n))))
         #(do (js/clearInterval id) (remove-watch !bench ::panel))))
     [])
    b))

(defn- fmt [v d] (.toFixed (js/Number (or v 0)) d))
(defn- pct [v] (str (js/Math.round (* 100 (or v 0))) "%"))
(defn- dot [t] ($ :span {:class "cells-dot" :style {:background (nth config/colors t)}}))

(defui goal-ladder [{:keys [b]}]
  (let [i (:goal b)
        g (get gauges/goals i)]
    ($ :section {:class "bench-goals" :data-testid "bench-goals"}
       ($ :ol {:class "bench-ladder"}
          (for [[k {:keys [id name]}] (map-indexed vector gauges/goals)]
            ($ :li {:key (str id) :class (cond (< k i) "done" (= k i) "now" :else "later")}
               (cond (< k i) "✓ " (= k i) "▸ " :else "") name)))
       (if g
         ($ :<>
            ($ :p {:class "bench-hint"} (:hint g))
            ($ :div {:class "cells-bar bench-hold"}
               ($ :span {:style {:width (str (* 100 (min 1 (/ (:held b) (:hold g)))) "%")}})))
         ($ :p {:class "bench-hint"} "All five done. Next round: write your own matrix function.")))))

(def gauge-defs
  [[:clumping "Clumping" pct "share of cells in a colony"]
   [:colonies "Colonies" str "groups of 5 or more"]
   [:speed "Speed" #(fmt (* 100 %) 1) "dish widths per 100 s"]
   [:order "Order" #(fmt % 2) "0 even mist, 1 all in one spot"]
   [:variety "Variety" str "kinds of colony right now"]])

(defui gauges-panel [{:keys [b]}]
  (let [r     (:reading b)
        mark  (:mark b)
        fresh? (and mark (< (- (clock) (:t mark)) 2.5))
        st    (:settle b)]
    ($ :section {:class "bench-gauges" :data-testid "bench-gauges"}
       (for [[k label f meaning] gauge-defs]
         (let [v  (get r k)
               m  (get-in mark [:reading k])
               d  (when (and (number? v) (number? m)) (- v m))]
           ($ :div {:key (name k) :class (str "bench-gauge" (when fresh? " flash"))}
              ($ :span {:class "bench-g-label"} label)
              ($ :b (if (some? v) (f v) "…"))
              (when (and d (> (js/Math.abs d) 1e-3))
                ($ :span {:class (if (pos? d) "up" "down")} (if (pos? d) "▲" "▼")))
              ($ :span {:class "bench-g-means"} meaning))))
       ($ :div {:class "bench-gauge"}
          ($ :span {:class "bench-g-label"} "Settling")
          ($ :b (cond (nil? st) "–" (:done st) (str (fmt (:done st) 1) " s") :else "…"))
          ($ :span {:class "bench-g-means"} "time to hold steady after a change"))
       (when (:divergence b)
         ($ :div {:class "bench-gauge ghosted" :data-testid "bench-divergence"}
            ($ :span {:class "bench-g-label"} "Divergence")
            ($ :b (pct (:divergence b)))
            ($ :span {:class "bench-g-means"} "how far this run has left the ghost"))))))

(defn use-release
  "Calls `on-release` with a range input's value when it's let go."
  [ref on-release]
  (uix/use-effect
   (fn []
     (let [^js el @ref
           f      (fn [e] (on-release (js/parseFloat (.. e -target -value))))]
       (when el (.addEventListener el "change" f))
       #(when el (.removeEventListener el "change" f))))
   [ref on-release]))

(defui lever-slider [{:keys [lever label lo hi value store testid]}]
  (let [[draft set-draft!] (uix/use-state nil)
        ref                (uix/use-ref nil)
        cost               (levers/cost cfg (- (or draft value) value))
        on-release         (uix/use-callback
                            (fn [v] (pull-lever! lever v) (set-draft! nil))
                            [lever])]
    (use-release ref on-release)
    ($ :label {:class "bench-lever"}
       ($ :span {:class "bench-lever-label"} label
          ($ :b " " (fmt (or draft value) 2))
          (when draft ($ :span {:class (if (> cost store) "bad" "muted")} " costs " (fmt cost 1))))
       ($ :input {:ref ref :type "range" :min lo :max hi :step 0.01 :data-testid testid
                  :value (or draft value)
                  :on-change #(set-draft! (js/parseFloat (.. % -target -value)))}))))

(def tabs
  [[:rows "Rows" nil] [:cols "Columns" nil] [:shape "Shape" :stick] [:cells "Cells" :split]])

(defui levers-panel [{:keys [b]}]
  (let [[tab set-tab!] (uix/use-state :rows)
        g        (:genome b)
        unlocked (:unlocked b)
        store    (:store b)
        open?    (fn [t] (case t :rows true :cols true
                               :shape (contains? unlocked :cohesion)
                               :cells (contains? unlocked :cells)))
        slider   (fn [lever label & [lo hi]]
                   ($ lever-slider {:key (pr-str lever) :lever lever :label label
                                    :lo (or lo -1) :hi (or hi 1)
                                    :value (if (= lever [:drive]) (:drive g) (levers/read-lever g lever))
                                    :store store
                                    :testid (str "lever-" (name (first lever)) (when (second lever) (str "-" (second lever))))}))]
    ($ :section {:class "bench-levers" :data-testid "bench-levers"}
       ($ :div {:class "bench-tabs" :role "tablist"}
          (for [[t label need] tabs]
            ($ :button {:key (name t) :role "tab" :aria-selected (= t tab)
                        :class (str "bench-tab" (when (= t tab) " selected"))
                        :disabled (not (open? t))
                        :title (when-not (open? t) (str "Unlocks with " (:name (first (filter #(= need (:id %)) gauges/goals)))))
                        :on-click #(set-tab! t)}
               label (when-not (open? t) " (locked)"))))
       (case (if (open? tab) tab :rows)
         :rows  ($ :<> (for [i (range 3)] (slider [:row i] ($ :span {:key (str "row" i)} (dot i) " likes everyone"))))
         :cols  ($ :<> (for [j (range 3)] (slider [:col j] ($ :span {:key (str "col" j)} "everyone likes " (dot j)))))
         :shape ($ :<>
                   (slider [:cohesion] "Cohesion: own kind over others" -2 2)
                   (slider [:spread] "Spread: everyone keeps apart")
                   (if (contains? unlocked :chase)
                     (slider [:chase] "Chase: each type chases the next")
                     ($ :p {:class "muted"} "Chase unlocks with Reach the food.")))
         :cells ($ :div {:class "bench-cells"}
                   (for [i (range 3) j (range 3)]
                     (slider [:cell i j] ($ :span {:key (str "cell" i j)} (dot i) "→" (dot j)))))
         nil)
       (slider [:drive] "Drive: stay together ↔ chase food" 0 1)
       ($ :div {:class "cells-energy" :data-testid "bench-energy"}
          ($ :span "Energy " ($ :b (js/Math.floor store)) " / " (:store-max cfg))
          ($ :span {:class "cells-bar"} ($ :span {:style {:width (str (* 100 (/ store (:store-max cfg))) "%")}})))
       (when-let [{:keys [t cost]} (:undo b)]
         (when (<= (- (clock) t) (:refund-window cfg))
           ($ :button {:class "quiet" :data-testid "bench-undo" :on-click undo!}
              "Undo last change (refund " (fmt cost 1) ")"))))))

(defui rewind-bar [{:keys [b]}]
  (let [fs (:frames b)]
    (if (= :scrub (:mode b))
      (let [i (:scrub b)
            f (nth fs i nil)
            back (- (:t (peek fs)) (:t f))]
        ($ :section {:class "bench-rewind" :data-testid "bench-rewind"}
           ($ :label {:class "bench-lever"}
              ($ :span "Rewound " ($ :b (fmt back 1) " s") ": drag to scrub")
              ($ :input {:type "range" :min 0 :max (dec (count fs)) :step 1 :value i
                         :data-testid "bench-scrub"
                         :on-change #(scrub! (js/parseInt (.. % -target -value)))}))
           ($ :label {:class "bench-check"}
              ($ :input {:type "checkbox" :checked (:noise? b) :data-testid "bench-noise"
                         :on-change #(swap! !bench update :noise? not)})
              " change the past a little (nudge every cell by "
              (:replay-noise cfg) " of the dish)")
           ($ :div {:class "bench-row"}
              ($ :button {:data-testid "bench-resume" :on-click resume!} "Resume from here")
              ($ :button {:class "quiet" :on-click back-to-now!} "Back to now"))))
      ($ :div {:class "bench-row"}
         ($ :button {:data-testid "bench-rewind-button" :on-click rewind! :disabled (empty? fs)}
            "⟲ Rewind " (fmt (if (seq fs) (- (:t (peek fs)) (:t (first fs))) 0) 0) " s")
         (when (:ghost b) ($ :span {:class "muted"} "Ghost: the run you rewound"))
         ($ :span {:class "spacer"})
         ($ :button {:class "quiet" :on-click #(reset! !bench (fresh))} "New dish")))))

(defui bench-view []
  (let [b (use-bench)]
    ($ :main {:class "cells-view bench-view" :data-testid "bench-view"}
       ($ :div {:class "cells-stage bench-stage"}
          ($ cells/dish-canvas {:on-frame on-frame :on-tap scent!})
          ($ rewind-bar {:b b}))
       ($ :div {:class "cells-panel bench-panel" :data-testid "bench-panel"}
          ($ :div {:class "cells-counts"}
             ($ :span (dot 0) (dot 1) (dot 2) " cells " ($ :b (sim/live-count (:world b))))
             ($ :span {:class "muted"} "tap the dish to leave a scent"))
          (when-let [[d t] (:just-done b)]
            (when (< (- (sim/clock (:world b)) t) 8)
              ($ :p {:class "bench-done" :data-testid "bench-done"} "✓ " d " done. New controls unlocked.")))
          ($ goal-ladder {:b b})
          ($ gauges-panel {:b b})
          ($ levers-panel {:b b})))))

(def mode-key "gensymbiosis-cells-mode")

(defui cells-page
  "The Cells tab: the learning bench, or the two-sided dish from the first
  round. ?mode=versus in the address opens the latter."
  []
  (let [[mode set-mode!] (uix/use-state #(or (#{"bench" "versus"} (.get (js/URLSearchParams. js/location.search) "mode"))
                                              (#{"bench" "versus"} (.getItem js/localStorage mode-key))
                                              "bench"))
        pick (fn [m] (.setItem js/localStorage mode-key m) (set-mode! m))]
    ($ :<>
       ($ :div {:class "cells-modes" :role "tablist"}
          (for [[m label] [["bench" "Bench"] ["versus" "Versus"]]]
            ($ :button {:key m :role "tab" :aria-selected (= m mode)
                        :class (str "bench-tab" (when (= m mode) " selected"))
                        :on-click #(pick m)}
               label)))
       (if (= mode "versus") ($ cells/cells-view) ($ bench-view)))))

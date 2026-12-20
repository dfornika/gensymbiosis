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
  (:require [cljs.reader]
            [clojure.string :as string]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.levers :as levers]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.ui.cells :as cells]
            [uix.core :as uix :refer [defui $]]))

(defonce !dev
  ;; play-testing settings from the dev panel (?dev=1), over the config
  (atom {}))

(defn cfg
  "The bench's settings: config/bench with any dev-panel changes on top."
  []
  (merge config/bench @!dev))

(def start-unlocked #{:rows :cols :drive})

(defn- fresh []
  (let [w (sim/make-world (cfg) [config/bench-start])]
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
     :store    (:store-max (cfg))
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
          (let [s (- 1.0 (/ (- t st) (:scent-life (cfg))))]
            (when (pos? s) [x y s])))
        scents))

(defn- frame
  "A moment of the timeline: the dish and everything that steers it."
  [b]
  (assoc (select-keys b [:genome :tuned-at :next-tick :scents :goal :held :unlocked :history :patch-at])
         :t (sim/clock (:world b))
         :snap (sim/snapshot (:world b))))

(defn- add-now [b [x y ty]]
  (let [c (cfg)]
    (sim/add-cells! (:world b) c [(:genome b)] ty x y (:add-count c) (:add-reach c))
    b))

(defn- turn-now [b [x y ty]]
  (let [c (cfg)]
    (sim/transmute! (:world b) c [(:genome b)] ty x y (:turn-count c) (:turn-reach c))
    b))

(defn- apply-input [b {:keys [genome scent add turn t]}]
  (cond-> b
    genome (assoc :genome genome :tuned-at t)
    scent  (update :scents #(->> (conj % {:x (first scent) :y (second scent) :t t})
                                 (take-last (:scents-max (cfg)))
                                 vec))
    ;; add and transmute change the dish itself, so they replay too
    add    (add-now add)
    turn   (turn-now turn)))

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
    (sim/step! w (cfg) [g] (live-scents (:scents b) t))
    (let [t' (sim/clock w)
          b  (update b :steps inc)
          b  (if (>= t' (:next-tick b))
               (assoc b
                      :genome (sim/drift-genome g (sim/drift-rate (cfg) (- t' (:tuned-at b))) 1.0
                                                #(sim/rand! w))
                      :next-tick (+ (:next-tick b) 1.0)
                      :scents (filterv #(< (- t' (:t %)) (:scent-life (cfg))) (:scents b)))
               b)]
      (if (zero? (mod (:steps b) (:snapshot-every (cfg))))
        (let [keep-from (- t' (:history-seconds (cfg)))]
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

(defn- goal-food!
  "Reaching Stick together plants one big food patch near the cells for
  Reach the food; reaching that lets the patch go back to wandering."
  [b g t]
  (case (:id g)
    :stick (let [w (:world b) [x y] (sim/patch-spot w (cfg))]
             (sim/plant-patch! w (cfg) x y)
             (assoc b :patch-at t))
    :food  (do (sim/release-patch! (:world b) (cfg)) (dissoc b :patch-at))
    b))

(defn- read-now
  "Gauges, goals and settling, a few times a second of dish time."
  [b]
  (let [w   (:world b)
        t   (sim/clock w)
        r   (gauges/read-dish w (cfg))
        dt  (- t (:readings-at b))
        {:keys [goal held unlocked]} b
        g   (get gauges/goals goal)
        ok? (and g ((:test g) r (cfg)))
        held (if ok? (+ held dt) 0.0)
        done? (and g (>= held (* (:hold g) (:goal-hold-scale (cfg)))))
        ;; settling: after a change, wait for order to move away from where
        ;; it was, then to hold steady again
        st  (:settle b)
        st  (when st
              (if (or (:done st) (:none st))
                st
                (let [o       (:order r)
                      base    (or (:base st) o)
                      moved?  (or (:moved st) (> (js/Math.abs (- o base)) (:settle-band (cfg))))
                      samples (if moved?
                                (conj (filterv #(>= (first %) (- t (:settle-hold (cfg)))) (:samples st)) [t o])
                                [])
                      os      (map second samples)
                      steady? (and moved? (seq samples)
                                   (>= (- t (ffirst samples)) (* 0.9 (:settle-hold (cfg))))
                                   (<= (- (apply max os) (apply min os)) (* 2 (:settle-band (cfg)))))]
                  (cond-> (assoc st :base base :moved moved? :samples samples)
                    steady? (assoc :done (max 0.0 (- t (:settle-hold (cfg)) (:since st))))
                    (and (not moved?) (> (- t (:since st)) (:settle-give-up (cfg)))) (assoc :none true)))))
        ;; per-type counts, one sample a second, for the little graph
        hist (if (>= (- t (:history-at b 0.0)) 1.0)
               (vec (take-last (:count-history (cfg)) (conj (:history b []) (:per-type r))))
               (:history b []))]
    (cond-> (assoc b :reading r :readings-at t :held (if done? 0.0 held) :settle st
                   ;; a type that has died out ends the run: pause and offer a way back
                   :mode (if (and (= :live (:mode b)) (some zero? (:per-type r))) :lost (:mode b))
                   :history hist :history-at (if (identical? hist (:history b)) (:history-at b 0.0) t))
      done? (-> (update :goal inc)
                (assoc :unlocked (into unlocked (:unlocks g)))
                (assoc :just-done [(:name g) t])
                (goal-food! g t)))))

(defn- compare-ghost
  "When the old run has a frame for this very moment, measure how far the
  new run has drifted from it."
  [b]
  (let [gh (first (:ghost b))
        w  (:world b)]
    (if (and gh (< (js/Math.abs (- (:t gh) (sim/clock w))) 1e-9))
      (assoc b :divergence (gauges/divergence (gauges/occupancy (:snap gh) (:divergence-bins (cfg)))
                                              (gauges/occupancy w (:divergence-bins (cfg)))))
      b)))

(defn advance!
  "Run the dish for one animation frame (unless paused to scrub)."
  []
  (let [b (bench)]
    (when (= :live (:mode b))
      (let [b (reduce (fn [b _] (step-once b)) b (range (:steps-per-frame (cfg))))
            b (compare-ghost (ghost-at b))
            b (update b :store #(min (:store-max (cfg)) (+ % (* (:store-regen (cfg)) (:dt (cfg)) (:steps-per-frame (cfg))))))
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

(defn read-any
  "A lever's value in genome `g`, the drive dial included."
  [g lever]
  (if (= lever [:drive]) (:drive g) (levers/read-lever g lever)))

(defn moved
  "Genome `g` with each lever in `moves` ({lever value}) set, and what that
  costs: each lever's change priced on its own."
  [g moves]
  (reduce (fn [[g cost] [lever v]]
            [(if (= lever [:drive])
               (sim/clamp-genome (assoc g :drive v))
               (levers/set-lever g lever v))
             (+ cost (levers/cost (cfg) (- v (read-any g lever))))])
          [g 0.0] moves))

(defn pull-levers!
  "Move several levers at once ({lever value}), paying for each change.
  True if paid."
  [moves]
  (let [b       (bench)
        g       (:genome b)
        [g' cost] (moved g moves)]
    (when (and (= :live (:mode b)) (>= (:store b) cost))
      (reset! !bench (-> b
                         (note-change {:genome g'})
                         (update :store - cost)
                         (assoc :undo {:t (clock) :prev g :cost cost})))
      true)))

(defn pull-lever!
  "Move `lever` to `v`, paying for the size of the change. True if paid."
  [lever v]
  (pull-levers! {lever v}))

(defn undo! []
  (let [b (bench) {:keys [prev cost t]} (:undo b)]
    (when (and prev (<= (- (clock) t) (:refund-window (cfg))))
      (reset! !bench (-> b
                         (note-change {:genome prev})
                         (update :store #(min (:store-max (cfg)) (+ % cost)))
                         (assoc :undo nil))))))

(defn scents-ready
  "How many scent drops you can make right now: (:scent-charges cfg), less
  each one dropped in the last (:scent-recharge cfg) seconds of dish time."
  [b]
  (let [now (clock) c (cfg)]
    (max 0 (- (:scent-charges c)
              (count (filter #(and (> % (- now (:scent-recharge c))) (<= % now)) (:scent-uses b)))))))

(defn scent! [[x y]]
  (let [b (bench)]
    (when (and (= :live (:mode b)) (pos? (scents-ready b)))
      (reset! !bench (-> b
                         (note-change {:scent [x y]})
                         (update :scent-uses #(conj (filterv (fn [u] (> u (- (clock) 30))) (or % [])) (clock))))))))

(defn tool-left
  "How many uses of :add or :turn this dish has left."
  [b tool]
  (- (get (cfg) (if (= tool :add) :add-uses :turn-uses)) (get-in b [:tools-used tool] 0)))

(defn arm-tool!
  "Pick a tool for the next tap on the dish: [:add t] or [:turn t], or nil
  to go back to scent."
  [tool]
  (swap! !bench assoc :tool tool))

(defn use-tool!
  "Tap with add or transmute armed: pay, use one up, and go back to scent."
  [[x y]]
  (let [b (bench)
        [tool ty] (:tool b)
        cost (get (cfg) (if (= tool :add) :add-cost :turn-cost))]
    (when (and (= :live (:mode b)) (pos? (tool-left b tool)) (>= (:store b) cost))
      (reset! !bench (-> b
                         (note-change {tool [x y ty]})
                         (update :store - cost)
                         (update-in [:tools-used tool] (fnil inc 0))
                         (assoc :tool nil))))))

(defn tap!
  "A tap on the dish: scent, unless add or transmute is armed."
  [pt]
  (if (:tool (bench)) (use-tool! pt) (scent! pt)))

(defn rewind!
  "Pause and start scrubbing, at the latest frame (or, with `:oldest`, the
  oldest one kept)."
  ([] (rewind! :latest))
  ([which]
   (swap! !bench (fn [b] (if (seq (:frames b))
                           (assoc b :mode :scrub :scrub (if (= which :oldest) 0 (dec (count (:frames b)))))
                           b)))))

(defn new-dish! [] (reset! !bench (fresh)))

(defn kill-type!
  "Dev panel: remove every cell of type `t`, to try losing."
  [t]
  (let [w (:world (bench))
        {:keys [types energy]} w]
    (dotimes [i (sim/live-count w)]
      (when (== t (aget types i)) (aset energy i -1.0)))))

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
      (let [xs (:xs w) ys (:ys w) e (:replay-noise (cfg))]
        (dotimes [c (sim/live-count w)]
          (aset xs c (+ (aget xs c) (* e (- (* 2 (js/Math.random)) 1))))
          (aset ys c (+ (aget ys c) (* e (- (* 2 (js/Math.random)) 1)))))))
    (reset! !bench (-> b
                       ;; goals and the count graph go back in time too
                       (merge (select-keys f [:genome :tuned-at :next-tick :scents :goal :held :unlocked :history :patch-at]))
                       (assoc :mode :live
                              :frames (subvec fs 0 (inc i))
                              :ghost (vec (subvec fs (inc i)))
                              ;; a change logged at the frame's own moment came after it
                              :pending (vec (filter #(>= (:t %) (:t f)) (sort-by :t (:log b))))
                              :log (filterv #(< (:t %) (:t f)) (:log b))
                              :divergence 0.0
                              :settle nil
                              :history-at (:t f)
                              :mark nil
                              :just-done nil
                              :readings-at (:t f)
                              :steps (* (:snapshot-every (cfg)) (js/Math.round (/ (:t f) (* (:dt (cfg)) (:snapshot-every (cfg)))))))))))

(defonce !fps
  ;; frames drawn in the last two seconds, for the screenshot script
  (atom {:frames 0 :since 0 :fps nil}))

(defn ^:export debug []
  (let [b (bench) r (:reading b)]
    (clj->js {:n (sim/live-count (:world b)) :clock (clock) :goal (:goal b)
              :unlocked (sort (map name (:unlocked b))) :store (:store b)
              :frames (count (:frames b)) :ghost (count (:ghost b)) :divergence (:divergence b)
              :mode (name (:mode b)) :fps (:fps @!fps)
              :scents (count (:scents b)) :scents-ready (scents-ready b) :tools-used (:tools-used b)
              :reading (dissoc r :occ)})))

;; ---------------------------------------------------------------------------
;; View

;;
;; Laid out so nothing scrolls on a phone: the dish on top with its
;; readouts in the corners, and under it one group of controls at a time.
;; Turned sideways, the dish sits in the middle with controls on the left
;; and the goal and gauges on the right (room for a game-pad later).

(defonce !preview
  ;; the genome a control would make while it's being dragged, for the
  ;; little matrix on the dish
  (atom nil))

(defn- count-frame! []
  (let [now (js/performance.now)]
    (swap! !fps (fn [{:keys [frames since] :as f}]
                  (if (>= (- now since) 2000)
                    {:frames 0 :since now :fps (when (pos? since) (/ (* 1000 frames) (- now since)))}
                    (update f :frames inc))))))

(defn- on-frame [canvas]
  (count-frame!)
  (advance!)
  (let [b (bench)]
    (if (= :scrub (:mode b))
      (let [f (nth (:frames b) (:scrub b))]
        (cells/draw-world! canvas (:snap f) (cfg) {:scents (live-scents (:scents f) (:t f)) :clear? true}))
      (cells/draw-world! canvas (:world b) (cfg)
                         {:scents (live-scents (:scents b) (clock))
                          :ghost (:snap (first (:ghost b)))
                          :pulse (when-let [p (:patch-at b)] (- (clock) p))}))))

(defn- controls
  "The parts of the bench that buttons and boxes show, so a press shows at
  once instead of at the next refresh."
  [b]
  (select-keys b [:mode :noise? :scrub :goal :unlocked :undo :tool :tools-used :scent-uses]))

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

(defn use-preview []
  (let [[p set-p!] (uix/use-state nil)]
    (uix/use-effect
     (fn []
       (add-watch !preview ::matrix (fn [_ _ _ n] (set-p! n)))
       #(remove-watch !preview ::matrix))
     [])
    p))

(defn- fmt [v d] (.toFixed (js/Number (or v 0)) d))
(defn- pct [v] (str (js/Math.round (* 100 (or v 0))) "%"))
(defn- dot [t] ($ :span {:class "cells-dot" :style {:background (nth config/colors t)}}))

(defn- value-color [v]
  (let [a (min 1 (js/Math.abs v))]
    (if (neg? v)
      (str "rgba(255,80,90," (+ 0.15 (* 0.8 a)) ")")
      (str "rgba(90,230,140," (+ 0.15 (* 0.8 a)) ")"))))

;; --- readouts on the dish ----------------------------------------------------

(defui sparkline [{:keys [values hi color]}]
  (let [w 56 h 16
        n (count values)
        pts (map-indexed (fn [i v] (str (if (> n 1) (* w (/ i (dec n))) 0) ","
                                        (- h (* h (/ v (max 1 hi))))))
                         values)]
    ($ :svg {:width w :height h :class "ov-spark" :aria-hidden true}
       ($ :polyline {:points (string/join " " pts) :fill "none" :stroke color :stroke-width 1.5}))))

(defui count-overlay [{:keys [b]}]
  (let [per  (get-in b [:reading :per-type] [0 0 0])
        hist (:history b)
        hi   (reduce max 1 (mapcat identity hist))]
    ($ :div {:class "ov ov-counts" :data-testid "bench-counts"}
       (for [t (range 3)]
         (let [c (nth per t 0)]
           ($ :div {:key t :class (str "ov-count" (cond (zero? c) " gone" (<= c (:extinct-warn (cfg))) " low"))}
              (dot t) ($ :b c)
              ($ sparkline {:values (map #(nth % t 0) hist) :hi hi :color (nth config/colors t)})))))))

(defui matrix-overlay [{:keys [b]}]
  (let [preview (use-preview)
        g       (:genome b)
        shown   (or preview g)]
    ($ :div {:class (str "ov ov-matrix" (when preview " live")) :data-testid "bench-mini-matrix"
             :aria-label "Your matrix: rows pull toward columns, green pull, red push"}
       (for [i (range 3) j (range 3)]
         (let [v  (get-in shown [:within i j])
               d? (and preview (> (js/Math.abs (- v (get-in g [:within i j]))) 0.005))]
           ($ :span {:key (str i j) :class (str "ov-m" (when d? " changed"))
                     :style {:background (value-color v)}}))))))

(defui warn-overlay [{:keys [b]}]
  (let [per (get-in b [:reading :per-type])
        low (keep-indexed (fn [t c] (when (and c (<= c (:extinct-warn (cfg)))) [t c])) per)]
    (when (seq low)
      ($ :div {:class "ov ov-warn" :role "status" :data-testid "bench-extinction"}
         (for [[t c] low]
           ($ :span {:key t} (dot t) (if (zero? c) " died out" (str " down to " c " cells"))))))))

(defui lost-overlay [{:keys [b]}]
  (let [per  (get-in b [:reading :per-type])
        gone (keep-indexed (fn [t c] (when (zero? c) t)) per)]
    ($ :div {:class "ov ov-lost" :role "alertdialog" :data-testid "bench-lost"}
       ($ :p ($ :b "Lost: ") (for [t gone] ($ :span {:key t} (dot t))) " died out.")
       ($ :p {:class "muted"} "Your consortium needs all three. Go back ten seconds and try something else, or start again.")
       ($ :div {:class "ov-scrub-row"}
          ($ :button {:data-testid "bench-lost-rewind" :on-click #(rewind! :oldest)} "⟲ Rewind 10 s")
          ($ :button {:class "quiet" :data-testid "bench-lost-new" :on-click new-dish!} "New dish")))))

(defui rewind-overlay [{:keys [b]}]
  (let [fs (:frames b)]
    (case (:mode b)
      :lost ($ lost-overlay {:b b})
      :scrub
      (let [i (:scrub b)
            f (nth fs i nil)
            back (- (:t (peek fs)) (:t f))]
        ($ :div {:class "ov ov-scrub" :data-testid "bench-rewind"}
           ($ :label {:class "ov-scrub-row"}
              ($ :span "−" (fmt back 1) " s")
              ($ :input {:type "range" :min 0 :max (dec (count fs)) :step 1 :value i
                         :data-testid "bench-scrub"
                         :on-change #(scrub! (js/parseInt (.. % -target -value)))}))
           ($ :div {:class "ov-scrub-row"}
              ($ :label {:class "bench-check"}
                 ($ :input {:type "checkbox" :checked (:noise? b) :data-testid "bench-noise"
                            :on-change #(swap! !bench update :noise? not)})
                 " change the past a little")
              ($ :button {:data-testid "bench-resume" :on-click resume!} "Resume")
              ($ :button {:class "quiet" :on-click back-to-now!} "Now"))))
      ($ :<>
         ($ :button {:class "ov ov-rewind" :data-testid "bench-rewind-button" :on-click rewind! :disabled (empty? fs)
                     :aria-label "Rewind the last ten seconds"}
            "⟲ " (fmt (if (seq fs) (- (:t (peek fs)) (:t (first fs))) 0) 0) " s")
         (when (:ghost b)
           ($ :div {:class "ov ov-ghost" :data-testid "bench-divergence"}
              "ghost · " (pct (:divergence b)) " apart"))))))

(defui tools-overlay
  "Bottom right of the dish: the scent drops you have ready, and the add
  and transmute tools with their uses left. Pick a tool, then a colour,
  then tap the dish."
  [{:keys [b]}]
  (let [[picking set-picking!] (uix/use-state nil)
        [_ set-tick!] (uix/use-state 0)
        ready  (scents-ready b)
        c      (cfg)
        [armed ty] (:tool b)]
    ;; redraw while charges come back
    (uix/use-effect
     (fn [] (let [id (js/setInterval #(set-tick! inc) 250)] #(js/clearInterval id)))
     [])
    (when (= :live (:mode b))
      ($ :div {:class "ov ov-tools" :data-testid "bench-tools"}
         ($ :span {:class "ov-charges" :data-testid "bench-scent-charges"
                   :title "Scent drops ready; each comes back a couple of seconds after you use it"}
            (for [i (range (:scent-charges c))]
              ($ :span {:key i :class (str "ov-charge" (when (< i ready) " ready"))})))
         (for [[tool label cost-k what] [[:add "+" :add-cost "Add cells"] [:turn "⇄" :turn-cost "Transmute cells"]]]
           (let [left (tool-left b tool)
                 ok?  (and (pos? left) (>= (:store b) (get c cost-k)))]
             ($ :span {:key (name tool) :class "ov-tool-wrap"}
                ($ :button {:class (str "ov-tool" (when (= armed tool) " armed"))
                            :data-testid (str "bench-tool-" (name tool))
                            :disabled (and (not ok?) (not= armed tool))
                            :title (str what ": " left " left, ⚡" (get c cost-k) " each")
                            :on-click #(if (= armed tool)
                                         (do (arm-tool! nil) (set-picking! nil))
                                         (set-picking! (when-not (= picking tool) tool)))}
                   label ($ :small left))
                (when (= picking tool)
                  ($ :span {:class "ov-colours"}
                     (for [t (range 3)]
                       ($ :button {:key t :class "ov-colour" :data-testid (str "bench-tool-" (name tool) "-" t)
                                   :aria-label (str what " " t)
                                   :on-click #(do (arm-tool! [tool t]) (set-picking! nil))}
                          (dot t))))))))
         (when armed
           ($ :span {:class "ov-armed" :data-testid "bench-tool-armed"}
              "tap to " (if (= armed :add) "add " "turn into ") (dot ty)))))))

;; --- controls ----------------------------------------------------------------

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
        cost               (levers/cost (cfg) (- (or draft value) value))
        on-release         (uix/use-callback
                            (fn [v] (pull-lever! lever v) (set-draft! nil) (reset! !preview nil))
                            [lever])]
    (use-release ref on-release)
    ($ :label {:class "bench-lever"}
       ($ :span {:class "bench-lever-label"} label
          ($ :b " " (fmt (or draft value) 2))
          (when draft ($ :span {:class (if (> cost store) "bad" "muted")} " costs " (fmt cost 1))))
       ($ :input {:ref ref :type "range" :min lo :max hi :step 0.01 :data-testid testid
                  :value (or draft value)
                  :on-change (fn [e]
                               (let [v (js/parseFloat (.. e -target -value))]
                                 (set-draft! v)
                                 (reset! !preview (first (moved (:genome (bench)) {lever v})))))}))))

(def lever-names
  "Every lever a pad axis can drive, with its name and range."
  (into [[[:chase] "Chase" -1 1] [[:cohesion] "Cohesion" -1 1] [[:spread] "Spread" -1 1]
         [[:drive] "Drive" 0 1]]
        (concat (for [i (range 3)] [[:self i] (str "Self " (inc i)) -1 1])
                (for [i (range 3)] [[:row i] (str "Row " (inc i)) -1 1])
                (for [j (range 3)] [[:col j] (str "Column " (inc j)) -1 1]))))

(defn- lever-info [lever] (first (filter #(= lever (first %)) lever-names)))

(defn- pad-labels
  "What each end of a pad axis means."
  [lever]
  (case (first lever)
    :chase    ["chase back" "chase"]
    :cohesion ["mingle" "stick"]
    :spread   ["huddle" "spread"]
    :drive    ["stay" "food"]
    ["push" "pull"]))

(defui xy-pad
  "Drag one point to set two levers at once. By default up and down is
  Cohesion (how much each type prefers its own kind, the symmetric part of
  the matrix) and left and right is Chase (each type chasing the next, the
  lopsided part), so moving one leaves the other alone: up is sticking
  together, right is moving. The dev panel can pick other levers."
  [{:keys [b]}]
  (let [g        (:genome b)
        x        (:pad-x (cfg))
        y        (:pad-y (cfg))
        [_ xn xlo xhi] (lever-info x)
        [_ yn ylo yhi] (lever-info y)
        [draft set-draft!] (uix/use-state nil)
        ref      (uix/use-ref nil)
        cur      [(read-any g x) (read-any g y)]
        [px py]  (or draft cur)
        clampv   (fn [v lo hi] (-> v (max lo) (min hi)))
        to-pt    (fn [^js e]
                   (let [r (.getBoundingClientRect @ref)]
                     [(clampv (+ xlo (* (- xhi xlo) (/ (- (.-clientX e) (.-left r)) (.-width r)))) xlo xhi)
                      (clampv (- yhi (* (- yhi ylo) (/ (- (.-clientY e) (.-top r)) (.-height r)))) ylo yhi)]))
        fx       (fn [v] (str (* 100 (/ (- v xlo) (- xhi xlo))) "%"))
        fy       (fn [v] (str (* 100 (/ (- yhi v) (- yhi ylo))) "%"))
        [_ cost] (moved g {x px y py})
        [xl xr]  (pad-labels x)
        [yb yt]  (pad-labels y)]
    ($ :div {:class "bench-pad-box"}
       ($ :div {:ref ref :class "bench-pad" :data-testid "bench-pad"
                :on-pointer-down (fn [^js e]
                                   (.setPointerCapture (.-currentTarget e) (.-pointerId e))
                                   (let [p (to-pt e)]
                                     (set-draft! p)
                                     (reset! !preview (first (moved (:genome (bench)) {x (first p) y (second p)})))))
                :on-pointer-move (fn [^js e]
                                   (when draft
                                     (let [p (to-pt e)]
                                       (set-draft! p)
                                       (reset! !preview (first (moved (:genome (bench)) {x (first p) y (second p)}))))))
                :on-pointer-up (fn [^js e]
                                 (let [[nx ny] (to-pt e)]
                                   (pull-levers! {x nx y ny})
                                   (set-draft! nil)
                                   (reset! !preview nil)))}
          ($ :span {:class "bench-pad-axis h"})
          ($ :span {:class "bench-pad-axis v"})
          ($ :span {:class "bench-pad-label top"} yt)
          ($ :span {:class "bench-pad-label bottom"} yb)
          ($ :span {:class "bench-pad-label left"} xl)
          ($ :span {:class "bench-pad-label right"} xr)
          ($ :span {:class "bench-pad-now" :style {:left (fx (first cur)) :top (fy (second cur))}})
          ($ :span {:class (str "bench-pad-dot" (when draft " dragging"))
                    :style {:left (fx px) :top (fy py)}}))
       ($ :p {:class "muted bench-pad-note"}
          "Up: " (string/lower-case yn) " " ($ :b (fmt py 2)) " · Right: " (string/lower-case xn) " " ($ :b (fmt px 2))
          (when draft ($ :span {:class (if (> cost (:store b)) "bad" "")} " · costs " (fmt cost 1)))))))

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
    ($ :div {:class "bench-gauges" :data-testid "bench-gauges"}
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
          ($ :b (cond (nil? st) "–" (:done st) (str (fmt (:done st) 1) " s") (:none st) "no change" :else "…"))
          ($ :span {:class "bench-g-means"} "time to hold steady after a change"))
       (when (:divergence b)
         ($ :div {:class "bench-gauge ghosted"}
            ($ :span {:class "bench-g-label"} "Divergence")
            ($ :b (pct (:divergence b)))
            ($ :span {:class "bench-g-means"} "how far this run has left the ghost"))))))

(defui goal-panel [{:keys [b]}]
  (let [i (:goal b)
        g (get gauges/goals i)]
    ($ :div {:class "bench-goals" :data-testid "bench-goals"}
       ($ :ol {:class "bench-ladder"}
          (for [[k {:keys [id name]}] (map-indexed vector gauges/goals)]
            ($ :li {:key (str id) :class (cond (< k i) "done" (= k i) "now" :else "later")}
               (cond (< k i) "✓ " (= k i) "▸ " :else "") name)))
       ($ :p {:class "bench-hint"} (if g (:hint g) "All five done. Next round: more ways to steer."))
       ($ :p {:class "muted bench-hint"} "Tap the dish to leave a scent.")
       ($ :div {:class "bench-row"}
          ($ :button {:class "quiet" :on-click new-dish!} "New dish")))))

(defn dev?
  "Whether the address asks for the dev panel (?dev=1)."
  []
  (= "1" (.get (js/URLSearchParams. js/location.search) "dev")))

(def tab-defs
  ;; [id label open?-fn where]: :both shows in portrait and landscape,
  ;; :portrait only upright (sideways has the goal and gauges on the right)
  [[:matrix "Matrix" (constantly true) :both]
   [:drive "Drive" (constantly true) :both]
   [:shape "Shape" #(contains? % :cohesion) :both]
   [:gauges "Gauges" (constantly true) :portrait]
   [:dev "Dev" (constantly true) :dev]])

(defn- unlock-note [t]
  (case t
    :shape "Shape unlocks with Stick together."
    nil))

(defui dev-panel
  "Play-testing settings, over the config. Changes to starting cells and
  the dish apply to the next New dish; the rest at once."
  [_]
  (let [d       (cfg)
        [_ set-tick!] (uix/use-state 0)
        set-dev! (fn [k v] (swap! !dev assoc k v) (set-tick! inc))
        num     (fn [k label lo hi step]
                  ($ :label {:key (name k) :class "bench-lever"}
                     ($ :span {:class "bench-lever-label"} label " " ($ :b (str (get d k))))
                     ($ :input {:type "range" :min lo :max hi :step step :value (get d k)
                                :data-testid (str "dev-" (name k))
                                :on-change #(set-dev! k (js/parseFloat (.. % -target -value)))})))
        pick    (fn [k label]
                  ($ :label {:key (name k) :class "bench-dev-pick"}
                     label " "
                     ($ :select {:value (pr-str (get d k)) :data-testid (str "dev-" (name k))
                                 :on-change #(set-dev! k (cljs.reader/read-string (.. % -target -value)))}
                        (for [[lever n] lever-names]
                          ($ :option {:key n :value (pr-str lever)} n)))))]
    ($ :div {:class "bench-dev" :data-testid "bench-dev"}
       ($ :p {:class "muted"} "Play-testing settings. Starting cells apply on New dish.")
       (num :start-per-side "Starting cells" 30 420 10)
       (num :store-max "Energy store" 10 500 10)
       (num :store-regen "Energy per second" 0 10 0.25)
       (num :scent-pull "Scent pull" 0 3 0.1)
       (num :scent-sense "Scent reach" 0.05 0.6 0.01)
       (num :food-regen "Food per second" 0 120 5)
       (num :drift-max "Drift when untended" 0 0.1 0.002)
       (num :goal-hold-scale "Goal hold (× seconds)" 0.25 3 0.25)
       (num :scent-charges "Scent drops at once" 1 10 1)
       (num :scent-recharge "Scent recharge (s)" 0.5 10 0.5)
       (num :add-uses "Add uses per dish" 0 20 1)
       (num :add-cost "Add cost ⚡" 0 50 1)
       (num :add-count "Cells per add" 1 30 1)
       (num :turn-uses "Transmute uses per dish" 0 20 1)
       (num :turn-cost "Transmute cost ⚡" 0 50 1)
       (num :turn-count "Cells per transmute" 1 30 1)
       (num :metabolism "Burn per second (die-off)" 0 0.5 0.01)
       (num :lonely-cost "Extra burn when alone" 0 2 0.05)
       (pick :pad-x "Pad left–right:")
       (pick :pad-y "Pad up–down:")
       ($ :div {:class "bench-row"}
          ($ :button {:class "quiet" :on-click #(do (reset! !dev {}) (set-tick! inc))} "Reset")
          ($ :button {:class "quiet" :on-click new-dish!} "New dish")
          (for [t (range 3)]
            ($ :button {:key t :class "quiet" :data-testid (str "dev-kill-" t) :on-click #(kill-type! t)}
               "Kill " (dot t)))))))

(defui control-strip [{:keys [b]}]
  (let [[tab set-tab!] (uix/use-state :matrix)
        [part set-part!] (uix/use-state :row)
        [goals? set-goals!] (uix/use-state false)
        unlocked (:unlocked b)
        store    (:store b)
        g        (:genome b)
        shown    (filterv #(or (not= :dev (nth % 3)) (dev?)) tab-defs)
        open?    (fn [t] ((nth (first (filter #(= t (first %)) tab-defs)) 2) unlocked))
        order    (mapv first shown)
        swipe    (uix/use-ref nil)
        go       (fn [d] (let [i (.indexOf order tab)
                               j (-> (+ i d) (max 0) (min (dec (count order))))]
                           (set-tab! (nth order j))))
        slider   (fn [lever label & [lo hi]]
                   ($ lever-slider {:key (pr-str lever) :lever lever :label label
                                    :lo (or lo -1) :hi (or hi 1)
                                    :value (read-any g lever) :store store
                                    :testid (str "lever-" (name (first lever)) (when (second lever) (str "-" (second lever))))}))
        parts    (cond-> [[:row "Rows"] [:col "Columns"] [:self "Self"]]
                   ;; one slider per square was too much for players
                   (and (dev?) (contains? unlocked :cells)) (conj [:cell "Squares"]))]
    ($ :section {:class "bench-strip" :data-testid "bench-levers"}
       ($ :div {:class "bench-strip-head"}
          (let [i (:goal b) gl (get gauges/goals i)]
            ($ :span {:class "bench-goal-line"}
               ($ :button {:class (str "bench-done-count" (when (pos? i) " some"))
                           :data-testid "bench-goals-done" :aria-expanded goals?
                           :title "Goals done; tap for the list"
                           :on-click #(set-goals! not)}
                  "✓ " i)
               (if gl ($ :b {:title (:hint gl)} (:name gl)) "all goals done")
               (when gl ($ :span {:class "cells-bar bench-hold"}
                            ($ :span {:style {:width (str (* 100 (min 1 (/ (:held b) (* (:hold gl) (:goal-hold-scale (cfg)))))) "%")}})))))
          ($ :span {:class "bench-energy" :data-testid "bench-energy" :title "Energy for changes; refills over time"}
             "⚡" ($ :b (js/Math.floor store)))
          ;; Undo always takes its space, hidden when there's nothing to
          ;; undo, so nothing else moves when it appears
          (let [{:keys [t cost]} (:undo b)
                live? (and t (<= (- (clock) t) (:refund-window (cfg))))]
            ($ :button {:class (str "quiet bench-undo" (when-not live? " idle"))
                        :data-testid (if live? "bench-undo" "bench-undo-idle")
                        :disabled (not live?) :aria-hidden (not live?) :tab-index (if live? 0 -1)
                        :on-click undo!}
               "Undo +" (fmt (if live? cost 0) 1))))
       (if-let [[d t] (and (:just-done b) (< (- (clock) (second (:just-done b))) 8) (:just-done b))]
         ($ :p {:class "bench-done" :data-testid "bench-done"} "✓ " d " done."
            (when (some #(not= :cells %) (:unlocks (first (filter (fn [g] (= d (:name g))) gauges/goals))))
              " New controls unlocked."))
         ($ :p {:class "bench-goal-short" :data-testid "bench-goal-short"}
            (if-let [gl (get gauges/goals (:goal b))] (:short gl) "Next round: more ways to steer.")))
       (when goals?
         ($ :div {:class "bench-goals-pop" :data-testid "bench-goals-pop"}
            ($ goal-panel {:b b})))
       ($ :div {:class "bench-tabs" :role "tablist"}
          (for [[t label _ where] shown]
            ($ :button {:key (name t) :role "tab" :aria-selected (= t tab)
                        :class (str "bench-tab" (when (= t tab) " selected") (when (= where :portrait) " portrait-only")
                                    (when-not (open? t) " locked"))
                        :data-testid (str "tab-" (name t))
                        :on-click #(set-tab! t)}
               label)))
       ($ :div {:class "bench-tab-body"
                :on-pointer-down (fn [^js e] (reset! swipe [(.-clientX e) (.-clientY e)]))
                :on-pointer-up (fn [^js e]
                                 (when-let [[x0 y0] @swipe]
                                   (let [dx (- (.-clientX e) x0) dy (- (.-clientY e) y0)]
                                     ;; a sideways swipe that didn't start on a slider
                                     (when (and (> (js/Math.abs dx) 60) (< (js/Math.abs dy) 40)
                                                (not (#{"INPUT" "SELECT"} (.. e -target -tagName)))
                                                (not (.closest (.-target e) ".bench-pad")))
                                       (go (if (neg? dx) 1 -1)))))
                                 (reset! swipe nil))}
          (if-not (open? tab)
            ($ :p {:class "muted"} (unlock-note tab))
            (case tab
              :matrix ($ :<>
                         ($ :div {:class "bench-switch" :role "radiogroup" :aria-label "Which part of the matrix"}
                            (for [[k label] parts]
                              ($ :button {:key (name k) :role "radio" :aria-checked (= k part)
                                          :class (str "bench-switch-opt" (when (= k part) " on"))
                                          :data-testid (str "part-" (name k))
                                          :on-click #(set-part! k)}
                                 label)))
                         (case part
                           :col  ($ :<> (for [j (range 3)] (slider [:col j] ($ :span {:key (str "col" j)} "everyone likes " (dot j)))))
                           :self ($ :<> (for [i (range 3)] (slider [:self i] ($ :span {:key (str "self" i)} (dot i) " likes itself"))))
                           :cell ($ :div {:class "bench-cells"}
                                    (for [i (range 3) j (range 3)]
                                      (slider [:cell i j] ($ :span {:key (str "cell" i j)} (dot i) "→" (dot j)))))
                           ($ :<> (for [i (range 3)] (slider [:row i] ($ :span {:key (str "row" i)} (dot i) " likes everyone"))))))
              :drive  ($ :<> (slider [:drive] "Drive: stay together ↔ chase food" 0 1)
                         ($ :p {:class "muted"} "Or tap the dish to leave a scent where you want them."))
              :shape  ($ :<>
                         (if (contains? unlocked :chase)
                           ($ xy-pad {:b b})
                           (slider [:cohesion] "Cohesion: own kind over others" -2 2))
                         (slider [:spread] "Spread: everyone keeps apart")
                         (when-not (contains? unlocked :chase)
                           ($ :p {:class "muted"} "With Reach the food, this becomes a pad: cohesion and chase in one drag.")))
              :gauges ($ gauges-panel {:b b})
              :dev    ($ dev-panel {})
              nil))))))

(def goal-gauges
  "For each goal, the reading it's judged on: [label value-fn target-fn
  format]. Shown first, highlighted, in the row under the dish."
  {:stick  ["order" :order #(:stick-order %) #(fmt % 2)]
   :food   ["on food" :at-food #(:food-share %) pct]
   :split  ["big colonies" :split (constantly 2) str]
   :spin   ["turning" :turn #(:turn-speed %) #(fmt (* 100 %) 1)]
   :travel ["colony speed" :drift #(:travel-speed %) #(fmt (* 100 %) 1)]})

(defui mini-gauges
  "A thin row of readings that's always in view: the current goal's own
  reading against its target, then colonies, speed and order, each with
  which way it moved since your last change."
  [{:keys [b]}]
  (let [r     (:reading b)
        mark  (:mark b)
        g     (get gauges/goals (:goal b))
        [gl gk gt gf] (when g (goal-gauges (:id g)))
        arrow (fn [k]
                (let [v (get r k) m (get-in mark [:reading k])]
                  (when (and (number? v) (number? m) (> (js/Math.abs (- v m)) 1e-3))
                    ($ :span {:class (if (> v m) "up" "down")} (if (> v m) "▲" "▼")))))]
    ($ :div {:class "bench-mini" :data-testid "bench-mini-gauges"}
       (when gk
         (let [v (get r gk) t (gt (cfg))]
           ($ :span {:class (str "bench-mini-g goal" (when (and (number? v) (>= v t)) " met"))
                     :title (str (:name g) ": needs " (gf t))}
              gl " " ($ :b (if (number? v) (gf v) "…")) ($ :span {:class "muted"} "/" (gf t)) (arrow gk))))
       (for [[k label f] [[:colonies "colonies" str] [:speed "speed" #(fmt (* 100 %) 1)] [:order "order" #(fmt % 2)]]
             :when (not= k gk)]
         ($ :span {:key (name k) :class "bench-mini-g"}
            label " " ($ :b (let [v (get r k)] (if (some? v) (f v) "…"))) (arrow k))))))

(defn- use-fit
  "Size the bench to the part of the window you can actually see (on a
  phone that's less than 100vh when the browser's bars are showing)."
  [ref]
  (uix/use-effect
   (fn []
     (let [^js el @ref
           vv     js/window.visualViewport
           fit    (fn []
                    (when el
                      (let [top (.-top (.getBoundingClientRect el))
                            h   (- (if vv (.-height vv) js/window.innerHeight) (max 0 top))]
                        (.setProperty (.-style el) "--bench-h" (str (js/Math.floor h) "px")))))
           ;; upright, the dish fills what the fixed-height strip leaves:
           ;; the largest square that fits .bench-center above the gauge row
           size!  (fn []
                    (when-let [^js c (and el (.querySelector el ".bench-center"))]
                      (let [^js mini (.querySelector c ".bench-mini")
                            room     (- (.-clientHeight c) (if mini (+ (.-offsetHeight mini) 6) 0))
                            d        (js/Math.floor (max 120 (min (.-clientWidth c) room)))]
                        (.setProperty (.-style el) "--dish" (str d "px")))))
           ro     (when (and el (exists? js/ResizeObserver))
                    (js/ResizeObserver. (fn [_] (size!))))]
       (fit)
       (size!)
       (when-let [^js c (and ro (.querySelector el ".bench-center"))] (.observe ro c))
       (.addEventListener js/window "resize" fit)
       (when vv (.addEventListener vv "resize" fit))
       #(do (.removeEventListener js/window "resize" fit)
            (when vv (.removeEventListener vv "resize" fit))
            (when ro (.disconnect ro)))))
   [ref]))

(defui bench-view []
  (let [b   (use-bench)
        ref (uix/use-ref nil)]
    (use-fit ref)
    ($ :main {:ref ref :class "bench-view" :data-testid "bench-view"}
       ($ :div {:class "bench-center"}
          ($ :div {:class "bench-dish"}
             ($ cells/dish-canvas {:on-frame on-frame :on-tap tap!})
             ($ count-overlay {:b b})
             ($ matrix-overlay {:b b})
             ($ warn-overlay {:b b})
             ($ rewind-overlay {:b b})
             ($ tools-overlay {:b b}))
          ($ mini-gauges {:b b}))
       ($ control-strip {:b b})
       ($ :aside {:class "bench-side" :data-testid "bench-side"}
          ($ goal-panel {:b b})
          ($ gauges-panel {:b b})))))

(def mode-key "gensymbiosis-cells-mode")

(defui cells-page
  "The Cells tab: the learning bench, or the two-sided dish from the first
  round. ?mode=versus in the address opens the latter."
  []
  (let [[mode set-mode!] (uix/use-state #(or (#{"bench" "versus"} (.get (js/URLSearchParams. js/location.search) "mode"))
                                              (#{"bench" "versus"} (.getItem js/localStorage mode-key))
                                              "bench"))
        pick (fn [m] (.setItem js/localStorage mode-key m) (set-mode! m))]
    ($ :div {:class "cells-page"}
       ($ :div {:class "cells-modes" :role "tablist"}
          (for [[m label] [["bench" "Bench"] ["versus" "Versus"]]]
            ($ :button {:key m :role "tab" :aria-selected (= m mode)
                        :class (str "cells-mode" (when (= m mode) " selected"))
                        :on-click #(pick m)}
               label)))
       (if (= mode "versus") ($ cells/cells-view) ($ bench-view)))))

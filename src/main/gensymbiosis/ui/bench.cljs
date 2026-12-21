(ns gensymbiosis.ui.bench
  "The learning bench: one consortium alone in a dish, for learning how to
  steer cells.

  A ladder of goals (stick together, reach the food, split in two, spin a
  colony, travel as a group) each teaches one lever and unlocks the next.
  Levers are coarse readings of the matrix (gensymbiosis.cells.levers);
  tapping the dish leaves a scent cells drift toward; gauges show what each
  change did (gensymbiosis.cells.gauges). The Moves tab, open first, has
  four controls with one visible job each (Gather, Settle, Kick and Tilt;
  see gensymbiosis.cells.bench), which reach every cell at once.

  The dish keeps its last ten seconds. Rewind pauses it so you can scrub
  back and forth, and resume from any moment. Because the dish draws all
  its random numbers from its own seeded generator and every change you
  made is replayed at the moment you made it, resuming repeats the old run
  exactly, unless you tick \"change the past a little\", which nudges every
  cell a hair's breadth. A ghost of the old run is drawn beside the new one,
  and the divergence gauge shows how far they drift apart."
  (:require [cljs.reader]
            [clojure.string :as string]
            [gensymbiosis.cells.bench :as rules]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.levers :as levers]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.ui.cells :as cells]
            [gensymbiosis.ui.cells-watch :as watch]
            [uix.core :as uix :refer [defui $]]))

(defonce !dev
  ;; play-testing settings from the dev panel (?dev=1), over the config
  (atom {}))

(defn cfg
  "The bench's settings: config/bench with any dev-panel changes on top."
  []
  (merge config/bench @!dev))

;; The bench's rules are shared with the server (gensymbiosis.cells.bench);
;; here they run on the one bench the page shows.

(def start-unlocked rules/start-unlocked)

(defonce !bench (atom nil))
(defn bench [] (or @!bench (reset! !bench (rules/fresh (cfg)))))

(defn- clock [] (rules/clock (bench)))

(defn- live-scents [scents t] (rules/live-scents (cfg) scents t))

(defn advance!
  "Run the dish for one animation frame (unless paused to scrub)."
  []
  (let [b (bench)]
    (when (= :live (:mode b))
      (reset! !bench (rules/advance (cfg) b)))))

(defn- put!
  "Keep the bench a move made, if it was allowed. True if it was."
  [b]
  (when b (reset! !bench b) true))

(defn read-any [g lever] (rules/read-any g lever))

(defn moved [g moves] (rules/moved (cfg) g moves))

(defn pull-levers!
  "Move several levers at once ({lever value}), paying for each change.
  True if paid."
  [moves]
  (put! (rules/pull-levers (cfg) (bench) moves)))

(defn pull-lever!
  "Move `lever` to `v`, paying for the size of the change. True if paid."
  [lever v]
  (pull-levers! {lever v}))

(defn undo! [] (put! (rules/undo (cfg) (bench))))

(defn move!
  "Make one of the four moves ([:gather], [:settle], [:tilt v] or [:kick];
  see gensymbiosis.cells.bench). True if paid."
  [m]
  (put! (rules/make-move (cfg) (bench) m)))

(defn scents-ready [b] (rules/scents-ready (cfg) b))

(defn scent! [pt] (put! (rules/scent (cfg) (bench) pt)))

(defn tool-left [b tool] (rules/tool-left (cfg) b tool))

(defn arm-tool!
  "Pick a tool for the next tap on the dish: [:add t] or [:turn t], or nil
  to go back to scent."
  [tool]
  (swap! !bench assoc :tool tool))

(defn use-tool!
  "Tap with add or transmute armed: pay, use one up, and go back to scent."
  [pt]
  (put! (rules/use-tool (cfg) (bench) pt)))

(defn tap!
  "A tap on the dish: scent, unless add or transmute is armed."
  [pt]
  (if (:tool (bench)) (use-tool! pt) (scent! pt)))

(defn rewind!
  "Pause and start scrubbing, at the latest frame (or, with `:oldest`, the
  oldest one kept)."
  ([] (rewind! :latest))
  ([which] (swap! !bench rules/rewind which)))

(defn new-dish! [] (reset! !bench (rules/fresh (cfg))))

(defn kill-type!
  "Dev panel: remove every cell of type `t`, to try losing."
  [t]
  (rules/kill-type! (bench) t))

(defn scrub! [i] (swap! !bench assoc :scrub i))

(defn back-to-now! [] (swap! !bench assoc :mode :live))

(defn resume!
  "Carry on from the frame being scrubbed (see gensymbiosis.cells.bench)."
  []
  (reset! !bench (rules/resume (cfg) (bench))))

(defonce !fps
  ;; frames drawn in the last two seconds, for the screenshot script
  (atom {:frames 0 :since 0 :fps nil}))

(defn ^:export debug []
  (let [b (bench) r (:reading b)]
    (clj->js {:n (sim/live-count (:world b)) :clock (clock) :goal (:goal b)
              :unlocked (sort (map name (:unlocked b))) :store (:store b)
              :frames (count (:frames b)) :ghost (count (:ghost b)) :divergence (:divergence b)
              :mode (name (:mode b)) :fps (:fps @!fps)
              :chase (levers/read-lever (:genome b) [:chase]) :kicking (rules/kicking b)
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
                               ;; only while dragging (see tilt-slider)
                               (when (= "input" (.. e -nativeEvent -type))
                                 (let [v (js/parseFloat (.. e -target -value))]
                                   (set-draft! v)
                                   (reset! !preview (first (moved (:genome (bench)) {lever v}))))))}))))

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

(def move-defs
  [[:gather "Gather" "each colour clumps with its own"]
   [:settle "Settle" "everything comes to rest"]
   [:kick "Kick" "scatter, and let them re-form"]])

(defui tilt-slider
  "Tilt: the lopsided part of the matrix (the chase lever), set on release."
  [{:keys [b]}]
  (let [[draft set-draft!] (uix/use-state nil)
        ref        (uix/use-ref nil)
        value      (levers/read-lever (:genome b) [:chase])
        v          (or draft value)
        cost       (rules/move-cost (cfg) b [:tilt v])
        on-release (uix/use-callback
                    (fn [v] (move! [:tilt v]) (set-draft! nil) (reset! !preview nil))
                    [])]
    (use-release ref on-release)
    ($ :label {:class "bench-lever bench-tilt"}
       ($ :span {:class "bench-lever-label"} "Tilt " ($ :b (fmt v 2))
          ($ :span {:class "muted"} " spin and swim")
          (when draft ($ :span {:class (if (> cost (:store b)) "bad" "muted")} " costs " (fmt cost 1))))
       ($ :span {:class "bench-tilt-row"}
          ($ :span {:class "muted"} "◀")
          ($ :input {:ref ref :type "range" :min -1 :max 1 :step 0.01 :data-testid "move-tilt"
                     :value v
                     :on-change (fn [e]
                                  ;; only while dragging: React passes on the
                                  ;; release too, which would leave a draft
                                  ;; behind when the matrix's limits stop the
                                  ;; tilt short of where it was let go
                                  (when (= "input" (.. e -nativeEvent -type))
                                    (let [v (js/parseFloat (.. e -target -value))]
                                      (set-draft! v)
                                      (reset! !preview (levers/set-lever (:genome (bench)) [:chase] v)))))})
          ($ :span {:class "muted"} "▶")))))

(defui moves-panel
  "The four moves: fewer controls, each with one job you can see, and each
  reaching every cell at once."
  [{:keys [b]}]
  (let [live? (= :live (:mode b))
        kick  (rules/kicking b)]
    ($ :<>
       ($ :div {:class "bench-moves"}
          (for [[k label means] move-defs]
            (let [cost (rules/move-cost (cfg) b [k])]
              ($ :button {:key (name k) :class (str "bench-move" (when (and (= k :kick) kick) " on"))
                          :data-testid (str "move-" (name k))
                          :disabled (or (not live?) (> cost (:store b)))
                          :on-click #(move! [k])}
                 ($ :b label)
                 ($ :span {:class "bench-move-means"} means)
                 ($ :span {:class "bench-move-cost"} "⚡" (fmt cost 1))))))
       ($ tilt-slider {:b b}))))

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
       ;; always there, so the gauges below stay put as hints come and go
       ($ :p {:class "bench-not-yet"} (or (gauges/not-yet g (:reading b) (cfg)) ""))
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
  [[:moves "Moves" (constantly true) :both]
   [:matrix "Matrix" (constantly true) :both]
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
  (let [[tab set-tab!] (uix/use-state :moves)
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
       ;; a slot of fixed height, so the controls below don't jump when a
       ;; hint comes, goes or changes length; a long hint is cut to two
       ;; lines, and tapping it opens the goal list, which has it whole
       ($ :div {:class "bench-status"}
          (if-let [[d t] (and (:just-done b) (< (- (clock) (second (:just-done b))) 8) (:just-done b))]
            ($ :p {:class "bench-done" :data-testid "bench-done"} "✓ " d " done."
               (when (some #(not= :cells %) (:unlocks (first (filter (fn [g] (= d (:name g))) gauges/goals))))
                 " New controls unlocked."))
            (let [gl (get gauges/goals (:goal b))]
              ($ :<>
                 ($ :p {:class "bench-goal-short" :data-testid "bench-goal-short"}
                    (if gl (:short gl) "Next round: more ways to steer."))
                 (when-let [n (gauges/not-yet gl (:reading b) (cfg))]
                   ($ :p {:class "bench-not-yet" :data-testid "bench-not-yet" :title n
                          :on-click #(set-goals! true)}
                      n))))))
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
              :moves  ($ moves-panel {:b b})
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
  "The Cells tab: the learning bench, the two-sided dish from the first
  round, or watching the dishes agents play on the server
  (gensymbiosis.ui.cells-watch). ?mode=versus or ?mode=watch in the
  address opens one of the latter."
  []
  (let [[mode set-mode!] (uix/use-state #(or (#{"bench" "versus" "watch"} (.get (js/URLSearchParams. js/location.search) "mode"))
                                             (#{"bench" "versus" "watch"} (.getItem js/localStorage mode-key))
                                             "bench"))
        pick (fn [m] (.setItem js/localStorage mode-key m) (set-mode! m))]
    ($ :div {:class "cells-page"}
       ($ :div {:class "cells-modes" :role "tablist"}
          (for [[m label] [["bench" "Bench"] ["versus" "Versus"] ["watch" "Watch"]]]
            ($ :button {:key m :role "tab" :aria-selected (= m mode)
                        :class (str "cells-mode" (when (= m mode) " selected"))
                        :on-click #(pick m)}
               label)))
       (case mode
         "versus" ($ cells/cells-view)
         "watch"  ($ watch/watch-view)
         ($ bench-view)))))

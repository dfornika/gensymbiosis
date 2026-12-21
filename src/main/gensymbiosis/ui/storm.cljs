(ns gensymbiosis.ui.storm
  "Storm: fly a small ship through the cells (gensymbiosis.cells.storm).

  Touch: put a thumb down anywhere on the stage and drag. A short drag
  points the ship, a longer one drives it, and it fires while the thumb is
  down. The same works with a mouse. Keys: left and right (or A and D)
  turn, up (or W) thrusts, space fires, and P pauses.

  The game steps at its own fixed rate; what's drawn is carried forward by
  the bit of time left over, so it moves smoothly at any frame rate."
  (:require [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm]
            [gensymbiosis.ui.cells :as cells]
            [uix.core :as uix :refer [defui $]]))

(def cfg storm/cfg)

(def best-key "gensymbiosis-storm-best")

(defn- best
  "The best score so far on this browser, 0 if there's none."
  []
  (js/Number (or (.getItem js/localStorage best-key) 0)))

(defonce !game (atom nil))
(defn- game [] (or @!game (reset! !game (storm/fresh cfg))))

(defonce !paused? (atom false))

;; ---------------------------------------------------------------------------
;; Input

(defonce !keys (atom #{}))
(defonce !stick
  ;; nil, or where the thumb went down and where it is now, in CSS pixels
  ;; relative to the stage: {:id :x0 :y0 :x :y}
  (atom nil))

;; pixels of drag before the ship turns to it, before it thrusts, and for
;; full thrust
(def stick-point 10)
(def stick-push 28)
(def stick-full 75)

(defn stick-input
  "What a thumb dragged dx, dy pixels asks of the ship."
  [dx dy]
  (let [d (js/Math.sqrt (+ (* dx dx) (* dy dy)))]
    {:fire?  true
     :aim    (when (> d stick-point) (js/Math.atan2 dy dx))
     :thrust (-> (/ (- d stick-push) (- stick-full stick-push)) (max 0) (min 1))}))

(defn- keys-input [ks]
  {:turn   (- (if (ks :right) 1 0) (if (ks :left) 1 0))
   :thrust (if (ks :up) 1 0)
   :fire?  (boolean (ks :fire))})

(defn- input []
  (if-let [{:keys [x0 y0 x y]} @!stick]
    (stick-input (- x x0) (- y y0))
    (keys-input @!keys)))

(def key-names
  {"ArrowLeft" :left "KeyA" :left "ArrowRight" :right "KeyD" :right
   "ArrowUp" :up "KeyW" :up "Space" :fire})

(defn- typing? [^js e]
  (contains? #{"INPUT" "TEXTAREA" "SELECT"} (some-> e .-target .-tagName)))

(defn- begin!
  "Start the waiting game, or a new one once the last is over."
  []
  (reset! !paused? false)
  (when (= :over (:phase (game))) (reset! !game (storm/fresh cfg)))
  (swap! !game storm/start))

(defn- toggle-pause! []
  (when (= :playing (:phase (game))) (swap! !paused? not)))

;; ---------------------------------------------------------------------------
;; Running

(defonce !clock
  ;; wall-clock time of the last frame, and game time owed
  (atom {:last nil :owed 0.0}))

(defn- advance!
  "Run the game up to now. A long gap (a hidden tab, a slow phone) is let
  go rather than caught up."
  [now]
  (let [{:keys [last owed]} @!clock
        dt   (:dt cfg)
        owed (+ owed (min 0.1 (if last (/ (- now last) 1000) 0)))
        was  (:phase (game))]
    (if @!paused?
      (reset! !clock {:last now :owed 0.0})
      (loop [owed owed]
        (if (>= owed dt)
          (do (swap! !game #(storm/advance cfg % (input)))
              (recur (- owed dt)))
          (reset! !clock {:last now :owed owed}))))
    (when (and (= :playing was) (= :over (:phase (game))) (> (:score (game)) (best)))
      (.setItem js/localStorage best-key (:score (game)))
      (swap! !game assoc :new-best? true))))

;; ---------------------------------------------------------------------------
;; Drawing

(def cell-size 0.026)

(defn- wrapped
  "Call `f` with x and y, and again a world over for anything within `m` of
  an edge, so what straddles the edge shows on both sides."
  [x y m f]
  (doseq [ox (cond (< x m) [0 1] (> x (- 1 m)) [0 -1] :else [0])
          oy (cond (< y m) [0 1] (> y (- 1 m)) [0 -1] :else [0])]
    (f (+ x ox) (+ y oy))))

(defn- draw-ship! [^js ctx px dpr {:keys [ship touching]} thrust t lead]
  (let [{:keys [x y vx vy heading]} ship
        r (* px (:hull cfg))]
    (wrapped
     (sim/wrap-pos (+ x (* lead vx))) (sim/wrap-pos (+ y (* lead vy))) 0.04
     (fn [x y]
       (.save ctx)
       (.translate ctx (* px x) (* px y))
       (.rotate ctx heading)
       ;; the flame
       (when (pos? thrust)
         (set! (.-fillStyle ctx) "#8fd8ff")
         (.beginPath ctx)
         (.moveTo ctx (* -0.55 r) (* 0.4 r))
         (.lineTo ctx (- (* r (+ 0.8 (* thrust (+ 0.6 (* 0.3 (js/Math.sin (* 60 t)))))))) 0)
         (.lineTo ctx (* -0.55 r) (* -0.4 r))
         (.fill ctx))
       (set! (.-fillStyle ctx) (if (pos? touching) "#ff5566" "#0b1626"))
       (set! (.-strokeStyle ctx) "#ffffff")
       (set! (.-lineWidth ctx) (* 1.6 dpr))
       (set! (.-lineJoin ctx) "round")
       (.beginPath ctx)
       (.moveTo ctx (* 1.1 r) 0)
       (.lineTo ctx (* -0.8 r) (* 0.75 r))
       (.lineTo ctx (* -0.45 r) 0)
       (.lineTo ctx (* -0.8 r) (* -0.75 r))
       (.closePath ctx)
       (.fill ctx)
       (.stroke ctx)
       (.restore ctx)))))

(defn- draw-wind!
  "Streaks blowing across the field during a squall, faint while one is
  only forecast."
  [^js ctx px dpr from strength t]
  (let [[_ [wx wy]] (storm/compass from)
        len (* 0.09 px)]
    (set! (.-strokeStyle ctx) (str "rgba(190,215,255," (* 0.4 strength) ")"))
    (set! (.-lineWidth ctx) dpr)
    (.beginPath ctx)
    (dotimes [i 26]
      (let [x (* px (sim/wrap-pos (+ (* i 0.618) (* 0.7 t wx))))
            y (* px (sim/wrap-pos (+ (* i i 0.271) (* 0.7 t wy))))]
        (.moveTo ctx x y)
        (.lineTo ctx (- x (* len wx)) (- y (* len wy)))))
    (.stroke ctx)))

(defn- draw! [^js canvas {:keys [world bolts blasts weather forecast phase] :as g} lead thrust]
  (let [ctx  (.getContext canvas "2d")
        px   (.-width canvas)
        dpr  (or js/window.devicePixelRatio 1)
        lead (if (= :playing phase) lead 0)
        t    (+ (storm/clock g) lead)
        size (* px cell-size)
        {:keys [xs ys vxs vys types]} world
        sprites (:cells @cells/sprites)]
    ;; trails: fade the last frame instead of clearing it
    (set! (.-globalCompositeOperation ctx) "source-over")
    (set! (.-globalAlpha ctx) 1.0)
    (set! (.-fillStyle ctx) "rgba(5,5,10,0.4)")
    (.fillRect ctx 0 0 px px)
    (let [age (- t (:since weather))]
      (cond
        (and (:wind (storm/spells (:kind weather))) (< age (:wind-seconds cfg)))
        (draw-wind! ctx px dpr (:from weather) (js/Math.sin (* js/Math.PI (/ age (:wind-seconds cfg)))) t)
        (:wind (storm/spells (:kind forecast)))
        (draw-wind! ctx px dpr (:from forecast) 0.35 (* 0.3 t))))
    (set! (.-globalCompositeOperation ctx) "lighter")
    (set! (.-globalAlpha ctx) 0.75)
    (dotimes [i (sim/live-count world)]
      (let [x (+ (aget xs i) (* lead (aget vxs i))) y (+ (aget ys i) (* lead (aget vys i)))]
        (.drawImage ctx (nth sprites (aget types i))
                    (- (* px x) (/ size 2)) (- (* px y) (/ size 2)) size size)))
    (set! (.-globalAlpha ctx) 1.0)
    ;; a bolt's end: a ring out to where it shoves
    (doseq [{:keys [x y at n]} blasts
            :let [age (/ (- t at) 0.3)] :when (< age 1)]
      (set! (.-strokeStyle ctx) (str "rgba(170,225,255," (* (- 1 age) (min 1 (+ 0.3 (* 0.15 n)))) ")"))
      (set! (.-lineWidth ctx) (* 2 dpr))
      (.beginPath ctx)
      (.arc ctx (* px x) (* px y) (* px (:blast-push cfg) (js/Math.sqrt (max 0 age))) 0 (* 2 js/Math.PI))
      (.stroke ctx))
    (set! (.-strokeStyle ctx) "#c8f0ff")
    (set! (.-lineWidth ctx) (* 2.5 dpr))
    (set! (.-lineCap ctx) "round")
    (.beginPath ctx)
    (doseq [{:keys [x y vx vy]} bolts
            :let [x (+ x (* lead vx)) y (+ y (* lead vy))]]
      (.moveTo ctx (* px x) (* px y))
      (.lineTo ctx (* px (- x (* 0.018 vx))) (* px (- y (* 0.018 vy)))))
    (.stroke ctx)
    (set! (.-globalCompositeOperation ctx) "source-over")
    ;; the ship blinks while nothing can hurt it, and is gone once it's lost
    (when (and (not (and (= :over phase) (not (:won? g))))
               (or (not= :playing phase) (> t (:grace cfg)) (< (mod t 0.3) 0.2)))
      (draw-ship! ctx px dpr g thrust t lead))))

(defui field
  "The canvas, running and drawing the game every animation frame."
  []
  (let [ref (uix/use-ref nil)]
    (uix/use-effect
     (fn []
       (let [^js canvas @ref
             stop? (atom false)
             frame (fn frame [now]
                     (when-not @stop?
                       (let [px (js/Math.round (* (.-clientWidth canvas) (min 2 (or js/window.devicePixelRatio 1))))]
                         (when (and (pos? px) (not= px (.-width canvas)))
                           (set! (.-width canvas) px)
                           (set! (.-height canvas) px)))
                       (advance! now)
                       (draw! canvas (game) (if @!paused? 0 (:owed @!clock))
                              (if (= :playing (:phase (game))) (:thrust (input)) 0))
                       (js/requestAnimationFrame frame)))]
         (swap! !clock assoc :last nil)
         (js/requestAnimationFrame frame)
         #(reset! stop? true)))
     [])
    ($ :canvas {:ref ref :class "storm-field" :data-testid "storm-field"
                :aria-label "The field: a small ship among drifting, glowing cells"})))

;; ---------------------------------------------------------------------------
;; The page

(defn- use-game
  "The game, re-read ten times a second for the numbers round the field."
  []
  (let [[_ tick!] (uix/use-state 0)]
    (uix/use-effect
     (fn []
       (let [id (js/setInterval #(tick! inc) 100)]
         #(js/clearInterval id)))
     [])
    (game)))

(defn- use-keys []
  (uix/use-effect
   (fn []
     (let [down (fn [^js e]
                  (when-not (or (typing? e) (.-ctrlKey e) (.-metaKey e) (.-altKey e))
                    (when-let [k (key-names (.-code e))]
                      (.preventDefault e)
                      (swap! !keys conj k))
                    (when-not (.-repeat e)
                      (case (.-code e)
                        "Enter" (when (not= :playing (:phase (game))) (.preventDefault e) (begin!))
                        "KeyP"  (toggle-pause!)
                        nil))))
           up   (fn [^js e] (when-let [k (key-names (.-code e))] (swap! !keys disj k)))
           ;; no key or thumb is held down once the page is out of sight
           away (fn [] (reset! !keys #{}) (reset! !stick nil)
                  (when (= :playing (:phase (game))) (reset! !paused? true)))
           hid  (fn [] (when js/document.hidden (away)))]
       (js/addEventListener "keydown" down)
       (js/addEventListener "keyup" up)
       (js/addEventListener "blur" away)
       (js/document.addEventListener "visibilitychange" hid)
       (fn []
         (away)
         (js/removeEventListener "keydown" down)
         (js/removeEventListener "keyup" up)
         (js/removeEventListener "blur" away)
         (js/document.removeEventListener "visibilitychange" hid))))
   []))

(defn- mm-ss [secs]
  (let [s (max 0 (js/Math.ceil secs))]
    (str (quot s 60) ":" (.padStart (str (rem s 60)) 2 "0"))))

(defui bar [{:keys [label value top kind]}]
  ($ :div {:class (str "storm-bar " kind)}
     ($ :span label)
     ($ :div {:role "meter" :aria-label label :aria-valuemin 0 :aria-valuemax top :aria-valuenow (js/Math.round value)}
        ($ :i {:style {:width (str (* 100 (/ value top)) "%")}}))))

(defui sky
  "What the weather is, or what's on its way."
  [{:keys [g]}]
  (let [{:keys [weather forecast]} g
        {:keys [kind from at]} (or forecast weather)
        {:keys [label say wind]} (storm/spells kind)
        label (if wind (str label " from the " (first (storm/compass from))) label)]
    ($ :div {:class (str "storm-sky" (when forecast " coming")) :role "status" :data-testid "storm-sky"}
       (if forecast
         ($ :<> ($ :b label) (str " in " (js/Math.ceil (- at (storm/clock g)))))
         ($ :<> ($ :b label) (str " · " say))))))

(defui cover
  "What's over the field when nobody is flying."
  [{:keys [g paused?]}]
  (let [over? (= :over (:phase g))]
    ($ :div {:class "storm-cover" :data-testid "storm-cover"}
       ($ :h2 (cond paused? "Paused" (not over?) "Storm" (:won? g) "You made it through" :else "The cells got you"))
       (cond
         paused? nil
         over?
         ($ :<>
            ($ :p {:class "storm-score"} (:score g))
            ($ :p (cond (:new-best? g) "Your best yet" (pos? (best)) (str "Your best: " (best)) :else nil))
            ($ :p {:class "muted"} (str (:burst g) " cells burst, " (:best-hit g) " with one bolt")))
         :else
         ($ :<>
            ($ :p (str "Last " (mm-ss (:run-seconds cfg)) " among the cells. They sting while they touch you, and they can smell you. Bolts are worth more when they burst several at once."))
            ($ :p {:class "muted storm-for-touch"} "Drag anywhere to steer and fire. Drag further to thrust. Let go to recharge.")
            ($ :p {:class "muted storm-for-keys"} "Arrows or WAD to fly, space to fire, P to pause. Or drag with the mouse.")))
       ($ :button {:class "storm-go" :data-testid "storm-go"
                   :on-click #(if paused? (reset! !paused? false) (begin!))}
          (cond paused? "Carry on" over? "Again" :else "Fly")))))

(defn- stage-handlers
  "Pointer handlers that turn a drag anywhere on the stage into the stick."
  [ref]
  (let [at (fn [^js e] (let [r (.getBoundingClientRect ^js @ref)]
                         [(- (.-clientX e) (.-left r)) (- (.-clientY e) (.-top r))]))
        up (fn [^js e] (when (= (.-pointerId e) (:id @!stick)) (reset! !stick nil)))]
    {:on-pointer-down (fn [^js e]
                        (when (and (nil? @!stick) (= :playing (:phase (game))) (not @!paused?)
                                   (not (.closest (.-target e) "button")))
                          (.setPointerCapture (.-currentTarget e) (.-pointerId e))
                          (let [[x y] (at e)]
                            (reset! !stick {:id (.-pointerId e) :x0 x :y0 y :x x :y y}))))
     :on-pointer-move (fn [^js e]
                        (when (= (.-pointerId e) (:id @!stick))
                          (let [[x y] (at e)
                                {:keys [x0 y0]} @!stick
                                dx (- x x0) dy (- y y0)
                                d  (js/Math.sqrt (+ (* dx dx) (* dy dy)))
                                ;; dragged past full, the stick's middle follows,
                                ;; so turning back is always a short way
                                k  (if (> d stick-full) (- 1 (/ stick-full d)) 0)]
                            (swap! !stick assoc :x x :y y :x0 (+ x0 (* k dx)) :y0 (+ y0 (* k dy))))))
     :on-pointer-up up
     :on-pointer-cancel up
     :on-lost-pointer-capture up}))

(defui storm-page []
  (let [g       (use-game)
        paused? @!paused?
        ref     (uix/use-ref nil)
        stick   @!stick
        playing? (= :playing (:phase g))]
    (use-keys)
    ($ :main (merge {:class "storm-view" :data-testid "storm" :ref ref
                     :on-context-menu #(.preventDefault ^js %)}
                    (stage-handlers ref))
       ($ :div {:class "storm-stage"}
          ($ :div {:class "storm-top"}
             ($ bar {:label "Hull" :value (:health g) :top (:health cfg)
                     :kind (if (< (:health g) 30) "hull low" "hull")})
             ($ bar {:label "Bolts" :value (:charge g) :top (:charge cfg) :kind "bolts"})
             ($ :span {:class "storm-num" :title "Time left"} (mm-ss (- (:run-seconds cfg) (storm/clock g))))
             ($ :span {:class "storm-num" :title "Score" :data-testid "storm-score"} (:score g))
             ($ :button {:class "storm-pause" :aria-label "Pause" :disabled (not playing?)
                         :on-click (fn [^js e] (toggle-pause!) (.blur (.-currentTarget e)))} "Ⅱ"))
          ($ :div {:class "storm-box"}
             ($ field)
             (when playing? ($ sky {:g g}))
             (when (or paused? (not playing?)) ($ cover {:g g :paused? paused?})))
          (when (and playing? (not paused?) (not stick))
            ($ :p {:class "storm-pad muted"} "drag here or anywhere")))
       (when stick
         ($ :div {:class "storm-stick" :style {:left (:x0 stick) :top (:y0 stick)}}
            ($ :i {:style {:transform (str "translate(" (- (:x stick) (:x0 stick)) "px," (- (:y stick) (:y0 stick)) "px)")}}))))))

(defn ^:export debug
  "For the screenshot script: the numbers of the game."
  []
  (let [g (game)]
    (clj->js (-> (dissoc g :world)
                 (assoc :cells (sim/live-count (:world g)) :clock (storm/clock g))))))

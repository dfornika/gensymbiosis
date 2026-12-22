(ns gensymbiosis.ui.storm
  "Storm: fly a small ship through the cells (gensymbiosis.cells.storm).

  Mouse: the ship turns to the cursor, the right button thrusts and the
  left one fires.

  Touch: a thumb put down on the left half of the stage flies the ship the
  way it's dragged; one on the right half aims and fires. With no thumb on
  the right it points where it flies.

  Keys: left and right (or A and D) turn, up (or W) thrusts, space fires,
  and P pauses.

  An agent can steer the storm meanwhile, and talk with the pilot in the log
  beside the field (gensymbiosis.ui.storm-log); T goes there to type.

  Gamepad: a trigger, bumper or A fires, and the sticks work one of two
  ways, which Y swaps. In `:aim` the left stick flies and the right one
  points the ship; without the right one it points where it flies. In
  `:strafe` they work as in a first-person shooter: the left stick moves
  the ship forward, back and sideways from where it points, and the right
  one turns it. Start or A begins a run, and Start pauses.

  The game steps at its own fixed rate; what's drawn is carried forward by
  the bit of time left over, so it moves smoothly at any frame rate."
  (:require [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm]
            [gensymbiosis.ui.cells :as cells]
            [gensymbiosis.ui.storm-log :as storm-log]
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
(defonce !thumbs
  ;; the thumbs down on the stage, by the job each has (:fly, :aim): where
  ;; it went down and where it is now, in CSS pixels from the stage's
  ;; corner, {:id :x0 :y0 :x :y}
  (atom {}))

(defonce !mouse
  ;; the cursor in field units and the buttons held, {:x :y :fire? :thrust?};
  ;; nil until it moves over the stage, and again once a turn key is pressed
  (atom nil))

;; pixels of drag before a thumb counts, and for full thrust
(def thumb-rest 8)
(def thumb-full 55)

(defn- drag
  "A thumb's [angle strength], or nil while it's still where it went down."
  [{:keys [x0 y0 x y]}]
  (when x
    (let [dx (- x x0) dy (- y y0)
          d  (js/Math.sqrt (+ (* dx dx) (* dy dy)))]
      (when (> d thumb-rest)
        [(js/Math.atan2 dy dx) (min 1 (/ (- d thumb-rest) (- thumb-full thumb-rest)))]))))

(defn thumbs-input
  "What the thumbs on the stage ask of the ship."
  [{:keys [fly aim]}]
  (let [[move thrust] (drag fly)
        [aimed]       (drag aim)]
    {:move move :thrust (or thrust 0) :aim (or aimed move) :fire? (some? aimed)}))

(defn mouse-input
  "What the mouse asks of `ship`: point at the cursor (unless it's on top
  of the ship, where there's no telling which way that is), and thrust and
  fire with the buttons."
  [{:keys [x y fire? thrust?]} ship]
  (let [dx (- x (:x ship)) dy (- y (:y ship))]
    {:aim    (when (> (js/Math.sqrt (+ (* dx dx) (* dy dy))) 0.02) (js/Math.atan2 dy dx))
     :thrust (if thrust? 1 0)
     :fire?  (boolean fire?)}))

(defn- keys-input [ks]
  {:turn   (- (if (ks :right) 1 0) (if (ks :left) 1 0))
   :thrust (if (ks :up) 1 0)
   :fire?  (boolean (ks :fire))})

(def pad-rest
  "How far a gamepad's stick can sit off centre and still be at rest."
  0.2)

(defn pad-stick
  "A stick's [angle strength] from its two axes, or nil at rest. Strength
  runs from 0 at the edge of rest to 1."
  [x y]
  (let [d (js/Math.sqrt (+ (* x x) (* y y)))]
    (when (> d pad-rest)
      [(js/Math.atan2 y x) (min 1 (/ (- d pad-rest) (- 1 pad-rest)))])))

(def stick-ways
  "The ways the sticks can work: what each is called, and what to say of it."
  {:aim    ["Aim" "Left stick flies, right stick points the ship."]
   :strafe ["Strafe" "Left stick moves ahead, back and sideways from where the ship points, right stick turns it."]})

(def sticks-key "gensymbiosis-storm-sticks")

(defonce !sticks
  ;; there's no localStorage where the tests run
  (atom (if (= "strafe" (some-> js/globalThis .-localStorage (.getItem sticks-key))) :strafe :aim)))

(defn- swap-sticks! []
  (.setItem js/localStorage sticks-key (name (swap! !sticks {:aim :strafe :strafe :aim}))))

(defn- turn-of
  "How hard a stick pushed `x` sideways turns the ship, -1 to 1: finer near
  the middle, for keeping something in the sights."
  [x]
  (let [d (abs x)]
    (if (> d pad-rest)
      (* (js/Math.sign x) (js/Math.pow (min 1 (/ (- d pad-rest) (- 1 pad-rest))) 1.5))
      0)))

(defn pad-input
  "What a gamepad asks of the ship, from the way its sticks work (a key of
  stick-ways), its axes, the set of buttons held (numbers of the browser's
  standard layout) and the ship's heading. With `hold?` the ship keeps
  pointing as it is rather than where it flies. Nil when the pad's at
  rest, so the keys still work with one plugged in."
  [way [lx ly rx ry] held heading hold?]
  (let [[move thrust] (pad-stick (or lx 0) (or ly 0))
        thrust  (or thrust 0)
        fire?   (boolean (some held [0 4 5 6 7]))]
    (if (= :strafe way)
      (let [turn (turn-of (or rx 0))]
        (when (or move fire? (not (zero? turn)))
          ;; the stick's up is the ship's ahead
          {:move (when move (+ heading move (/ js/Math.PI 2))) :thrust thrust :turn turn :fire? fire?}))
      (let [[aim] (pad-stick (or rx 0) (or ry 0))]
        (when (or move aim fire?)
          {:move move :thrust thrust :aim (or aim (when-not hold? move)) :fire? fire?})))))

(defonce !pad
  ;; the gamepad as read this frame, nil without one: {:axes :held :hold?}.
  ;; Once the right stick has pointed the ship it stays pointed (:hold?)
  ;; until the left stick is let go too, so it never swings round by itself.
  (atom nil))

(defn holding?
  "Whether the ship should hold where it points, given whether it was."
  [was? [lx ly rx ry]]
  (boolean (or (pad-stick (or rx 0) (or ry 0))
               (and was? (pad-stick (or lx 0) (or ly 0))))))

(defn- read-pad []
  (when (.-getGamepads js/navigator)
    (let [pads (filter #(and % (.-connected ^js %)) (array-seq (.getGamepads js/navigator)))]
      (when-let [^js p (or (first (filter #(= "standard" (.-mapping ^js %)) pads)) (first pads))]
        {:axes (vec (.-axes p))
         :held (into #{} (keep-indexed (fn [i ^js b] (when (or (.-pressed b) (> (.-value b) 0.3)) i))) (.-buttons p))}))))

(defn- input []
  (let [ks @!keys
        kb (keys-input ks)]
    (or (when (seq @!thumbs) (thumbs-input @!thumbs))
        (when-let [{:keys [axes held hold?]} @!pad]
          (pad-input @!sticks axes held (:heading (:ship (game))) hold?))
        ;; the thrust and fire keys work along with the mouse
        (when-let [m @!mouse]
          (let [i (mouse-input m (:ship (game)))]
            (assoc i :thrust (max (:thrust i) (:thrust kb)) :fire? (or (:fire? i) (:fire? kb)))))
        kb)))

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

(defn- poll-pad!
  "Read the gamepad for this frame, and act on Start, A and Y as they go
  down."
  []
  (let [{was :held hold? :hold?} @!pad
        pad  (reset! !pad (when-let [p (read-pad)] (assoc p :hold? (holding? hold? (:axes p)))))
        down (fn [b] (and (contains? (:held pad) b) (not (contains? was b))))
        flying? (= :playing (:phase (game)))]
    ;; a cursor left lying on the field mustn't turn the ship whenever the
    ;; pad's at rest, so using the pad puts the mouse aside until it moves
    (when (and pad (or (seq (:held pad)) (pad-input :aim (:axes pad) #{} 0 false)))
      (reset! !mouse nil))
    (when (down 3) (swap-sticks!))
    (cond
      (and flying? (or (down 9) (and @!paused? (down 0)))) (toggle-pause!)
      (and (not flying?) (or (down 9) (down 0)))           (begin!))))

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

(defonce spark (delay (cells/glow "#e8f6ff" cells/sprite-px)))

(defonce ember (delay (cells/glow "#ff2a3c" cells/sprite-px)))

(defn- draw-core!
  "A hunter's glowing core, in its middle, with a pointer on the side it's
  heading for. It swells and brightens as the hunter wakes; as it coils a
  ring closes in to show how long is left; it streaks out along a lunge,
  and is a dim, hollow ring while it's spent."
  [^js ctx px dpr {:keys [x y n mood since dir]} t]
  (let [age     (- t since)
        part    (fn [k] (max 0 (min 1 (/ age (k cfg)))))
        r       (* px (+ 0.011 (* 0.0002 n)))
        angry   (contains? #{:coil :lunge} mood)
        size    (case mood
                  :waking (part :wake)
                  :coil   (+ 1 (* 0.35 (part :coil)))
                  1)
        [dx dy] dir]
    (wrapped
     x y 0.08
     (fn [x y]
       (.save ctx)
       (.translate ctx (* px x) (* px y))
       (when (= :coil mood)
         (set! (.-strokeStyle ctx) "rgba(255,140,90,0.85)")
         (set! (.-lineWidth ctx) (* 2 dpr))
         (.beginPath ctx)
         (.arc ctx 0 0 (* r (- 5.5 (* 3.5 (part :coil)))) 0 (* 2 js/Math.PI))
         (.stroke ctx))
       (.rotate ctx (js/Math.atan2 dy dx))
       (set! (.-fillStyle ctx) (if angry "#fff1c4" "#ffb347"))
       (set! (.-strokeStyle ctx) "#ffb347")
       (set! (.-lineWidth ctx) (* 2 dpr))
       (when-not (= :spent mood)
         (set! (.-shadowColor ctx) "#ff7a2f")
         (set! (.-shadowBlur ctx) (* r (if angry 2 1.2))))
       (.beginPath ctx)
       (if (= :lunge mood)
         (.ellipse ctx (* -0.5 r) 0 (* 1.7 r) (* 0.7 r) 0 0 (* 2 js/Math.PI))
         (.arc ctx 0 0 (max 0.5 (* r size)) 0 (* 2 js/Math.PI)))
       (if (= :spent mood)
         (do (set! (.-globalAlpha ctx) 0.5) (.stroke ctx))
         (.fill ctx))
       ;; which way it's coming
       (when (and (= :stalk mood) (> (+ (abs dx) (abs dy)) 0.2))
         (.beginPath ctx)
         (.moveTo ctx (* 2.3 r) 0)
         (.lineTo ctx (* 1.5 r) (* 0.6 r))
         (.lineTo ctx (* 1.5 r) (* -0.6 r))
         (.fill ctx))
       (.restore ctx)))))

(def ^:private calm?
  "Whether this person has asked for less motion: then nothing shakes."
  (delay (.-matches (js/matchMedia "(prefers-reduced-motion: reduce)"))))

(defn- jolt
  "How far to shake the picture now, as a share of its width: a big chain
  shakes it hard, and it settles in under half a second."
  [{:keys [n at]} t]
  (let [age (- t at)]
    (if (and (> n 5) (< age 0.4) (not @calm?))
      (* 0.012 (min 1 (/ n 40)) (js/Math.pow (- 1 (/ age 0.4)) 2))
      0)))

(defn- draw-chain!
  "The chain's count, where it last spread to, while it lasts and a little
  after."
  [^js ctx px {:keys [n x y at]} t]
  (let [age (- t at)]
    (when (and (>= n 5) (< age 1.1))
      (set! (.-globalAlpha ctx) (min 1 (* 2 (- 1.1 age))))
      (set! (.-fillStyle ctx) "#ffffff")
      (set! (.-textAlign ctx) "center")
      (set! (.-textBaseline ctx) "middle")
      (set! (.-font ctx) (str "700 " (js/Math.round (* px (+ 0.03 (* 0.03 (min 1 (/ n 50)))))) "px system-ui, sans-serif"))
      (.fillText ctx (str n) (* px (max 0.06 (min 0.94 x))) (* px (max 0.12 (min 0.94 (- y (* 0.05 age))))))
      (set! (.-globalAlpha ctx) 1.0))))

(defn- draw-ship! [^js ctx px dpr {:keys [ship touching]} {:keys [thrust move]} t lead]
  (let [{:keys [x y vx vy heading]} ship
        r (* px (:hull cfg))]
    (wrapped
     (sim/wrap-pos (+ x (* lead vx))) (sim/wrap-pos (+ y (* lead vy))) 0.04
     (fn [x y]
       (.save ctx)
       (.translate ctx (* px x) (* px y))
       ;; the flame, behind the way it's being driven
       (when (pos? thrust)
         (.save ctx)
         (.rotate ctx (or move heading))
         (set! (.-fillStyle ctx) "#8fd8ff")
         (.beginPath ctx)
         (.moveTo ctx (* -0.55 r) (* 0.4 r))
         (.lineTo ctx (- (* r (+ 0.8 (* thrust (+ 0.6 (* 0.3 (js/Math.sin (* 60 t)))))))) 0)
         (.lineTo ctx (* -0.55 r) (* -0.4 r))
         (.fill ctx)
         (.restore ctx))
       (.rotate ctx heading)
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

(defn- draw-lure!
  "Where loose cells are being called to: rings closing in."
  [^js ctx px dpr {:keys [x y until]} t]
  (set! (.-lineWidth ctx) (* 1.5 dpr))
  (dotimes [i 3]
    (let [part (mod (+ (/ i 3) (* 0.5 t)) 1)]
      (set! (.-strokeStyle ctx) (str "rgba(190,160,255," (* 0.55 part (min 1 (- until t))) ")"))
      (wrapped x y 0.1
               (fn [x y]
                 (.beginPath ctx)
                 (.arc ctx (* px x) (* px y) (* px 0.1 (- 1 part)) 0 (* 2 js/Math.PI))
                 (.stroke ctx))))))

(defn- draw! [^js canvas {:keys [world bolts blasts weather forecast phase chain hunters lure] :as g} lead asked]
  (let [ctx  (.getContext canvas "2d")
        px   (.-width canvas)
        dpr  (or js/window.devicePixelRatio 1)
        lead (if (= :playing phase) lead 0)
        t    (+ (storm/clock g) lead)
        size (* px cell-size)
        {:keys [xs ys vxs vys types charged lit pack dazed]} world
        sprites (:cells @cells/sprites)
        ;; how red each hunter's cells glow
        rage    (into {} (map (fn [{:keys [id mood since]}]
                                [id (case mood
                                      :waking (* 0.6 (min 1 (/ (- t since) (:wake cfg))))
                                      (:coil :lunge) 1
                                      :spent 0.3
                                      0.6)]))
                      hunters)
        shake   (* px (if @!paused? 0 (jolt chain t)))
        stamp   (fn [sprite x y s]
                  (.drawImage ctx sprite (- (* px x) (/ s 2)) (- (* px y) (/ s 2)) s s))]
    ;; trails: fade the last frame instead of clearing it
    (set! (.-globalCompositeOperation ctx) "source-over")
    (set! (.-globalAlpha ctx) 1.0)
    (set! (.-fillStyle ctx) "rgba(5,5,10,0.4)")
    (.fillRect ctx 0 0 px px)
    (.save ctx)
    (.translate ctx (* shake (- (* 2 (js/Math.random)) 1)) (* shake (- (* 2 (js/Math.random)) 1)))
    (let [age (- t (:since weather))]
      (cond
        (and (:wind (storm/spells (:kind weather))) (< age (:wind-seconds cfg)))
        (draw-wind! ctx px dpr (:from weather) (js/Math.sin (* js/Math.PI (/ age (:wind-seconds cfg)))) t)
        (:wind (storm/spells (:kind forecast)))
        (draw-wind! ctx px dpr (:from forecast) 0.35 (* 0.3 t))))
    (set! (.-globalCompositeOperation ctx) "lighter")
    (set! (.-globalAlpha ctx) 0.75)
    (dotimes [i (sim/live-count world)]
      (let [x  (+ (aget xs i) (* lead (aget vxs i)))
            y  (+ (aget ys i) (* lead (aget vys i)))
            at (aget lit i)]
        (if (pos? at)
          ;; lit: a white flash that burns down to nothing
          (let [left (max 0 (- 1 (/ (- t at) (:burn cfg))))]
            (set! (.-globalAlpha ctx) (min 1 (* 1.6 left)))
            (stamp @spark x y (* size (+ 0.6 (* 1.6 left left)))))
          ;; charged: it whitens and trembles, more the nearer it is to going
          (let [q (min 1 (/ (aget charged i) (:holds cfg)))
                m (if @!paused? 0 (* 0.006 q q))
                x (+ x (* m (- (js/Math.random) 0.5)))
                y (+ y (* m (- (js/Math.random) 0.5)))]
            ;; faint while it can't sting
            (set! (.-globalAlpha ctx) (if (> (aget dazed i) t) 0.3 0.75))
            (stamp (nth sprites (aget types i)) x y size)
            (when-let [red (rage (aget pack i))]
              (set! (.-globalAlpha ctx) red)
              (stamp @ember x y (* size 1.35)))
            ;; the echo's are pale
            (when (neg? (aget pack i))
              (set! (.-globalAlpha ctx) 0.5)
              (stamp @spark x y (* size 0.9)))
            (when (> q 0.04)
              (set! (.-globalAlpha ctx) (* 0.8 q))
              (stamp @spark x y (* size (+ 0.7 (* 0.5 q)))))))))
    (set! (.-globalAlpha ctx) 1.0)
    ;; a hunter falls: one wide red ring
    (doseq [{:keys [x y at kind]} blasts
            :let [age (/ (- t at) 0.7)] :when (and (= :down kind) (< age 1))]
      (set! (.-strokeStyle ctx) (str "rgba(255,120,110," (* 0.9 (- 1 age)) ")"))
      (set! (.-lineWidth ctx) (* 5 dpr (- 1 age)))
      (.beginPath ctx)
      (.arc ctx (* px x) (* px y) (* px 0.28 (js/Math.sqrt (max 0 age))) 0 (* 2 js/Math.PI))
      (.stroke ctx))
    ;; a ring closes in where a bolt soaks in, and one spreads from a cell
    ;; as it's lit, faint because a clump has many
    (doseq [{:keys [x y at kind]} blasts
            :let [age (/ (- t at) 0.3) soak? (= :soak kind)] :when (and (not= :down kind) (< age 1))]
      (set! (.-strokeStyle ctx) (str "rgba(170,225,255," (* (- 1 age) (if soak? 0.7 0.22)) ")"))
      (set! (.-lineWidth ctx) (* 2 dpr))
      (.beginPath ctx)
      (.arc ctx (* px x) (* px y)
            (* px (if soak? (* (:soak cfg) (- 1 age)) (* (:blast-push cfg) (js/Math.sqrt (max 0 age)))))
            0 (* 2 js/Math.PI))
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
    (when (and lure (< t (:until lure))) (draw-lure! ctx px dpr lure t))
    (doseq [h hunters] (draw-core! ctx px dpr h t))
    ;; the ship blinks while nothing can hurt it, and is gone once it's lost
    (when (and (not (and (= :over phase) (not (:won? g))))
               (or (not= :playing phase) (> t (:grace cfg)) (< (mod t 0.3) 0.2)))
      (draw-ship! ctx px dpr g asked t lead))
    (draw-chain! ctx px chain t)
    (.restore ctx)))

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
                       (poll-pad!)
                       (advance! now)
                       (draw! canvas (game) (if @!paused? 0 (:owed @!clock))
                              (if (= :playing (:phase (game))) (input) {:thrust 0}))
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
                      (when (#{:left :right} k) (reset! !mouse nil))
                      (swap! !keys conj k))
                    (when-not (.-repeat e)
                      (case (.-code e)
                        "Enter" (when (not= :playing (:phase (game))) (.preventDefault e) (begin!))
                        "KeyP"  (toggle-pause!)
                        ;; or the T would be the first thing typed
                        "KeyT"  (when (storm-log/focus!) (.preventDefault e))
                        nil))))
           up   (fn [^js e] (when-let [k (key-names (.-code e))] (swap! !keys disj k)))
           ;; no key or thumb is held down once the page is out of sight
           away (fn [] (reset! !keys #{}) (reset! !thumbs {}) (reset! !mouse nil)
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
            ($ :p {:class "muted"} (str (:burst g) " cells burst, longest chain " (:best-chain g) ", hunters down " (:downed g))))
         :else
         ($ :<>
            ($ :p (str "Last " (mm-ss (:run-seconds cfg)) " among the cells. They sting while they touch you, and they can smell you. A clump soaks up your bolts until it goes critical, and then it all goes; what flies out of it can't hurt you. A clump with a glowing core is hunting you: when a ring closes in on it, get out of its way."))
            (when @!pad
              ($ :p {:data-testid "storm-pad-help"} "Gamepad: triggers and bumpers fire. A or Start to begin."))
            ($ :p {:class "muted storm-for-touch"} "Left thumb: drag to fly. Right thumb: drag to aim and fire, let go to recharge.")
            ($ :p {:class "muted storm-for-keys"} "Mouse: point to aim, left button fires, right button thrusts. Or arrows or WAD and space. P pauses.")))
       (when @!pad
         (let [[label say] (stick-ways @!sticks)]
           ($ :p {:class "muted" :data-testid "storm-sticks"}
              ($ :b (str "Sticks: " label)) (str ". " say " Y swaps."))))
       ($ :button {:class "storm-go" :data-testid "storm-go"
                   :on-click #(if paused? (reset! !paused? false) (begin!))}
          (cond paused? "Carry on" over? "Again" :else "Fly")))))

(defn- stage-handlers
  "Pointer handlers for the whole stage: thumbs and the mouse."
  [ref]
  (let [at     (fn [^js e] (let [r (.getBoundingClientRect ^js @ref)]
                             [(- (.-clientX e) (.-left r)) (- (.-clientY e) (.-top r)) (.-width r)]))
        mouse? (fn [^js e] (= "mouse" (.-pointerType e)))
        mouse! (fn [^js e]
                 ;; a second button going down or up arrives as a move, so
                 ;; every event says which are held
                 (let [r (.getBoundingClientRect (.querySelector ^js @ref ".storm-field"))
                       b (.-buttons e)]
                   (reset! !mouse {:x (/ (- (.-clientX e) (.-left r)) (.-width r))
                                   :y (/ (- (.-clientY e) (.-top r)) (.-height r))
                                   :fire? (bit-test b 0) :thrust? (bit-test b 1)})))
        job    (fn [^js e] (some (fn [[k v]] (when (= (.-pointerId e) (:id v)) k)) @!thumbs))
        up     (fn [^js e]
                 (if (mouse? e)
                   (when @!mouse (mouse! e))
                   (when-let [k (job e)] (swap! !thumbs dissoc k))))]
    {:on-pointer-down (fn [^js e]
                        (when (and (= :playing (:phase (game))) (not @!paused?)
                                   (not (.closest (.-target e) "button, .storm-log")))
                          (.setPointerCapture (.-currentTarget e) (.-pointerId e))
                          (if (mouse? e)
                            (mouse! e)
                            (let [[x y w] (at e)
                                  k (if (< x (/ w 2)) :fly :aim)]
                              (when-not (@!thumbs k)
                                (swap! !thumbs assoc k {:id (.-pointerId e) :x0 x :y0 y :x x :y y}))))))
     :on-pointer-move (fn [^js e]
                        (if (mouse? e)
                          (mouse! e)
                          (when-let [k (job e)]
                            (let [[x y] (at e)
                                  {:keys [x0 y0]} (@!thumbs k)
                                  dx (- x x0) dy (- y y0)
                                  d  (js/Math.sqrt (+ (* dx dx) (* dy dy)))
                                  ;; dragged past full, the middle follows, so
                                  ;; turning back is always a short way
                                  f  (if (> d thumb-full) (- 1 (/ thumb-full d)) 0)]
                              (swap! !thumbs update k assoc :x x :y y :x0 (+ x0 (* f dx)) :y0 (+ y0 (* f dy)))))))
     :on-pointer-up up
     :on-pointer-cancel up
     :on-lost-pointer-capture up}))

(defui storm-page []
  (let [g       (use-game)
        paused? @!paused?
        ref     (uix/use-ref nil)
        thumbs  @!thumbs
        playing? (= :playing (:phase g))]
    (use-keys)
    (storm-log/use-link
     #(storm/snapshot cfg (game) @!paused?)
     (fn [order]
       (let [{g' :game :keys [error]} (storm/command cfg (game) order)]
         (when g' (reset! !game g'))
         error)))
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
          (when (and playing? (not paused?))
            ($ :div {:class "storm-pad muted"} ($ :span "fly") ($ :span "aim and fire"))))
       ($ storm-log/panel {:flying? (and playing? (not paused?))})
       (for [[k {:keys [x0 y0 x y]}] thumbs]
         ($ :div {:key (name k) :class "storm-stick" :style {:left x0 :top y0}}
            ($ :i {:style {:transform (str "translate(" (- x x0) "px," (- y y0) "px)")}}))))))

(defn ^:export debug
  "For the screenshot script: the numbers of the game."
  []
  (let [g (game)]
    (clj->js (-> (dissoc g :world)
                 (assoc :cells (sim/live-count (:world g)) :clock (storm/clock g))))))

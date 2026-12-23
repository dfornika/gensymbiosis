(ns gensymbiosis.ui.storm
  "Storm: fly a small ship through the cells (gensymbiosis.cells.storm).

  Mouse: the ship turns to the cursor, the right button thrusts and the
  left one fires.

  Touch: a thumb put down on the left half of the stage flies the ship the
  way it's dragged; one on the right half aims with a short drag and fires
  with a longer one, so the bolts can refill without losing the aim. With no
  thumb on the right it points where it flies. Easing off and pushing
  straight out again swaps bolts without lifting the thumb; so does the round
  button, and the thumb that touched it can go on to aim.

  Keys: left and right (or A and D) turn, up (or W) thrusts, space fires,
  and P pauses.

  A storm in stages has two kinds of bolt. On a gamepad the right trigger,
  the right bumper and A fire amber, and the left trigger and bumper blue;
  otherwise E (or the button by the field) swaps them. Between stages X and
  B, or 1 and 2, take the power-up on the left or the right.

  A storm of four colours is flown the same way, but the two bolts are any two
  of four, picked while the creatures grow before each stage: with the pad's
  A, B, X and Y, which are the colours they usually are, or keys 1 to 4. Then
  a trigger, Start or Enter begins it.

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
  (:require [gensymbiosis.cells.creatures :as creatures]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm]
            [gensymbiosis.ui.cells :as cells]
            [gensymbiosis.ui.storm-log :as storm-log]
            [gensymbiosis.ui.storm-stages :as stages]
            [clojure.string :as str]
            [uix.core :as uix :refer [defui $]]))

(def cfg storm/cfg)

(def best-key "gensymbiosis-storm-best")

(def modes
  "The kinds of game, in the order they're offered: what each is called."
  [[:long "One long storm"] [:coats "Three stages"] [:hues "Four colours"]])

(defn mode-of [g] (cond (:hues? g) :hues (:stage g) :coats :else :long))

(defn- best-key-of [g] (str best-key ({:coats "-stages" :hues "-colours"} (mode-of g))))

(defn- best
  "The best score so far on this browser at the kind of game `g` is, 0 if
  there's none."
  [g]
  (js/Number (or (.getItem js/localStorage (best-key-of g)) 0)))

(defonce !game (atom nil))
(defn- game [] (or @!game (reset! !game (storm/fresh cfg))))

(defonce !paused? (atom false))

;; ---------------------------------------------------------------------------
;; Input

(defonce !keys (atom #{}))
(defonce !thumbs
  ;; the thumbs down on the stage, by the job each has (:fly, :aim): where
  ;; it went down and where it is now, in CSS pixels from the stage's
  ;; corner, {:id :x0 :y0 :x :y}, and whether it's dragged far enough to
  ;; fire, :far?
  (atom {}))

(defonce !mouse
  ;; the cursor in field units and the buttons held, {:x :y :fire? :thrust?};
  ;; nil until it moves over the stage, and again once a turn key is pressed
  (atom nil))

;; pixels of drag before a thumb counts, and for full thrust
(def thumb-rest 8)
(def thumb-full 55)
;; how far the right thumb is dragged to fire, and how near it comes back
;; to stop: apart, so a thumb on the line doesn't stutter
(def thumb-fire 32)
(def thumb-ease 23)
;; easing off and pushing out again the same way, within this many
;; milliseconds and radians, swaps bolts
(def pump-ms 300)
(def pump-turn 0.8)

(defn drag-to
  "The thumb once it's moved to x, y, at `now` in milliseconds. Dragged past
  full, its middle follows, so turning back, or easing off, is always a short
  way. :pumps counts the times it was eased off and pushed straight out
  again; swinging through the middle to aim the other way isn't one."
  [{:keys [x0 y0 far? way eased pumps] :as thumb} x y now]
  (let [dx (- x x0) dy (- y y0)
        d  (js/Math.sqrt (+ (* dx dx) (* dy dy)))
        a  (js/Math.atan2 dy dx)
        f  (if (> d thumb-full) (- 1 (/ thumb-full d)) 0)
        out? (> d (if far? thumb-ease thumb-fire))
        pump? (and out? (not far?) eased (< (- now eased) pump-ms)
                   (> (js/Math.cos (- a way)) (js/Math.cos pump-turn)))]
    (assoc thumb :x x :y y :x0 (+ x0 (* f dx)) :y0 (+ y0 (* f dy))
           :far?  out?
           ;; the way it pointed while it was out
           :way   (if out? a way)
           :eased (cond out? nil far? now :else eased)
           :pumps (cond-> (or pumps 0) pump? inc))))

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
    {:move move :thrust (or thrust 0) :aim (or aimed move) :fire? (boolean (and aimed (:far? aim)))}))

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

(defn pad-bolt
  "The bolt a pad's held buttons ask for, of the two carried: the right side
  fires the first, the left the second. Nil with neither, or both: then it
  stays as it was."
  ([held] (pad-bolt held [:amber :blue]))
  ([held [right left]]
   (let [right? (some held [0 5 7]) left? (some held [4 6])]
     (cond (and right? (not left?)) right (and left? (not right?)) left))))

(defn- carried [g] (or (:carry g) [:amber :blue]))

(defn- asked
  "The input for this step, with the bolt asked for if there are two kinds."
  []
  (cond-> (input) (:stage (game)) (assoc :bolt (pad-bolt (:held @!pad #{}) (carried (game))))))

(defn- swap-bolt! []
  (when (:stage (game))
    (let [[a b] (carried (game))]
      (swap! !game update :loaded #(if (= a %) b a)))))

(defonce !picks
  ;; the bolts picked for the stage that's waiting, the right trigger's first
  (atom []))

(defn picked
  "The picks with `hue` added, or put back if it was one. A third takes the
  second's place."
  [picks hue]
  (cond (some #{hue} picks) (vec (remove #{hue} picks))
        (= 2 (count picks)) [(first picks) hue]
        :else               (conj picks hue)))

(defn- pick! [hue] (when (= :loading (:phase (game))) (swap! !picks picked hue)))

(defn- fill-screen!
  "On a phone held sideways, give the game the whole screen: the browser's
  own bars leave no room for the field. Browsers only allow it from a tap,
  and some not at all, so it may come to nothing."
  []
  (when (and (.-matchMedia js/window)
             (.-matches (js/matchMedia "(orientation: landscape) and (max-height: 480px) and (pointer: coarse)"))
             (not (.-fullscreenElement js/document)))
    (when-let [^js view (js/document.querySelector ".storm-view")]
      (when (.-requestFullscreen view)
        (some-> (.requestFullscreen view) (.catch (fn [_])))))))

(defn- fly!
  "Begin the stage that's waiting, once two bolts are picked."
  []
  (fill-screen!)
  (swap! !game storm/load-up @!picks))

(def key-names
  {"ArrowLeft" :left "KeyA" :left "ArrowRight" :right "KeyD" :right
   "ArrowUp" :up "KeyW" :up "Space" :fire})

(defn- typing? [^js e]
  (contains? #{"INPUT" "TEXTAREA" "SELECT"} (some-> e .-target .-tagName)))

(defn- begin!
  "Start the waiting game, or a new one once the last is over: of the same
  kind, or of `mode`."
  ([] (begin! (mode-of (game))))
  ([mode]
   (when (#{:ready :over} (:phase (game)))
     (fill-screen!)
     (reset! !paused? false)
     (when (or (= :over (:phase (game))) (not= mode (mode-of (game))))
       (reset! !game (case mode :hues (storm/in-colours cfg) :coats (storm/in-stages cfg) (storm/fresh cfg))))
     (reset! !picks [])
     (swap! !game storm/start))))

(defn- others
  "The kinds of game besides the one that's waiting or was just played."
  [g]
  (vec (remove #(= (mode-of g) (first %)) modes)))

(defn- choose! [power]
  (reset! !picks [])
  (swap! !game #(storm/next-stage cfg % power)))

(defn- choose-nth! [n]
  (when (= :between (:phase (game))) (choose! (nth (:offer (game)) n))))

(defn- toggle-pause! []
  (when (= :playing (:phase (game))) (swap! !paused? not)))

(defn- poll-pad!
  "Read the gamepad for this frame, and act on Start, A and Y as they go
  down, at time `now`."
  [now]
  (let [{was :held hold? :hold?} @!pad
        pad  (reset! !pad (when-let [p (read-pad)] (assoc p :hold? (holding? hold? (:axes p)))))
        down (fn [b] (and (contains? (:held pad) b) (not (contains? was b))))
        phase   (:phase (game))
        flying? (= :playing phase)
        loading? (= :loading phase)
        ;; a button still being pressed as the ship is lost isn't an answer
        settled? (> (- now (:over-at (game) -9999)) 1200)]
    ;; a cursor left lying on the field mustn't turn the ship whenever the
    ;; pad's at rest, so using the pad puts the mouse aside until it moves
    (when (and pad (or (seq (:held pad)) (pad-input :aim (:axes pad) #{} 0 false)))
      (reset! !mouse nil))
    (when (and (down 3) (not loading?)) (swap-sticks!))
    (cond
      (= :between phase) (cond (down 2) (choose-nth! 0) (down 1) (choose-nth! 1))
      loading? (do (doseq [[b hue] stages/pad-hues] (when (down b) (pick! hue)))
                   (when (some down [6 7 9]) (fly!)))
      (and (not flying?) settled? (down 1)) (begin! (ffirst (others (game))))
      (and (not flying?) settled? (down 2)) (begin! (first (second (others (game)))))
      (and flying? (or (down 9) (and @!paused? (down 0)))) (toggle-pause!)
      (and (not flying?) settled? (or (down 9) (down 0)))           (begin!))))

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
          (do (swap! !game #(storm/advance cfg % (asked)))
              (recur (- owed dt)))
          (reset! !clock {:last now :owed owed}))))
    (when (and (= :playing was) (= :over (:phase (game))))
      (swap! !game assoc :over-at now)
      (when (:stage (game)) (stages/keep-run! (game)))
      (when (> (:score (game)) (best (game)))
        (.setItem js/localStorage (best-key-of (game)) (:score (game)))
        (swap! !game assoc :new-best? true)))))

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
  and is a dim, hollow ring while it's spent. It's :color, or orange
  without one; with a :facing it's half amber, on that side, and half blue."
  [^js ctx px dpr {:keys [x y n mood since dir]} t {:keys [color facing]}]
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
       (set! (.-fillStyle ctx) (or color (if angry "#fff1c4" "#ffb347")))
       (set! (.-strokeStyle ctx) (or color "#ffb347"))
       (set! (.-lineWidth ctx) (* 2 dpr))
       (when-not (= :spent mood)
         (set! (.-shadowColor ctx) (or color "#ff7a2f"))
         (set! (.-shadowBlur ctx) (* r (if angry 2 1.2))))
       (.beginPath ctx)
       (if (= :lunge mood)
         (.ellipse ctx (* -0.5 r) 0 (* 1.7 r) (* 0.7 r) 0 0 (* 2 js/Math.PI))
         (.arc ctx 0 0 (max 0.5 (* r size)) 0 (* 2 js/Math.PI)))
       (if (= :spent mood)
         (do (set! (.-globalAlpha ctx) 0.5) (.stroke ctx))
         (.fill ctx))
       (when facing
         (let [a (- facing (js/Math.atan2 dy dx)) q (/ js/Math.PI 2) r (max 0.5 (* r size 1.15))]
           (set! (.-shadowBlur ctx) 0)
           (set! (.-fillStyle ctx) (:amber stages/bolt-colors))
           (.beginPath ctx) (.arc ctx 0 0 r (- a q) (+ a q)) (.fill ctx)
           (set! (.-fillStyle ctx) (:blue stages/bolt-colors))
           (.beginPath ctx) (.arc ctx 0 0 r (+ a q) (- a q)) (.fill ctx)
           (set! (.-fillStyle ctx) color)
           (.beginPath ctx) (.arc ctx 0 0 r 0 (* 2 js/Math.PI))))
       ;; a dark rim, so the colour stands out from the glow round it
       (when color
         (set! (.-shadowBlur ctx) 0)
         (set! (.-strokeStyle ctx) "#05050a")
         (.stroke ctx))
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

;; in stages the only colour a cell has is its coat's, so it's plain to see
;; what the storm is turning into
(defonce plain (delay (cells/glow "#6d7690" cells/sprite-px)))
(defonce coated (delay (update-vals stages/bolt-colors #(cells/glow % cells/sprite-px))))

(defn- draw-bonus!
  "What a chain earned beyond its cells, over where it ended, in gold, with two rings
  spreading from it."
  [^js ctx px dpr {:keys [kind x y at cells points]} t]
  (let [age (/ (- t at) 1.6)]
    (when (<= 0 age 1)
      (set! (.-strokeStyle ctx) "#ffe27a")
      (doseq [late [0 0.12] :let [a (/ (- age late) 0.5)] :when (< 0 a 1)]
        (set! (.-globalAlpha ctx) (- 1 a))
        (set! (.-lineWidth ctx) (* 6 dpr (- 1 a)))
        (.beginPath ctx)
        (.arc ctx (* px x) (* px y) (* px 0.3 (js/Math.sqrt a)) 0 (* 2 js/Math.PI))
        (.stroke ctx))
      (let [;; it pops up a little too big and settles
            big (+ 1 (* 0.5 (js/Math.pow (max 0 (- 1 (* 8 age))) 2)))
            x   (* px (max 0.2 (min 0.8 x))) y (* px (max 0.18 (min 0.9 (- y 0.07 (* 0.04 age)))))
            line (fn [text size y]
                   (set! (.-font ctx) (str "800 " (js/Math.round (* px size big)) "px system-ui, sans-serif"))
                   (.strokeText ctx text x y)
                   (.fillText ctx text x y))]
        (set! (.-globalAlpha ctx) (min 1 (* 3 (- 1 age))))
        (set! (.-textAlign ctx) "center")
        (set! (.-textBaseline ctx) "middle")
        (set! (.-lineJoin ctx) "round")
        (set! (.-strokeStyle ctx) "rgba(5,5,10,0.85)")
        (set! (.-lineWidth ctx) (* 5 dpr))
        (set! (.-fillStyle ctx) "#ffe27a")
        (line (if (= :shot kind) "ONE SHOT" "CHAIN REACTION") 0.042 y)
        (line (str cells " cells  +" points) 0.026 (+ y (* px 0.042))))
      (set! (.-globalAlpha ctx) 1.0))))

(defn- draw-hue!
  "A cell in a storm of four colours: a disc of its colour with a mark in a
  shape of its own, for eyes the colours look alike to."
  [^js ctx px dpr hue x y]
  (let [r (* px 0.0075) m (* px 0.0034) x (* px x) y (* px y)]
    (set! (.-fillStyle ctx) (stages/bolt-colors hue))
    (.beginPath ctx)
    (.arc ctx x y r 0 (* 2 js/Math.PI))
    (.fill ctx)
    (set! (.-strokeStyle ctx) "rgba(5,5,10,0.6)")
    (set! (.-lineWidth ctx) (* dpr 1.2))
    (.beginPath ctx)
    (case hue
      :amber (.arc ctx x y m 0 (* 2 js/Math.PI))
      :blue  (.rect ctx (- x m) (- y m) (* 2 m) (* 2 m))
      :pink  (do (.moveTo ctx (- x m) (- y m)) (.lineTo ctx (+ x m) (+ y m))
                 (.moveTo ctx (+ x m) (- y m)) (.lineTo ctx (- x m) (+ y m)))
      :green (do (.moveTo ctx x (- y (* 1.2 m))) (.lineTo ctx (+ x (* 1.1 m)) (+ y (* 0.8 m)))
                 (.lineTo ctx (- x (* 1.1 m)) (+ y (* 0.8 m))) (.closePath ctx)))
    (.stroke ctx)))

(defn- draw-coat!
  "The ring round a cell with a coat: bolder the thicker it is. Amber ones
  are round and blue ones square, for eyes the colours look alike to."
  [^js ctx px dpr coat x y]
  (let [k (abs coat) r (* px (+ 0.0062 (* 0.002 k)))]
    (when (> k (:coat-shows cfg))
      (set! (.-globalAlpha ctx) (min 1 (+ 0.15 k)))
      (set! (.-lineWidth ctx) (* dpr (+ 0.6 (* 1.8 k))))
      (.beginPath ctx)
      (if (pos? coat)
        (do (set! (.-strokeStyle ctx) (:amber stages/bolt-colors))
            (.arc ctx (* px x) (* px y) r 0 (* 2 js/Math.PI)))
        (do (set! (.-strokeStyle ctx) (:blue stages/bolt-colors))
            (.rect ctx (- (* px x) (* 0.9 r)) (- (* px y) (* 0.9 r)) (* 1.8 r) (* 1.8 r))))
      (.stroke ctx))))

(defn hit-look
  "How a bolt's hit is shown, by the share of its charge that got in: it
  glances off, sinks in, or neither one nor the other."
  [in]
  (cond (< in 0.7) :glance (> in 1.1) :sink :else :plain))

(defn core-look
  "A hunter's core in stages, the colours of its cells so the pilot can tell
  which bolt it calls for: {:color}, with the :facing of its amber side if it
  has one of each."
  [world {:keys [id x y]}]
  (let [{:keys [pack coat xs ys]} world
        shows (:coat-shows cfg)
        mine  (filterv #(== id (aget pack %)) (range (sim/live-count world)))
        amber (filterv #(> (aget coat %) shows) mine)
        blue  (filterv #(< (aget coat %) (- shows)) mine)
        mid   (fn [is] [(/ (reduce + (map #(sim/wrap-delta (- (aget xs %) x)) is)) (count is))
                        (/ (reduce + (map #(sim/wrap-delta (- (aget ys %) y)) is)) (count is))])
        [a b n] (map count [amber blue mine])]
    (cond (and (pos? n) (>= (min a b) (* 0.25 n)))
          (let [[ax ay] (mid amber) [bx by] (mid blue)]
            {:color "#c3cad8" :facing (js/Math.atan2 (- ay by) (- ax bx))})
          (and (>= a b) (> a (* 0.4 n))) {:color (:amber stages/bolt-colors)}
          (> b (* 0.4 n))                {:color (:blue stages/bolt-colors)}
          :else                          {:color "#c3cad8"})))

(defn- draw-hit!
  "A bolt that sinks in flashes bright and wide. One that glances off
  throws a few dull sparks back the way it came."
  [^js ctx px dpr {:keys [x y at bolt in vx vy power?]} t]
  (let [age  (/ (- t at) 0.3)
        left (- 1 age)
        x (* px x) y (* px y)]
    (when (and power? (< 0 left))
      (let [r (* px 0.1 (js/Math.sqrt (max 0 age)))]
        (set! (.-globalAlpha ctx) left)
        (.drawImage ctx (@coated bolt) (- x (* 2 r)) (- y (* 2 r)) (* 4 r) (* 4 r))
        (set! (.-strokeStyle ctx) (stages/bolt-colors bolt))
        (set! (.-lineWidth ctx) (* 5 dpr left))
        (.beginPath ctx)
        (.arc ctx x y r 0 (* 2 js/Math.PI))
        (.stroke ctx)))
    (when (< 0 left)
      (case (hit-look in)
        :sink
        (let [r (* px 0.055 (+ 0.5 (* 0.5 (js/Math.sqrt (max 0 age)))))]
          (set! (.-globalAlpha ctx) left)
          (.drawImage ctx (@coated bolt) (- x (* 2 r)) (- y (* 2 r)) (* 4 r) (* 4 r))
          (set! (.-strokeStyle ctx) "#ffffff")
          (set! (.-lineWidth ctx) (* 3 dpr left))
          (.beginPath ctx)
          (.arc ctx x y r 0 (* 2 js/Math.PI))
          (.stroke ctx))
        :glance
        (let [back (js/Math.atan2 (- vy) (- vx))
              d    (* px 0.05 (js/Math.sqrt (max 0 age)))]
          (set! (.-globalAlpha ctx) (* 0.9 left))
          (set! (.-strokeStyle ctx) (stages/bolt-colors bolt))
          (set! (.-lineWidth ctx) (* 2 dpr))
          (.beginPath ctx)
          (doseq [a [-0.9 -0.35 0.35 0.9] :let [c (js/Math.cos (+ back a)) s (js/Math.sin (+ back a))]]
            (.moveTo ctx (+ x (* d c)) (+ y (* d s)))
            (.lineTo ctx (+ x (* (+ d (* px 0.014)) c)) (+ y (* (+ d (* px 0.014)) s))))
          (.stroke ctx))
        nil)
      (set! (.-globalAlpha ctx) 1.0))))

(defn- draw-ship! [^js ctx px dpr {:keys [ship touching stage loaded phase] :as g} {:keys [thrust move]} t lead]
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
       ;; the bolt that's loaded, on its nose
       (when stage
         (set! (.-fillStyle ctx) (stages/bolt-colors loaded))
         (.beginPath ctx)
         (.arc ctx (* 0.35 r) 0 (* 0.32 r) 0 (* 2 js/Math.PI))
         (.fill ctx))
       ;; a power shot building: an arc closes round the ship, and once it's
       ;; ready the whole ring glows
       (let [part (storm/brewed (storm/tuned cfg g) g)]
         (when (and (= :playing phase) (pos? part))
           (set! (.-strokeStyle ctx) (if (= 1.0 part) "#ffffff" (stages/bolt-colors loaded)))
           (set! (.-lineWidth ctx) (* (if (= 1.0 part) 3 2) dpr))
           (when (= 1.0 part)
             (set! (.-shadowColor ctx) (stages/bolt-colors loaded))
             (set! (.-shadowBlur ctx) (* 0.8 r)))
           (.beginPath ctx)
           (.arc ctx 0 0 (* 1.7 r) (* -1 js/Math.PI part) (* js/Math.PI part))
           (.stroke ctx)))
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

(defn- draw! [^js canvas {:keys [world bolts blasts weather forecast phase chain hunters lure stage hues?] :as g} lead asked]
  (let [ctx  (.getContext canvas "2d")
        px   (.-width canvas)
        dpr  (or js/window.devicePixelRatio 1)
        lead (if (= :playing phase) lead 0)
        t    (+ (storm/clock g) lead)
        size (* px cell-size)
        {:keys [xs ys vxs vys types charged lit pack dazed coat]} world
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
            (cond
              hues?
              ;; painted over each other rather than added up, or a body's
              ;; colours would burn out to white where it's packed
              (do (set! (.-globalCompositeOperation ctx) "source-over")
                  (draw-hue! ctx px dpr (nth creatures/hues (aget types i)) x y)
                  (set! (.-globalCompositeOperation ctx) "lighter"))
              stage
              ;; fainter, or a clump burns out to white and hides its colour
              (let [c (aget coat i) k (min 1 (* 1.3 (abs c))) a (* 0.6 (.-globalAlpha ctx))]
                (set! (.-globalAlpha ctx) (* a (- 1 (* 0.8 k))))
                (stamp @plain x y size)
                (set! (.-globalAlpha ctx) (* a k))
                (stamp (@coated (if (pos? c) :amber :blue)) x y size))
              :else (stamp (nth sprites (aget types i)) x y size))
            (when-let [red (rage (aget pack i))]
              (set! (.-globalAlpha ctx) (cond hues? (* 0.12 red) stage (* 0.3 red) :else red))
              (stamp @ember x y (* size 1.35)))
            ;; the echo's are pale
            (when (neg? (aget pack i))
              (set! (.-globalAlpha ctx) 0.5)
              (stamp @spark x y (* size 0.9)))
            (when (> q 0.04)
              (set! (.-globalAlpha ctx) (* (if hues? 0.3 0.8) q))
              (stamp @spark x y (* size (+ 0.7 (* 0.5 q)))))
            (when (and stage (not hues?)) (draw-coat! ctx px dpr (aget coat i) x y))))))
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
    (doseq [{:keys [x y at kind bolt in] :as b} blasts
            :let [age (/ (- t at) 0.3) soak? (= :soak kind)] :when (and (not= :down kind) (< age 1)
                                                                        (or (not stage) (not soak?) (= :plain (hit-look in)) (draw-hit! ctx px dpr b t)))]
      (set! (.-strokeStyle ctx) (str "rgba(" (if (and stage soak? (= :amber bolt)) "255,190,80," "170,225,255,") (* (- 1 age) (if soak? 0.7 0.22)) ")"))
      (set! (.-lineWidth ctx) (* 2 dpr))
      (.beginPath ctx)
      (.arc ctx (* px x) (* px y)
            (* px (if soak? (* (:soak cfg) (- 1 age)) (* (:blast-push cfg) (js/Math.sqrt (max 0 age)))))
            0 (* 2 js/Math.PI))
      (.stroke ctx))
    (set! (.-lineCap ctx) "round")
    (doseq [[color some-bolts] (if stage
                                 (map (fn [[k v]] [(stages/bolt-colors k) v]) (group-by :kind (remove :power? bolts)))
                                 [["#c8f0ff" bolts]])
            ;; the stronger, the thicker and brighter
            [strength some-bolts] (group-by :strength some-bolts)]
      (set! (.-strokeStyle ctx) color)
      (set! (.-globalAlpha ctx) (min 1 (* 0.8 strength)))
      (set! (.-lineWidth ctx) (* (if stage 3.2 2.5) strength strength dpr))
      (.beginPath ctx)
      (doseq [{:keys [x y vx vy]} some-bolts
              :let [x (+ x (* lead vx)) y (+ y (* lead vy))]]
        (.moveTo ctx (* px x) (* px y))
        (.lineTo ctx (* px (- x (* 0.018 vx))) (* px (- y (* 0.018 vy)))))
      (.stroke ctx))
    (set! (.-globalAlpha ctx) 1.0)
    ;; a power shot: a white-hot ball in its colour's glow
    (doseq [{:keys [x y vx vy kind]} (filter :power? bolts)
            :let [x (+ x (* lead vx)) y (+ y (* lead vy))]]
      (stamp (@coated kind) x y (* px 0.11))
      (stamp @spark x y (* px 0.06)))
    (set! (.-globalCompositeOperation ctx) "source-over")
    (when (and lure (< t (:until lure))) (draw-lure! ctx px dpr lure t))
    (doseq [h hunters] (draw-core! ctx px dpr h t (cond hues? {:color "#f4f6ff"} stage (core-look world h))))
    ;; the ship blinks while nothing can hurt it, and is gone once it's lost
    (when (and (not= :loading phase) (not (and (= :over phase) (not (:won? g))))
               (or (not= :playing phase) (> t (:grace cfg)) (< (mod t 0.3) 0.2)))
      (draw-ship! ctx px dpr g asked t lead))
    ;; its count gives way to what it earned
    (when-not (>= (:at (:bonus g) -1) (:at chain)) (draw-chain! ctx px chain t))
    (when-let [b (:bonus g)] (draw-bonus! ctx px dpr b t))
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
                       (poll-pad! now)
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
                        "Enter" (when (not= :playing (:phase (game)))
                                  (.preventDefault e)
                                  (if (= :loading (:phase (game))) (fly!) (begin!)))
                        "KeyP"  (toggle-pause!)
                        "KeyE"  (swap-bolt!)
                        ("Digit1" "Digit2" "Digit3" "Digit4")
                        (let [n (dec (js/Number (subs (.-code e) 5)))]
                          (if (= :loading (:phase (game)))
                            (pick! (nth creatures/hues n))
                            (when (< n 2) (choose-nth! n))))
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

(defui bar
  "A meter. One that's :graded shows its colour deepening along its length,
  as what it measures gets stronger, and :over (0 to 1) fills it again, in
  white, once it's full."
  [{:keys [label value top kind graded? over]}]
  ($ :div {:class (str "storm-bar " kind)}
     ($ :span label)
     ($ :div {:role "meter" :aria-label label :aria-valuemin 0 :aria-valuemax top :aria-valuenow (js/Math.round value)}
        (if graded?
          ($ :i {:class "graded" :style {:clip-path (str "inset(0 " (* 100 (- 1 (/ value top))) "% 0 0)")}})
          ($ :i {:style {:width (str (* 100 (/ value top)) "%")}}))
        (when (and over (pos? over))
          ($ :i {:class (str "over" (when (= 1.0 over) " ready")) :data-testid "storm-over" :style {:width (str (* 100 over) "%")}})))))

(defui sky
  "What the weather is, or what's on its way."
  [{:keys [g]}]
  (let [{:keys [weather forecast]} g
        {:keys [kind from at]} (or forecast weather)
        {:keys [label say wind]} (storm/spells kind)
        ;; a creature stays for a while, and more of them come
        label (if (and forecast (:hues? g) (= kind (:kind weather))) (str "More " (str/lower-case label)) label)
        label (if wind (str label " from the " (first (storm/compass from))) label)]
    ($ :div {:class (str "storm-sky" (when forecast " coming")) :role "status" :data-testid "storm-sky"}
       (if forecast
         ($ :<> ($ :b label) (str " in " (js/Math.ceil (- at (storm/clock g)))))
         ($ :<> ($ :b label) (str " · " say))))))

(defui cover
  "What's over the field when nobody is flying."
  [{:keys [g paused?]}]
  (let [over?    (= :over (:phase g))
        stages?  (some? (:stage g))
        hues?    (:hues? g)
        between? (= :between (:phase g))
        pad?     (some? @!pad)
        last?    (and between? (= (inc (:stage g)) (count storm/stages)))]
    ($ :div {:class (str "storm-cover" (cond (and over? stages?) " after" (= :loading (:phase g)) " loading")) :data-testid "storm-cover"}
       ($ :h2 (cond paused? "Paused" (= :loading (:phase g)) (str "Stage " (:stage g) ": pick two bolts") between? (str "Stage " (:stage g) " cleared") (not over?) "Storm" (:won? g) "You made it through" :else "The cells got you"))
       (cond
         paused? nil
         between?
         ($ :<>
            ($ :p (str "Take one. " (if last? "The last stage is next." "Two stages to go.")))
            ($ stages/choices {:g g :pad? pad? :choose! choose!}))
         (= :loading (:phase g)) ($ stages/loadout {:g g :picks @!picks :pad? pad? :pick! pick! :fly! fly!})
         over?
         ($ :<>
            ($ :p {:class "storm-score"} (:score g))
            ($ :p (cond (:new-best? g) "Your best yet" (pos? (best g)) (str "Your best: " (best g)) :else nil))
            ($ :p {:class "muted"} (str (:burst g) " cells burst, longest chain " (:best-chain g) ", hunters down " (:downed g)
                                        (when hues? (str ", chain reactions " (:reactions g 0) ", one-shots " (:one-shots g 0) " of " (:power-shots g 0) " power shots"))))
            (cond hues? ($ stages/colours-after {:g g}) stages? ($ stages/aftermath {:g g})))
         :else
         ($ :<>
            ($ :p "The cells sting, and they can smell you. Shoot a clump until it goes critical and it all goes. When a ring closes in on a glowing core, get out of its way.")
            ($ :p ($ :b "Four colours: ") "pick two bolts for each stage and hit the parts that match. Leave the meter full for a moment to load a power shot.")
            ($ :p ($ :b "Three stages: ") "two bolts, amber and blue. " ($ :b "Fly: ") (str "one long storm, " (mm-ss (:run-seconds cfg)) "."))
            (when @!pad
              ($ :p {:data-testid "storm-pad-help"} "Gamepad: triggers and bumpers fire. In three stages the right ones fire amber, the left ones blue; in four colours, the two you pick."))
            ($ :p {:class "muted storm-for-touch"} "Left thumb flies. Right thumb aims, and fires when you push out. Ease back to recharge; ease back and push again quickly to swap bolts.")
            ($ :p {:class "muted storm-for-keys"} "Mouse: point to aim, left button fires, right button thrusts. Or arrows or WAD and space. E swaps bolts. P pauses.")))
       (when (and pad? (not between?) (not= :loading (:phase g)) (not (and over? stages?)))
         (let [[label say] (stick-ways @!sticks)]
           ($ :p {:class "muted" :data-testid "storm-sticks"}
              ($ :b (str "Sticks: " label)) (str ". " say " Y swaps."))))
       (when-not (or between? (= :loading (:phase g)))
         ($ :div {:class "storm-goes"}
            ($ :button {:class "storm-go" :data-testid "storm-go"
                        :on-click #(if paused? (reset! !paused? false) (begin!))}
               (str (cond paused? "Carry on" over? "Again" stages? (some (fn [[m label]] (when (= m (mode-of g)) label)) modes) :else "Fly") (when (and pad? (not paused?)) " (A)")))
            (when-not paused?
              (for [[[mode label] id b] (map vector (others g) ["storm-go-other" "storm-go-third"] ["B" "X"])]
                ($ :button {:key (name mode) :class "storm-go other" :data-testid id :on-click #(begin! mode)}
                   (str label (when pad? (str " (" b ")")))))))))))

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
                                   (or (.closest (.-target e) ".storm-thumb-swap")
                                       (not (.closest (.-target e) "button, .storm-log"))))
                          ;; swapped here, as a second finger never makes a
                          ;; click; the thumb then goes on to aim
                          (when (.closest (.-target e) ".storm-thumb-swap") (swap-bolt!))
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
                            (let [[x y] (at e)]
                              (let [pumps #(get-in % [k :pumps] 0)
                                    [was is] (swap-vals! !thumbs update k drag-to x y (js/performance.now))]
                                (when (and (= :aim k) (> (pumps is) (pumps was)))
                                  (swap-bolt!)
                                  ;; a tick under the thumb, on phones that can
                                  (when (and (:stage (game)) (.-vibrate js/navigator)) (.vibrate js/navigator 15))))))))
     :on-pointer-up up
     :on-pointer-cancel up
     :on-lost-pointer-capture up}))

(defui storm-page []
  (let [g       (use-game)
        paused? @!paused?
        ref     (uix/use-ref nil)
        thumbs  @!thumbs
        playing? (= :playing (:phase g))
        stage   (:stage g)
        tuned   (storm/tuned cfg g)]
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
             ($ bar {:label "Hull" :value (:health g) :top (:health tuned)
                     :kind (if (< (:health g) 30) "hull low" "hull")})
             ($ bar {:label "Bolts" :value (:charge g) :top (:charge tuned)
                     :graded? (some? (:strength tuned)) :over (storm/brewed tuned g)
                     :kind (str "bolts" (when stage (str " " (name (:loaded g)))))})
             (when stage
               ($ :button {:class (str "storm-swap " (name (:loaded g))) :data-testid "storm-swap" :title "Swap bolts (E)" :disabled (not playing?)
                           :on-click (fn [^js e] (swap-bolt!) (.blur (.-currentTarget e)))} (name (:loaded g))))
             (when stage ($ :span {:class "storm-num" :data-testid "storm-stage"} (str stage "/" (count storm/stages))))
             ($ :span {:class "storm-num" :title "Time left"} (mm-ss (- (:run-seconds tuned) (storm/clock g))))
             ($ :span {:class "storm-num" :title "Score" :data-testid "storm-score"} (:score g))
             ($ :button {:class "storm-pause" :aria-label "Pause" :disabled (not playing?)
                         :on-click (fn [^js e] (toggle-pause!) (.blur (.-currentTarget e)))} "Ⅱ"))
          ($ :div {:class "storm-box"}
             ($ field)
             (when playing? ($ sky {:g g}))
             (when (or paused? (not playing?)) ($ cover {:g g :paused? paused?})))
          (when (and playing? (not paused?))
            ($ :div {:class "storm-pad muted"} ($ :span "fly") ($ :span "aim; push out to fire"))))
       ($ storm-log/panel {:flying? (and playing? (not paused?))})
       (when (and stage playing? (not paused?))
         (let [[a b] (carried g)
               on    (:loaded g)]
           ;; the keyboard has E and the button by the meters for this
           ($ :button {:class (str "storm-thumb-swap " (name on)) :data-testid "storm-thumb-swap" :tab-index -1
                       :aria-label (str "Swap bolts: " (name on) " is loaded")}
              ($ :b (name on))
              ($ :i {:class (name (if (= on a) b a))}))))
       (for [[k {:keys [x0 y0 x y far?]}] thumbs]
         ($ :div {:key (name k) :class (str "storm-stick " (name k) (when far? " far") (when stage (str " " (name (:loaded g))))) :style {:left x0 :top y0}}
            ($ :i {:style {:transform (str "translate(" (- x x0) "px," (- y y0) "px)")}}))))))

(defn ^:export debug
  "For the browser scripts: the numbers of the game, and where its cells
  are."
  []
  (let [{:keys [world] :as g} (game)
        n (sim/live-count world)]
    (clj->js (-> (dissoc g :world)
                 (assoc :cells n :clock (storm/clock g) :types (vec (take n (:types world)))
                        :xs (vec (take n (:xs world)))                         :ys (vec (take n (:ys world)))
                        :coats (vec (take n (:coat world))) :packs (vec (take n (:pack world))))))))

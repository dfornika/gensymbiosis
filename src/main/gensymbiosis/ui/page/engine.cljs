(ns gensymbiosis.ui.page.engine
  "What the canvas page keeps and draws itself: which world it shows, the
  player's side, orders and building, the floor of the world in view, and
  a layer of dust drifting over it. The robots and their battles come
  from the server (gensymbiosis.ui.page.battlefield).

  The dust is only for looks. It lives in this page alone: the server
  never hears of it, nothing keeps it, and it does nothing to the battle."
  (:require [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.page.art :as art :refer [hsl]]
            [gensymbiosis.ui.page.battlefield :as battlefield]))

;; How the engine reaches the server; gensymbiosis.ui.page.wire fills it in
;; ({:carry :card :view :side :order :build :unbuild :power :spin}).
(defonce !link (atom {}))

(defn- link! [k & args]
  (when-let [f (get @!link k)] (apply f args)))

(def background (hsl 235 0.35 0.06))

(defonce !census (atom nil))

(defn set-census!
  "The server's latest count of its world of hosts and viruses."
  [c]
  (reset! !census c))

(defonce !environments (atom nil))

(defn set-environments!
  "The server's latest view of its environments: {:canvas id :links [...]
  :envs [{:id :about :census :history :strains :top ...}]}."
  [v]
  (reset! !environments v))

(defn canvas-env
  "The environment the server's canvas shows when the page picks none."
  []
  (or (:canvas @!environments) "home"))

;; A world to open the Galaxy screen on: the canvas's Environments panel
;; sets it, and the app switches to the Galaxy when it changes.
(defonce !open-galaxy (atom nil))

(defn open-galaxy!
  "Open the Galaxy screen on world `id`."
  [id]
  (reset! !open-galaxy nil)
  (reset! !open-galaxy id))

(def looking-key "gensymbiosis-looking-at")

;; The environment whose battlefield this page shows, if the player picked
;; one; nil follows the canvas.
(defonce !looking (atom (when (exists? js/localStorage)
                           (let [v (.getItem js/localStorage looking-key)] (when (seq v) v)))))

(defn shown-env
  "The environment whose battlefield this page shows."
  []
  (or @!looking (canvas-env)))

(defn station?
  "Is this page showing the home station?"
  []
  (= "home" (shown-env)))

(defn look-at!
  "Show environment `id`'s battlefield on this page (nil: whatever the
  canvas shows), and tell the server."
  [id]
  (let [id (when (and id (not= id (canvas-env))) id)]
    (when (not= id @!looking)
      (when (exists? js/localStorage)
        (if id
          (.setItem js/localStorage looking-key id)
          (.removeItem js/localStorage looking-key)))
      (reset! !looking id)
      (battlefield/reset-field!))
    (link! :view id)))

;; Sides (gensymbiosis.sides): {:side faction-or-nil :can bool
;; :sides [{:id :players}] :suggest id}, as the server last said.
(defonce !side (atom nil))

(def player-key "gensymbiosis-player")

(defn player-id
  "An id for this browser, made once and kept, so a server without sign-in
  can remember which side it picked."
  []
  (when (exists? js/localStorage)
    (or (not-empty (.getItem js/localStorage player-key))
        (let [id (str "page-" (.toString (js/Math.floor (* (js/Math.random) 1e12)) 36)
                      (.toString (js/Date.now) 36))]
          (.setItem js/localStorage player-key id)
          id))))

(defn pick-side!
  "Play for faction `id`, and go and watch its world."
  [id]
  (link! :side id)
  (look-at! id))

;; Orders: the mode the picked robots were last given, and how many took
;; the last order ({:mode kw :took n}).
(defonce !squad (atom {:mode :guard}))

(defn side-index
  "Your side's faction number (gensymbiosis.battle/faction-index), or nil."
  []
  (when-let [side (:side @!side)]
    (let [i (.indexOf (clj->js places/ids) side)] (when-not (neg? i) i))))

(defn select-in!
  "Pick your robots inside the box between world points a and b (pixels,
  as the stage gives them). Returns how many."
  [a b]
  (when-let [i (side-index)]
    (let [box [(/ (:x a) (:width a)) (/ (:y a) (:height a)) (/ (:x b) (:width b)) (/ (:y b) (:height b))]]
      (count (reset! battlefield/!selected (battlefield/mine-in i box))))))

(defn order!
  "Give the picked robots an order: `mode` (:hold :guard :swarm :hunt, or
  :free to let them go), at the spot [x y] (0-1) or where they are."
  ([mode] (order! mode (when (= mode :swarm) (battlefield/middle-of @battlefield/!selected))))
  ([mode [x y :as spot]]
   (let [ids @battlefield/!selected]
     (when (seq ids)
       (when-not (= mode :free) (swap! !squad assoc :mode mode))
       (link! :order (vec ids) mode (when spot x) (when spot y))
       (when (= mode :free) (reset! battlefield/!selected #{}))
       true))))

(defn raid!
  "Send the picked robots through your gate to planet `to`, to hunt there."
  [to]
  (let [ids @battlefield/!selected]
    (when (seq ids)
      (link! :order (vec ids) :raid nil nil to)
      (reset! battlefield/!selected #{})
      true)))

(defn rival-planets
  "The planets your side could build a gate to: rivals' planets it has no
  gate to yet, as ids."
  [fi]
  (let [side (:side @!side)
        have (set (map first (battlefield/own-gates fi)))]
    (for [{:keys [id backdrop]} places/places
          :when (and backdrop (not= :station backdrop) (not= id side) (not (have id)))]
      id)))

(defn send-to!
  "A tap at world point `at` with robots picked: send them there, in the
  last mode given (hunters go and guard it). True if they were sent."
  [{:keys [x y width height]}]
  (when (seq @battlefield/!selected)
    (let [mode (:mode @!squad)]
      (order! (if (= mode :hunt) :guard mode) [(/ x width) (/ y height)]))))

;; Building (gensymbiosis.battle/build): what a tap builds on your own
;; world, if anything (:turret :wall or :remove), and what the server
;; last said ({:ok :error}).
(defonce !build (atom {:tool nil}))

(def build-costs
  "Energy each build costs (gensymbiosis.battle/build-kinds)."
  {:turret 40 :wall 15 :power 20 :gate 40})

(defn own-world?
  "Is this page looking at its side's own world?"
  []
  (let [side (:side @!side)]
    (and side (= side (shown-env)))))

(defonce ^{:doc "The flywheel as the server last said: {:took :given :left
  :cool-s :battery :cap :why :error :at}, and :open? while its panel shows."}
  !spin (atom {:open? false}))

(defn spun!
  "What the server said about a spin."
  [m]
  (swap! !spin merge m {:at (js/Date.now)}))

(defn spin!
  "Offer `energy` from the flywheel to your side's battery (0 asks how
  things stand)."
  [energy]
  (link! :spin energy))

(defn build-at!
  "A tap at world point `at` with a build tool picked: build there, or
  take down your nearest build. True if it did anything."
  [{:keys [x y width height]}]
  (when-let [tool (and (own-world?) (:tool @!build))]
    (let [fx (/ x width) fy (/ y height)]
      (case tool
        :remove (when-let [id (battlefield/own-build-near (side-index) fx fy)]
                  (link! :unbuild id)
                  true)
        :power  (when-let [to (battlefield/own-gate-near (side-index) fx fy)]
                  (link! :power to)
                  true)
        :gate   (when-let [to (:gate-to @!build)]
                  (link! :build :gate fx fy to)
                  (swap! !build assoc :gate-to nil)
                  true)
        (do (link! :build tool fx fy) true)))))


;; ---------------------------------------------------------------------------
;; Dust
;;
;; A speck is {:x :y :vx :vy :r :a :phase}, with x and y from 0 to 1 across
;; the world. Specks drift slowly, sway a little, and wrap round the
;; edges. A tap stirs the specks near it.

(def dust-count "Specks of dust over the canvas." 70)
(def dust-colour (hsl 200 0.25 0.8))

;; {:t seconds :specks [...]}
(defonce !dust (atom nil))

(defn- speck []
  (let [a (* 2 js/Math.PI (rand))
        v (+ 0.004 (rand 0.012))]
    {:x (rand) :y (rand) :vx (* v (js/Math.cos a)) :vy (* v (js/Math.sin a))
     :r (+ 0.6 (rand 1.2)) :a (+ 0.08 (rand 0.22)) :phase (rand 6.28)}))

(defn start!
  "Fill the canvas with dust once per page load."
  []
  (when-not @!dust
    (reset! !dust {:t 0 :specks (vec (repeatedly dust-count speck))})))

(defn reset-here!
  "Fresh dust, in this page only."
  []
  (reset! !dust {:t 0 :specks (vec (repeatedly dust-count speck))}))

(defn- wrap [v] (- v (js/Math.floor v)))

(def ^:private settle
  "How quickly a stirred speck slows back to a drift, per second."
  0.6)

(defn- drift [{:keys [x y vx vy phase] :as s} t dt]
  (let [calm (+ 0.004 0.012)
        v    (js/Math.hypot vx vy)
        k    (if (> v calm) (max (/ calm v) (- 1 (* settle dt))) 1)
        sway (* 0.003 (js/Math.sin (+ phase (* 0.7 t))))]
    (assoc s :x (wrap (+ x (* dt (+ (* k vx) sway))))
             :y (wrap (+ y (* dt (* k vy))))
             :vx (* k vx) :vy (* k vy))))

(defn step!
  "Move the dust on by dt seconds."
  [dt]
  (start!)
  (swap! !dust (fn [{:keys [t specks]}]
                 (let [t (+ t dt)]
                   {:t t :specks (mapv #(drift % t dt) specks)}))))

(defn tap!
  "A tap at x, y (world pixels) on nothing else stirs the dust near it.
  True if any speck moved."
  [{:keys [x y width height]}]
  (start!)
  (let [fx (/ x width) fy (/ y height)
        n  (volatile! 0)]
    (swap! !dust update :specks
           (fn [ss]
             (mapv (fn [{sx :x sy :y :as s}]
                     (let [dx (- sx fx) dy (- sy fy)
                           d  (js/Math.hypot dx dy)]
                       (if (< 0.0001 d 0.15)
                         (do (vswap! n inc)
                             (let [push (* 0.25 (- 1 (/ d 0.15)))]
                               (-> s (update :vx + (* push (/ dx d))) (update :vy + (* push (/ dy d))))))
                         s)))
                   ss)))
    (pos? @n)))

;; ---------------------------------------------------------------------------
;; Drawing

(defn floor-sprite
  "Environment `env`'s floor as a sprite shape covering a world `width` by
  `height` drawn at `pixel` CSS pixels a canvas pixel. The floor's picture
  has a largest size (sprites/backdrop), so on a big world it is
  stretched to cover it all: the station's walls have to land where the
  server's are (gensymbiosis.life.station)."
  [env width height pixel]
  (let [sprite (art/backdrop-of env (js/Math.ceil (/ width pixel)) (js/Math.ceil (/ height pixel)))]
    {:shape :sprite :layer :back :x 0 :y 0
     :scale (/ width pixel (:w sprite)) :scale-y (/ height pixel (:h sprite))
     :sprite sprite}))

(defn- draw-floor
  "The environment's floor (in pixel mode) and its food bloom, if any."
  [width height pixel]
  (let [env  (shown-env)
        pic  (some #(when (= env (:id %)) (:bloom %)) (:envs @!environments))]
    (cond-> []
      (> pixel 1)
      (conj (floor-sprite env width height pixel))
      (string? pic)
      (conj {:shape :sprite :layer :back :x 0 :y 0 :alpha 0.35
             :scale (/ width 32 pixel) :sprite (art/bloom-of pic)}))))

(defn- draw-dust
  "Each speck a soft dot, or one canvas pixel in pixel mode, twinkling a
  little."
  [width height pixel]
  (let [{:keys [t specks]} @!dust]
    (mapv (fn [{:keys [x y r a phase]}]
            (let [alpha (* a (+ 0.75 (* 0.25 (js/Math.sin (+ phase (* 1.3 t))))))]
              (if (> pixel 1)
                (let [s (* pixel (if (> r 1.4) 2 1))]
                  {:shape :rect :x (- (* x width) (/ s 2)) :y (- (* y height) (/ s 2)) :w s :h s
                   :color dust-colour :alpha alpha})
                {:shape :circle :x (* x width) :y (* y height) :r r :color dust-colour :alpha alpha})))
          specks)))

(defn frame!
  "One frame: drift the dust, then draw. Returns {:shapes [...]
  :background colour}."
  [{:keys [dt width height pixel]}]
  (let [pixel (or pixel 1)]
    (step! dt)
    {:shapes     (into (draw-floor width height pixel) (draw-dust width height pixel))
     :background background}))

;; ---------------------------------------------------------------------------
;; For the browser tests

(defn counts
  "How many specks of dust there are, and where the server's robots are."
  []
  {:dust   (count (:specks @!dust))
   :robots (mapv (fn [[_ x y]] [x y]) (battlefield/positions))
   :errors []
   :census (some? @!census)})

;; ---------------------------------------------------------------------------
;; Picking a robot

;; The robot whose profile is open: {:eid id} or nil.
(defonce !picked (atom nil))

(def pick-radius
  "How close to a robot's middle a click picks it, in pixels."
  24)

;; A robot being carried: {:id :sent-at ms :moved? bool}.
(defonce !carry (atom nil))

(defn pick-robot!
  "Open the profile of the server's robot at x, y, if there is one, and
  take hold of it, so dragging carries it. Returns true when a robot was
  picked."
  [at]
  (when-let [id (battlefield/pick at pick-radius)]
    (reset! !picked {:eid id})
    (reset! !carry {:id id :sent-at 0 :moved? false})
    true))

(defn carrying? [] (some? @!carry))

(def carry-every-ms
  "How often a carried robot's place goes to the server."
  100)

(defn carry!
  "Pointer moved to x, y (world pixels) while holding a robot: it comes
  along, here at once and on the server every carry-every-ms."
  [{:keys [x y width height]}]
  (when-let [{:keys [id sent-at]} @!carry]
    (let [fx (max 0.02 (min 0.98 (/ x width)))
          fy (max 0.02 (min 0.98 (/ y height)))
          now (js/Date.now)]
      (battlefield/hold! id fx fy)
      (swap! !carry assoc :moved? true :at [fx fy])
      (when (>= (- now sent-at) carry-every-ms)
        (swap! !carry assoc :sent-at now)
        (link! :carry id fx fy false)))))

(defn put-down!
  "Let go of a carried robot, where it is. (On the station the server
  keeps it off the walls.)"
  []
  (when-let [{:keys [id moved? at]} @!carry]
    (reset! !carry nil)
    (battlefield/hold! nil 0 0)
    (when (and moved? at)
      (link! :carry id (first at) (second at) true))
    moved?))

(defn grab-gate!
  "Take hold of your gate end at world point `at`, if one you can move is
  there (not your gate to the station), so dragging moves it. True if
  one was taken."
  [{:keys [x y width height]}]
  (when-let [id (battlefield/movable-gate-near (side-index) (/ x width) (/ y height))]
    (reset! battlefield/!gate-drag {:id id :moved? false})
    true))

(defn dragging-gate? [] (some? @battlefield/!gate-drag))

(defn drag-gate!
  "Pointer moved to x, y (world pixels) while holding a gate end: it
  comes along, here only until it's let go."
  [{:keys [x y width height]}]
  (when @battlefield/!gate-drag
    (swap! battlefield/!gate-drag assoc :moved? true
           :at [(max 0.02 (min 0.98 (/ x width))) (max 0.02 (min 0.98 (/ y height)))])))

(defn drop-gate!
  "Let go of a gate end: it moves there, if it moved (the server says
  whether it can, and takes the energy). True if it moved."
  []
  (when-let [{:keys [id moved? at]} @battlefield/!gate-drag]
    (reset! battlefield/!gate-drag nil)
    (when (and moved? at)
      (link! :move-gate id (first at) (second at))
      true)))

(defn ask-card!
  "Ask the server for robot `id`'s gene card; it lands in
  gensymbiosis.ui.page.battlefield/!cards."
  [id]
  (link! :card id))

(defn picked-organism
  "The picked robot's organism map as the server last sent it, or nil once
  it has gone."
  [eid]
  (battlefield/organism eid))

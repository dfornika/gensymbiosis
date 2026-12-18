(ns gensymbiosis.ui.page.flywheel
  "The flywheel: a wheel on the canvas page that players spin with a
  swipe, a flick, a drag or the mouse wheel, topping up their side's store
  of energy (gensymbiosis.battle/spin), which building, charging gates and
  moving them draw from. It keeps turning after a flick and slows down; the
  faster it turns, the more energy it makes, up to what the server takes
  from one player a second. The server also stops a player's wheel for a
  while once they've given a turret and a half's worth, which takes about
  a minute of steady spinning: the wheel slows fast, so you have to keep
  at it."
  (:require [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.eva :as eva]
            [gensymbiosis.ui.galaxy :as galaxy]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.hooks :as hooks]
            [gensymbiosis.ui.page.sound :as sound]
            [uix.core :as uix :refer [defui $]]
            ["eva-ui" :as eva-ui]))

;; ---------------------------------------------------------------------------
;; The wheel's physics, in radians and seconds

(def friction
  "How fast the wheel slows: its speed falls by this share a second.
  A flick alone makes only a couple of seconds' worth."
  0.9)

(def top-rate
  "The most energy a second the wheel makes; the server takes no more
  than this from one player (gensymbiosis.battle/flywheel :rate)."
  1.0)

(def full-speed
  "The speed (radians a second) at which the wheel makes top-rate: about
  three turns a second."
  20.0)

(def max-speed "The fastest the wheel turns." 40.0)

(defn rate
  "Energy a second at speed `omega`: rises with speed, fastest at first,
  up to top-rate."
  [omega]
  (let [s (min 1 (/ (js/Math.abs omega) full-speed))]
    (* top-rate (js/Math.sqrt s))))

(defn coast
  "The wheel `w` ({:angle :omega :made}) after `dt` seconds on its own:
  turning, slowing, and making energy (:made adds up)."
  [{:keys [angle omega made] :as w} dt]
  (let [omega' (* omega (js/Math.exp (- (* friction dt))))
        omega' (if (< (js/Math.abs omega') 0.3) 0 omega')
        mean   (/ (+ omega omega') 2)]
    (assoc w :angle (+ angle (* mean dt)) :omega omega' :made (+ (or made 0) (* (rate mean) dt)))))

(defn clamp-speed [omega] (max (- max-speed) (min max-speed omega)))

(defn angle-at
  "The angle of point x, y around the centre cx, cy."
  [cx cy x y]
  (js/Math.atan2 (- y cy) (- x cx)))

(defn turned
  "The smallest turn from angle a to angle b."
  [a b]
  (let [d (- b a)]
    (- d (* 2 js/Math.PI (js/Math.round (/ d (* 2 js/Math.PI)))))))

;; ---------------------------------------------------------------------------
;; The panel

(def send-every-ms "How often the energy made goes to the server." 500)

(defn battery-rows
  "Side `side`'s battery in the galaxy's samples, the last `n`."
  [{:keys [every-s points]} side n]
  (let [ps (vec (take-last n points))
        k  (count ps)]
    (vec (map-indexed (fn [i p] {"t" (galaxy/ago i k every-s) "battery" (get-in p [:battery side] 0)}) ps))))

(defui battery-chart [{:keys [side]}]
  (let [view (hooks/use-atom engine/!environments)
        rows (battery-rows (:galaxy view) side 18)]
    ($ :div {:class "flywheel-chart" :data-testid "flywheel-chart"}
       (if (< (count rows) 2)
         ($ :p {:class "galaxy-wait"} "STORE · a sample every ten seconds")
         ($ eva-ui/EvaBarChart
            (clj->js {:data rows :xKey "t" :series [{:key "battery" :label "Store" :tone "mint"}]
                      :axes true :height 110
                      ;; Small numbers keep a decimal, so the axis doesn't
                      ;; read 2, 2, 1, 1, 0.
                      :formatY (fn [v] (if (< (js/Math.abs v) 10) (.toFixed v 1) (str (js/Math.round v))))
                      :title (str "STORE · " (.toUpperCase (places/name-of side)))
                      :titleJp "蓄電" :description "your side's store, the last three minutes"}))))))

(defn- vibrate! [ms]
  (try (when (.-vibrate js/navigator) (.vibrate js/navigator ms)) (catch :default _ nil)))

(defui wheel
  "The wheel itself: an SVG you drag round or flick, or turn with the
  mouse wheel. Calls `on-made` with energy as it's made."
  [{:keys [on-made cooling?]}]
  (let [ref   (uix/use-ref nil)
        !w    (uix/use-ref nil)
        [shown set-shown!] (uix/use-state {:angle 0 :omega 0})]
    (when (nil? @!w) (reset! !w {:angle 0 :omega 0 :made 0 :drag nil :turns 0}))
    (uix/use-effect
     (fn []
       (let [last (volatile! (js/performance.now))
             sent (volatile! (js/performance.now))
             raf  (volatile! nil)
             frame (fn frame [t]
                     (let [dt (min 0.1 (/ (- t @last) 1000))
                           w  @!w
                           w  (if (:drag w) w (coast w dt))
                           turns (js/Math.floor (/ (js/Math.abs (:angle w)) (* 2 js/Math.PI)))]
                       (vreset! last t)
                       (when (not= turns (:turns w))
                         (vibrate! 6)
                         (sound/sfx! :tick))
                       (reset! !w (assoc w :turns turns))
                       (when (> (- t @sent) send-every-ms)
                         (vreset! sent t)
                         (let [m (:made @!w)]
                           (when (>= m 0.1)
                             (swap! !w assoc :made 0)
                             (on-made m))))
                       (let [{:keys [angle omega]} @!w]
                         (set-shown! (fn [s] (if (and (= angle (:angle s)) (= omega (:omega s))) s {:angle angle :omega omega}))))
                       (vreset! raf (js/requestAnimationFrame frame))))]
         (vreset! raf (js/requestAnimationFrame frame))
         #(js/cancelAnimationFrame @raf)))
     [on-made])
    (let [centre (fn []
                   (let [r (.getBoundingClientRect ^js @ref)]
                     [(+ (.-left r) (/ (.-width r) 2)) (+ (.-top r) (/ (.-height r) 2))]))
          down (fn [^js e]
                 (.preventDefault e)
                 (try (.setPointerCapture (.-currentTarget e) (.-pointerId e)) (catch :default _ nil))
                 (let [[cx cy] (centre)]
                   (swap! !w assoc :omega 0
                          :drag {:a (angle-at cx cy (.-clientX e) (.-clientY e)) :t (js/performance.now) :v 0})))
          move (fn [^js e]
                 (when-let [{:keys [a t v]} (:drag @!w)]
                   (let [[cx cy] (centre)
                         a'  (angle-at cx cy (.-clientX e) (.-clientY e))
                         now (js/performance.now)
                         dt  (max 0.004 (/ (- now t) 1000))
                         d   (turned a a')
                         v'  (clamp-speed (+ (* 0.6 (/ d dt)) (* 0.4 v)))]
                     (swap! !w (fn [w] (-> w
                                           (update :angle + d)
                                           (update :made + (* (rate v') dt))
                                           (assoc :drag {:a a' :t now :v v'})))))))
          up   (fn [_]
                 (when-let [{:keys [v t]} (:drag @!w)]
                   ;; A flick keeps its speed; a drag that stopped doesn't.
                   (let [still? (> (- (js/performance.now) t) 120)]
                     (swap! !w assoc :drag nil :omega (if still? 0 v)))))
          {:keys [angle omega]} shown
          spokes 12]
      (uix/use-effect
       (fn []
         (let [el @ref
               wheel! (fn [^js e]
                        (.preventDefault e)
                        (swap! !w update :omega #(clamp-speed (+ % (* 0.02 (.-deltaY e)) (* 0.02 (.-deltaX e))))))]
           (.addEventListener el "wheel" wheel! #js {:passive false})
           #(.removeEventListener el "wheel" wheel!)))
       [])
      ($ :svg {:ref ref :class (str "flywheel-wheel" (when cooling? " cooling")) :viewBox "-100 -100 200 200"
               :data-testid "flywheel-wheel" :data-speed (.toFixed (js/Math.abs omega) 1)
               :role "slider" :aria-label "Flywheel: swipe, flick or scroll to spin it"
               :aria-valuenow (js/Math.round (* 100 (/ (rate omega) top-rate))) :aria-valuemin 0 :aria-valuemax 100
               :on-pointer-down down :on-pointer-move move :on-pointer-up up :on-pointer-cancel up}
         ($ :circle {:r 96 :class "fw-rim"})
         ($ :circle {:r 80 :class "fw-ring"})
         ($ :g {:transform (str "rotate(" (* (/ 180 js/Math.PI) angle) ")")}
            (for [i (range spokes)]
              (let [a (* i (/ 360 spokes))]
                ($ :g {:key i :transform (str "rotate(" a ")")}
                   ($ :line {:x1 0 :y1 -22 :x2 0 :y2 -78 :class (if (zero? (mod i 3)) "fw-spoke major" "fw-spoke")})
                   ($ :rect {:x -5 :y -92 :width 10 :height 8 :class "fw-weight"})))))
         ($ :circle {:r 20 :class "fw-hub"})
         ($ :text {:y 5 :class "fw-readout" :text-anchor "middle"}
            (str (.toFixed (rate omega) 1) "/s"))))))

(defui panel
  "The flywheel's card on the canvas page: the wheel, your side's
  battery and what you can still give, and the battery over time."
  [{:keys [on-close]}]
  (let [{:keys [side]} (hooks/use-atom engine/!side)
        {:keys [battery given left cap cool-s why error at]} (hooks/use-atom engine/!spin)
        [now set-now!] (uix/use-state (js/Date.now))
        cool-left (when (and cool-s at) (max 0 (- cool-s (js/Math.floor (/ (- now at) 1000)))))
        cooling? (and (= why "cool") (pos? (or cool-left 0)))
        on-made (uix/use-callback (fn [m] (engine/spin! (/ (js/Math.round (* 10 m)) 10))) [])]
    (uix/use-effect
     (fn [] (engine/spin! 0)
       (let [i (js/setInterval #(set-now! (js/Date.now)) 1000)] #(js/clearInterval i)))
     [])
    ;; Ask again once a cooldown should be over.
    (uix/use-effect
     (fn [] (when (and (= why "cool") (some? cool-left) (zero? cool-left)) (engine/spin! 0)) js/undefined)
     [why cool-left])
    ($ :div {:class "flywheel" :data-testid "flywheel"}
          ($ :div {:class "flywheel-head"}
             ($ :b "FLYWHEEL")
             ($ :button {:class "quiet small" :aria-label "Close the flywheel" :data-testid "flywheel-close"
                         :on-click on-close} "✕"))
          ($ wheel {:on-made on-made :cooling? cooling?})
          ($ :div {:class "flywheel-stats"}
             ($ :span {:data-testid "flywheel-battery"} (str "🔋 " (or battery 0)))
             ($ :span {:data-testid "flywheel-given"}
                (cond cooling? (let [m (quot cool-left 60) s (mod cool-left 60)]
                                 (str "cooling " m ":" (when (< s 10) "0") s))
                      (= why "full") "store full"
                      (and given cap) (str "you gave " given " of " cap)
                      :else "spin to charge")))
          ($ :p {:class "flywheel-hint"}
             (if (and error (not= why "cool") (not= why "full")) error
                 "Swipe or flick the wheel, or scroll on it. It tops up your side's store, which building and your gates draw on."))
          (when side ($ eva/frame-always ($ battery-chart {:side side}))))))

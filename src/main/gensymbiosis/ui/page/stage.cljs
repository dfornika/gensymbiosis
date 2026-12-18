(ns gensymbiosis.ui.page.stage
  "Draws the canvas with PixiJS, every frame: the engine's shapes
  (floor, dust) and the server's battlefield.

  The Pixi app is made once and kept across hot reloads and tab switches;
  React only supplies the element it lives in, and the canvas follows that
  element's size."
  (:require ["pixi.js" :as pixi]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.life.station :as station]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.page.textures :as textures]
            [gensymbiosis.ui.page.sound :as sound]
            [uix.core :as uix :refer [defui $]]))

(defonce !pixi (atom nil))

;; Pixel mode: the canvas renders at about 384 pixels across and is scaled
;; up without smoothing. Off unless this browser turned it on; kept in the
;; browser.
(def pixels-key "gensymbiosis-pixels")
(defonce !pixels (atom (= "on" (some-> js/window.localStorage (.getItem pixels-key)))))

(defn set-pixels! [on?]
  (reset! !pixels (boolean on?))
  (some-> js/window.localStorage (.setItem pixels-key (if on? "on" "off"))))

(def pixel-width 384)

(defn- pixel-size
  "CSS pixels to one canvas pixel: 1 with pixel mode off."
  [w]
  (if @!pixels (max 1 (js/Math.round (/ w pixel-width))) 1))
(defonce !host (atom nil))
(defonce !observer (atom nil))

;; Frames per second, for the corner readout and the tests.
(defonce !fps (atom 0))

;; How many shapes the last frame drew, for the browser tests.
(defonce !drawn (atom 0))

;; ---------------------------------------------------------------------------
;; Pan and zoom
;;
;; The world is world-scale times the size of the canvas each way. The view
;; shows it at `zoom` (1 is one world pixel to one canvas pixel), with the
;; world's top-left corner at x, y on the canvas: a canvas point is
;; world * zoom + offset. Drag empty space to pan, wheel or pinch to zoom.

(def planet-scale 1.5)

(defn- world-scale
  "How many canvases big the world is each way: the station is bigger
  than a planet (gensymbiosis.life.station/size, places/planet-size)."
  []
  (* planet-scale (if (engine/station?) station/size places/planet-size)))
(def max-zoom 4)
(def default-zoom
  "Where a world starts: zoomed out far enough to follow the battle (robots
  show as dots below 0.9, ui/page/battlefield)."
  0.6)
(defn- min-zoom [] (/ 1 (world-scale)))

;; {:zoom z :x ox :y oy}; x and y are nil until the first frame centres it.
(defonce !view (atom {:zoom default-zoom :x nil :y nil}))

(defn- world-size [[w h]] (let [k (world-scale)] [(* k w) (* k h)]))

(defn- clamp [lo hi v] (max lo (min hi v)))

(defn- fit-view
  "The view with its zoom in range and the world covering the canvas,
  centred where the world is smaller than the canvas."
  [{:keys [zoom x y]} [w h]]
  (let [[ww wh] (world-size [w h])
        z  (clamp (min-zoom) max-zoom (or zoom 1))
        sw (* z ww) sh (* z wh)
        ox (if (nil? x) (/ (- w sw) 2) x)
        oy (if (nil? y) (/ (- h sh) 2) y)]
    {:zoom z
     :x (if (<= sw w) (/ (- w sw) 2) (clamp (- w sw) 0 ox))
     :y (if (<= sh h) (/ (- h sh) 2) (clamp (- h sh) 0 oy))}))

(defn- zoom-at!
  "Zoom by `factor`, keeping the world point under canvas point sx, sy
  where it is."
  [sx sy factor screen]
  (swap! !view (fn [v]
                 (let [{:keys [zoom x y]} (fit-view v screen)
                       z (clamp (min-zoom) max-zoom (* zoom factor))
                       k (/ z zoom)]
                   (fit-view {:zoom z :x (- sx (* k (- sx x))) :y (- sy (* k (- sy y)))} screen)))))

(defn reset-view!
  "Back to the starting zoom, centred."
  []
  (reset! !view {:zoom default-zoom :x nil :y nil}))

(defonce ^:private watch-looking
  ;; Another world, another size: start it at the starting zoom, centred.
  (add-watch engine/!looking ::view (fn [_ _ old new] (when (not= old new) (reset-view!)))))

(declare size)

(defn- on-screen
  "A world position (0 to 1 each way) as a fraction of the canvas, or nil
  when it's out of view."
  [[x y]]
  (when-let [[w h] (size)]
    (let [[ww wh] (world-size [w h])
          {:keys [zoom] ox :x oy :y} (fit-view @!view [w h])
          sx (/ (+ ox (* zoom x ww)) w)
          sy (/ (+ oy (* zoom y wh)) h)]
      (when (and (< 0.02 sx 0.98) (< 0.02 sy 0.98)) [sx sy]))))

(declare ->world)

(defn- open-floor
  "For the browser tests: spots on screen (fractions of the canvas) where
  the ground is open, on the floor and away from the gates and robots,
  good for a tap that builds."
  []
  (when-let [[w h] (size)]
    (let [robots (battlefield/positions)
          gates  (vals (:gates @battlefield/!field))]
      (vec (for [sy (range 0.15 0.9 0.05) sx (range 0.1 0.8 0.05)
                 :let [{:keys [x y width height]} (->world [(* sx w) (* sy h)])
                       fx (/ x width) fy (/ y height)]
                 :when (and (< 0.05 fx 0.95) (< 0.05 fy 0.95)
                            (or (not (engine/station?)) (station/walkable? fx fy))
                            (every? (fn [[gx gy]] (> (js/Math.hypot (- gx fx) (- gy fy)) 0.1)) gates)
                            (every? (fn [[_ rx ry]] (> (js/Math.hypot (- rx fx) (- ry fy)) 0.05)) robots))]
             [sx sy])))))

(defn ^:export focus
  "For the browser tests: zoom to `zoom` with the world point fx, fy (0-1
  each way) in the middle of the canvas."
  [fx fy zoom]
  (when-let [[w h] (size)]
    (let [[ww wh] (world-size [w h])
          z (clamp (min-zoom) max-zoom zoom)]
      (reset! !view (fit-view {:zoom z :x (- (/ w 2) (* z fx ww)) :y (- (/ h 2) (* z fy wh))} [w h])))))

(defonce ^:private !tick-ms (atom 0))

(defn- nan-points
  "How many vertex numbers in the battlefield's drawing aren't finite: a
  zero-length side gets NaN corners from PixiJS, which desktop GPUs skip
  but some phone GPUs draw as long lines to the world's corner, so the
  tests check this is 0. nil if it can't be read."
  []
  (try
    (let [{:keys [^js app ^js bf-under ^js bf-over ^js bf-floor ^js bf-tac]} @!pixi
          ^js sys (.. app -renderer -graphicsContext)
          ctxs (distinct (concat (map #(.-context ^js %) [bf-under bf-over bf-floor])
                                 (map #(.-context ^js %) (filter #(.-visible ^js %) (array-seq (.-children bf-tac))))))]
      (reduce + (for [^js ctx ctxs
                      :let [^js vs (.. (.updateGpuContext sys ctx) -geometryData -vertices)]]
                  (count (remove #(js/isFinite %) (array-seq vs))))))
    (catch :default _ nil)))

(defn ^:export screen-of
  "For the browser tests: where world point fx, fy (0-1 each way) is on
  the canvas, as fractions of it [x y]."
  [fx fy]
  (when-let [[w h] (size)]
    (let [[ww wh] (world-size [w h])
          {:keys [zoom x y]} @!view]
      (clj->js [(/ (+ x (* zoom fx ww)) w) (/ (+ y (* zoom fy wh)) h)]))))

(defn ^:export debug
  "For the browser tests: what the last frame drew, and what's in the
  world. Positions in the world run from 0 to 1 across it; under :screen
  are the robots in view, as fractions of the canvas, for clicking."
  []
  (let [c (engine/counts)]
    (clj->js (assoc c :shapes @!drawn :fps @!fps
                    ;; How long a frame takes to draw (ms, smoothed), and
                    ;; whether it's the Tactical look.
                    :tick-ms (/ (js/Math.round (* 100 @!tick-ms)) 100)
                    :tactical @battlefield/!tactical
                    ;; Vertex numbers that aren't finite (see nan-points).
                    :nan-points (nan-points)
                    :zoom (:zoom @!view)
                    ;; Which world's battle the page shows.
                    :env (:env @battlefield/!field)
                    ;; How many builds and gates it draws.
                    :builds (count (:builds @battlefield/!field))
                    :gates (count (:gates @battlefield/!field))
                    ;; Where each gate end is: [[id x y] ...].
                    :gate-ends (vec (for [[id [x y]] (sort (:gates @battlefield/!field))] [id x y]))
                    ;; Robots players' agents drive, and the names it knows.
                    :piloted (vec (battlefield/piloted-positions))
                    :pilots (count (:pilots @battlefield/!field))
                    ;; Fog of war: how many cells are dark, out of how many
                    ;; (nil when this page plays no side).
                    :fog (when-let [f (:fog @battlefield/!field)]
                           {:dark (count (filter #{"4"} f)) :cells (count f)})
                    :screen {:robots (vec (keep on-screen (:robots c)))
                             :floor  (open-floor)}))))

(defn ^:export crowd
  "For the browser tests: draw `n` extra copies of the robots on show, to
  see how the canvas copes with a crowd (0: none)."
  [n]
  (battlefield/crowd! n))

(def max-shapes 5000)

(defn- num [x fallback]
  (if (and (number? x) (js/isFinite x)) x fallback))

(defn- draw-shape! [^js g {:keys [shape color alpha] :as s}]
  (let [color (num color 0xffffff)
        alpha (num alpha 1)]
    (case shape
      :circle (-> g
                  (.circle (num (:x s) 0) (num (:y s) 0) (max 0 (num (:r s) 1)))
                  (.fill #js {:color color :alpha alpha}))
      :rect   (-> g
                  (.rect (num (:x s) 0) (num (:y s) 0) (num (:w s) 1) (num (:h s) 1))
                  (.fill #js {:color color :alpha alpha}))
      ;; A ring or line with no size is left out: its outline would have
      ;; NaN corners, which some phone GPUs draw as long stray lines.
      :ring   (when (pos? (num (:r s) 1))
                (-> g
                    (.circle (num (:x s) 0) (num (:y s) 0) (num (:r s) 1))
                    (.stroke #js {:width (num (:width s) 2) :color color :alpha alpha})))
      :line   (let [x1 (num (:x1 s) 0) y1 (num (:y1 s) 0) x2 (num (:x2 s) 0) y2 (num (:y2 s) 0)]
                (when (> (js/Math.hypot (- x2 x1) (- y2 y1)) 1e-6)
                  (-> g (.moveTo x1 y1) (.lineTo x2 y2)
                      (.stroke #js {:width (num (:width s) 1) :color color :alpha alpha}))))
      nil)))

(def texture-of textures/texture-of)

;; Springy sprites. A sprite shape with :spring [key part] doesn't jump to
;; its x, y: it's pulled there by a spring, so a robot's head and arms
;; lag and wobble when it's carried or turns. {key {:x :y :vx :vy}}
(defonce !springs (atom {}))

(def stiffness
  "How hard each part is pulled to its place (per second squared)."
  {:body 900 :legs 600 :head 140 :arm-l 90 :arm-r 90})

(defn- spring-to
  "One frame of the spring for `key`, pulling toward tx, ty; at most
  `slack` pixels behind. -> [x y]"
  [key part tx ty slack]
  (let [k  (get stiffness part 400)
        c  (* 2 0.22 (js/Math.sqrt k))
        dt (/ 1 120)
        {:keys [x y vx vy]} (get @!springs key)]
    (if (or (nil? x) (> (js/Math.hypot (- tx x) (- ty y)) (* 8 slack)))
      (do (swap! !springs assoc key {:x tx :y ty :vx 0 :vy 0}) [tx ty])
      (let [[x y vx vy] (loop [i 0 x x y y vx vx vy vy]
                          (if (= i 2)
                            [x y vx vy]
                            (let [vx (+ vx (* dt (- (* k (- tx x)) (* c vx))))
                                  vy (+ vy (* dt (- (* k (- ty y)) (* c vy))))]
                              (recur (inc i) (+ x (* dt vx)) (+ y (* dt vy)) vx vy))))
            dx (- x tx) dy (- y ty) d (js/Math.hypot dx dy)
            [x y] (if (> d slack) [(+ tx (* slack (/ dx d))) (+ ty (* slack (/ dy d)))] [x y])]
        (swap! !springs assoc key {:x x :y y :vx vx :vy vy})
        [x y]))))

(defn- draw-sprites!
  "Put `shapes` (sprites) in `layer`, reusing its pixi Sprites."
  [^js layer shapes px]
  (let [kids (.-children layer)
        seen (volatile! #{})]
    (doseq [[i {:keys [sprite scale scale-y alpha glitch flip spring] x0 :x y0 :y}] (map-indexed vector shapes)]
      (let [^js s (or (aget kids i)
                      (let [s (pixi/Sprite.)] (.addChild layer s) s))
            scale (* px (max 0.25 (num scale 1)))
            jitter (if (and (number? glitch) (< (rand) glitch)) (* px (- (rand-int 3) 1)) 0)
            snap  (fn [v] (* px (js/Math.round (/ v px))))
            [x y] (if (vector? spring)
                    (do (vswap! seen conj spring)
                        (spring-to spring (second spring) (num x0 0) (num y0 0) (* 5 scale)))
                    [x0 y0])]
        (set! (.-texture s) (texture-of sprite))
        (set! (.-visible s) true)
        (set! (.-x s) (+ jitter (snap (num x 0))))
        (set! (.-y s) (snap (num y 0)))
        (.set (.-scale s) (if flip (- scale) scale) (if (number? scale-y) (* px scale-y) scale))
        (.set (.-anchor s) (if flip 1 0) 0)
        (set! (.-alpha s) (num alpha 1))
        (set! (.-tint s) (if (and (number? glitch) (< (rand) (* 0.5 glitch))) 0xff66ff 0xffffff))))
    (doseq [i (range (count shapes) (.-length kids))]
      (set! (.-visible ^js (aget kids i)) false))
    (when (seq @seen)
      (swap! !springs select-keys @seen))))

(defn- size []
  (when-let [^js app (:app @!pixi)]
    (let [^js screen (.-screen app)]
      [(.-width screen) (.-height screen)])))

(defn- fit-resolution!
  "Render at one canvas pixel per `px` CSS pixels."
  [^js app w h px]
  (let [^js r (.-renderer app)
        want  (if (> px 1) (/ 1 px) (or js/window.devicePixelRatio 1))]
    (when (not= want (.-resolution r))
      (.resize r w h want))))

(declare draw-box!)

(declare tick-body!)

(defn- tick!
  "One frame, timed: how long drawing takes, smoothed, for the tests."
  [^js ticker]
  (let [t0 (js/performance.now)]
    (tick-body! ticker)
    (swap! !tick-ms (fn [m] (+ (* 0.9 m) (* 0.1 (- (js/performance.now) t0)))))))

(defn- tick-body! [^js ticker]
  (let [{:keys [^js g ^js hud ^js world ^js app ^js back ^js front ^js bf-floor ^js bf-tac ^js bf-under ^js bf-layer ^js bf-over ^js fog ^js labels ^js marks ^js gate-labels]} @!pixi
        [w h]  (size)
        [ww wh] (world-size [w h])
        px     (pixel-size w)
        _      (fit-resolution! app w h px)
        view   (swap! !view fit-view [w h])
        _      (do (.set (.-scale world) (:zoom view) (:zoom view))
                   (.set (.-position world) (:x view) (:y view)))
        dt     (min 0.1 (/ (.-deltaMS ticker) 1000))
        {:keys [shapes background]} (engine/frame! {:dt dt :width ww :height wh :pixel px
                                                          :view-width w :view-height h})]
    (reset! !fps (js/Math.round (.-FPS ticker)))
    (when (number? background)
      (set! (.. app -renderer -background -color) background))
    (.clear g)
    (.clear hud)
    (let [shapes  (filter map? (take max-shapes shapes))
          sprite? #(and (= :sprite (:shape %)) (map? (:sprite %)))
          sprites (filter sprite? shapes)]
      (doseq [s shapes :when (not (sprite? s))]
        (draw-shape! (if (= :hud (:layer s)) hud g) s))
      (draw-sprites! back (filter #(= :back (:layer %)) sprites) px)
      (draw-sprites! front (remove #(= :back (:layer %)) sprites) px)
      (battlefield/draw! bf-under bf-layer bf-over {:ww ww :wh wh :px px :zoom (:zoom view) :labels labels
                                                     :view {:ox (:x view) :oy (:y view) :sw w :sh h}
                                                     :marks marks :gate-labels gate-labels :me (engine/side-index)
                                                     :tac bf-tac :floor bf-floor})
      (battlefield/draw-fog! fog ww wh)
      (draw-box! hud)
      (reset! !drawn (count shapes)))))

(defn- screen-point [^js e]
  (let [^js p (.-global e)] [(.-x p) (.-y p)]))

(defn- ->world
  "A canvas point as the engine wants it: world pixels, and the world's
  size."
  [[sx sy]]
  (when-let [[w h] (size)]
    (let [[ww wh] (world-size [w h])
          {:keys [zoom x y]} (fit-view @!view [w h])]
      {:x (/ (- sx x) zoom) :y (/ (- sy y) zoom) :width ww :height wh})))

;; Pointers down on the canvas: {id [x y]}, for pinching.
(defonce !pointers (atom {}))
;; A press on empty space: {:from [x y] :view v :moved? bool}. Dragging
;; it pans; letting go without moving is a tap.
(defonce !press (atom nil))
;; Two fingers down: {:dist d :zoom z}.
(defonce !pinch (atom nil))

(defn- two-fingers [ps]
  (let [[[x1 y1] [x2 y2]] (vals ps)]
    {:dist (js/Math.hypot (- x2 x1) (- y2 y1)) :mid [(/ (+ x1 x2) 2) (/ (+ y1 y2) 2)]}))

(def long-press-ms
  "How long a finger held still on the ground starts a box to pick robots."
  450)

(defn- draw-box!
  "The box being dragged to pick robots, in screen pixels, on the hud."
  [^js hud]
  (when-let [{:keys [box?] [x0 y0] :from [x1 y1] :to} @!press]
    (when box?
      (let [x (min x0 x1) y (min y0 y1) w (js/Math.abs (- x1 x0)) h (js/Math.abs (- y1 y0))]
        (-> hud (.rect x y (max 2 w) (max 2 h)) (.fill #js {:color 0xfff6a0 :alpha 0.12}))
        (-> hud (.rect x y (max 2 w) (max 2 h)) (.stroke #js {:width 1.5 :color 0xfff6a0 :alpha 0.9}))))))

(defn- on-pointer-down
  "On one of your gates you can move: drag it somewhere else. On a robot:
  open its profile. Anywhere else: pan by dragging, or a tap (which
  builds, sends picked robots, or stirs the dust). Two fingers pinch to
  zoom."
  [^js e]
  (let [sp (screen-point e)
        ps (swap! !pointers assoc (.-pointerId e) sp)]
    (if (= 2 (count ps))
      (do (reset! !press nil)
          (reset! !pinch (assoc (two-fingers ps) :zoom (:zoom @!view))))
      (when-let [at (->world sp)]
        ;; On one of your gates you can move: dragging moves it, a tap
        ;; still taps it.
        (when-not (and (not (engine/grab-gate! at)) (engine/pick-robot! at))
          (let [box? (and (engine/side-index) (.-shiftKey e))]
            (reset! !press {:from sp :to sp :view (when-let [s (size)] (fit-view @!view s))
                            :moved? false :box? box? :at (js/performance.now)})
            ;; Held still for a moment, on your side: drag a box to pick
            ;; your robots.
            (when (and (engine/side-index) (not box?) (not (engine/dragging-gate?)))
              (let [press @!press]
                (js/setTimeout (fn []
                                 (when (and (= (:at press) (:at @!press)) (not (:moved? @!press)))
                                   (swap! !press assoc :box? true)
                                   (when (exists? js/navigator.vibrate) (js/navigator.vibrate 15))))
                               long-press-ms)))))))))

(defn- on-pointer-move [^js e]
  (let [sp (screen-point e)
        id (.-pointerId e)]
    (when (contains? @!pointers id)
      (swap! !pointers assoc id sp))
    (cond
      (and (engine/dragging-gate?) @!press
           (or (:moved? @!press) (> (js/Math.hypot (- (first sp) (first (:from @!press)))
                                                   (- (second sp) (second (:from @!press)))) 6)))
      (do (swap! !press assoc :moved? true :gate? true)
          (some-> (->world sp) engine/drag-gate!))

      (engine/carrying?)
      (some-> (->world sp) engine/carry!)

      (and @!pinch (= 2 (count @!pointers)))
      (let [{:keys [dist mid]} (two-fingers @!pointers)
            {:keys [zoom]} @!view
            want (* (:zoom @!pinch) (/ dist (max 1 (:dist @!pinch))))]
        (when-let [s (size)] (zoom-at! (first mid) (second mid) (/ want zoom) s)))

      (:box? @!press)
      (swap! !press assoc :to sp)

      @!press
      (let [{[fx fy] :from v :view moved? :moved?} @!press
            [x y] sp
            dx (- x fx) dy (- y fy)]
        (when (or moved? (> (js/Math.hypot dx dy) 4))
          (swap! !press assoc :moved? true)
          (when-let [s (size)]
            (reset! !view (fit-view (assoc v :x (+ (:x v) dx) :y (+ (:y v) dy)) s))))))))

(defn- on-pointer-up [^js e]
  (swap! !pointers dissoc (.-pointerId e))
  (when (< (count @!pointers) 2) (reset! !pinch nil))
  (engine/put-down!)
  (when (engine/drop-gate!) (sound/sfx! :chirp))
  (when (:gate? @!press) (reset! !press nil))
  (when-let [{:keys [from to moved? box?]} @!press]
    (reset! !press nil)
    (cond
      box?
      (when-let [[a b] (some-> (->world from) (vector (->world to)))]
        (when b (engine/select-in! a b)))

      (not moved?)
      (when-let [at (->world from)]
        (cond
          (engine/build-at! at) (sound/sfx! :chirp)
          (engine/send-to! at) (sound/sfx! :chirp)
          (engine/tap! at)     (sound/sfx! :chirp))))))

(defn select-in-view!
  "Pick every robot of your side that's on screen. Returns how many."
  []
  (when-let [[w h] (size)]
    (when-let [[a b] [(->world [0 0]) (->world [w h])]]
      (when (and a b) (engine/select-in! a b)))))

(defn- on-wheel [^js e]
  (.preventDefault e)
  (when-let [s (size)]
    (zoom-at! (.-offsetX e) (.-offsetY e) (js/Math.exp (* -0.0015 (.-deltaY e))) s)))

(defn- watch-host! [^js host]
  (some-> ^js @!observer (.disconnect))
  (reset! !observer nil)
  (when (and host (exists? js/ResizeObserver))
    (let [^js obs (js/ResizeObserver.
                   (fn [_] (some-> ^js (:app @!pixi) (.resize))))]
      (.observe obs host)
      (reset! !observer obs))))

(defn- show-in-host! []
  (when-let [^js app (:app @!pixi)]
    (when-let [^js host @!host]
      (.appendChild host (.-canvas app))
      (set! (.. app -canvas -style -imageRendering) "pixelated")
      (set! (.-resizeTo app) host)
      (watch-host! host)
      (.start (.-ticker app)))))

(defn- create! []
  (when-not @!pixi
    (reset! !pixi {})
    (let [^js app (pixi/Application.)]
      (-> (.init app #js {:background  0x05050a
                          :antialias   false
                          :autoDensity true
                          :resolution  (or js/window.devicePixelRatio 1)})
          (.then (fn []
                   (let [^js g     (pixi/Graphics.)
                         ^js hud   (pixi/Graphics.)
                         ^js world (pixi/Container.)
                         ^js back  (pixi/Container.)
                         ^js front (pixi/Container.)
                         ^js bf-floor (pixi/Graphics.)
                         ^js bf-under (pixi/Graphics.)
                         ^js bf-tac (pixi/Container.)
                         ^js bf-layer (pixi/Container.)
                         ^js bf-over (pixi/Graphics.)
                         ^js fog (pixi/Sprite.)
                         ^js labels (pixi/Container.)
                         ^js marks (pixi/Graphics.)
                         ^js gate-labels (pixi/Container.)
                         ^js stage (.-stage app)]
                     (set! (.-blendMode bf-over) "add")
                     ;; Hundreds of Tactical robots: none of them takes a tap
                     ;; itself (the stage does), so don't look through them.
                     (set! (.-interactiveChildren bf-tac) false)
                     (.addChild world back)
                     (.addChild world g)
                     (.addChild world bf-floor)
                     (.addChild world bf-under)
                     (.addChild world bf-tac)
                     (.addChild world bf-layer)
                     (.addChild world front)
                     (.addChild world bf-over)
                     (.addChild world fog)
                     (.addChild world marks)
                     (.addChild world gate-labels)
                     (.addChild world labels)
                     (.addChild stage world)
                     (.addChild stage hud)
                     (set! (.-eventMode stage) "static")
                     (set! (.-hitArea stage) (.-screen app))
                     (.on stage "pointerdown" on-pointer-down)
                     (.on stage "globalpointermove" on-pointer-move)
                     (.on stage "pointerup" on-pointer-up)
                     (.on stage "pointerupoutside" on-pointer-up)
                     (.addEventListener (.-canvas app) "wheel" on-wheel #js {:passive false})
                     (set! (.. app -canvas -style -touchAction) "none")
                     (reset! !pixi {:app app :g g :hud hud :world world :back back :front front
                                    :bf-floor bf-floor :bf-tac bf-tac
                                    :bf-under bf-under :bf-layer bf-layer :bf-over bf-over :fog fog :labels labels
                                    :marks marks :gate-labels gate-labels})
                     (.add (.-ticker app) tick!)
                     (show-in-host!))))))))

(defn- attach! [el]
  (reset! !host el)
  (create!)
  (show-in-host!))

(defn- detach! []
  (reset! !host nil)
  (watch-host! nil)
  (when-let [^js app (:app @!pixi)]
    (set! (.-resizeTo app) nil)
    ;; Off screen (the Galaxy, Lab or Monitor), draw nothing.
    (.stop (.-ticker app))
    (some-> (.-canvas app) (.remove))))

(defui stage
  "The canvas. Clicks on a robot open its profile; dragging empty space
  pans and the wheel or a pinch zooms; other taps stir the dust.
  Double-click resets the view."
  []
  (let [ref (uix/use-ref nil)]
    (uix/use-effect
     (fn []
       (engine/start!)
       (attach! @ref)
       detach!)
     [])
    ($ :div {:ref ref :class "pixi-host" :data-testid "stage"
             :on-double-click (fn [_] (reset-view!))})))

(ns gensymbiosis.ui.page.stage
  "Draws the program's shapes with PixiJS, every frame.

  The Pixi app is made once and kept across hot reloads and tab switches;
  React only supplies the element it lives in, and the canvas follows that
  element's size."
  (:require ["pixi.js" :as pixi]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.sound :as sound]
            [uix.core :as uix :refer [defui $]]))

(defonce !pixi (atom nil))

;; Pixel mode: the canvas renders at about 384 pixels across and is scaled
;; up without smoothing. Kept in the browser.
(def pixels-key "gensymbiosis-pixels")
(defonce !pixels (atom (not= "off" (some-> js/window.localStorage (.getItem pixels-key)))))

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

(defn ^:export debug
  "For the browser tests: what the last frame drew, and what's in the
  world."
  []
  (clj->js (assoc (engine/counts) :shapes @!drawn :fps @!fps)))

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
      :ring   (-> g
                  (.circle (num (:x s) 0) (num (:y s) 0) (max 0 (num (:r s) 1)))
                  (.stroke #js {:width (num (:width s) 2) :color color :alpha alpha}))
      :line   (-> g
                  (.moveTo (num (:x1 s) 0) (num (:y1 s) 0))
                  (.lineTo (num (:x2 s) 0) (num (:y2 s) 0))
                  (.stroke #js {:width (num (:width s) 1) :color color :alpha alpha}))
      nil)))

;; Sprites: {:w :h :data [index ...] :palette [colour ...]}, made into
;; textures once and kept (the same map gives the same texture).
(defonce !textures (atom {}))
(def max-textures 800)

(defn- texture-of [{:keys [w h data palette] :as sprite}]
  (or (get @!textures sprite)
      (let [w (max 1 (min 1024 (num w 1))) h (max 1 (min 1024 (num h 1)))
            canvas (js/document.createElement "canvas")
            _      (set! (.-width canvas) w)
            _      (set! (.-height canvas) h)
            ctx    (.getContext canvas "2d")
            img    (.createImageData ctx w h)
            px     (.-data img)
            pal    (vec palette)]
        (dotimes [i (min (* w h) (count data))]
          (let [k (nth data i)]
            (when (and (number? k) (pos? k))
              (let [c (num (get pal (dec k)) 0xff00ff)
                    o (* 4 i)]
                (aset px o (bit-and (bit-shift-right c 16) 255))
                (aset px (+ o 1) (bit-and (bit-shift-right c 8) 255))
                (aset px (+ o 2) (bit-and c 255))
                (aset px (+ o 3) 255)))))
        (.putImageData ctx img 0 0)
        (let [^js t (.from pixi/Texture canvas)]
          (set! (.. t -source -scaleMode) "nearest")
          (when (> (count @!textures) max-textures)
            (doseq [[_ ^js old] @!textures] (.destroy old true))
            (reset! !textures {}))
          (swap! !textures assoc sprite t)
          t))))

(defn- draw-sprites!
  "Put `shapes` (sprites) in `layer`, reusing its pixi Sprites."
  [^js layer shapes px]
  (let [kids (.-children layer)]
    (doseq [[i {:keys [sprite x y scale alpha glitch flip]}] (map-indexed vector shapes)]
      (let [^js s (or (aget kids i)
                      (let [s (pixi/Sprite.)] (.addChild layer s) s))
            scale (* px (max 0.25 (num scale 1)))
            jitter (if (and (number? glitch) (< (rand) glitch)) (* px (- (rand-int 3) 1)) 0)
            snap  (fn [v] (* px (js/Math.round (/ v px))))]
        (set! (.-texture s) (texture-of sprite))
        (set! (.-visible s) true)
        (set! (.-x s) (+ jitter (snap (num x 0))))
        (set! (.-y s) (snap (num y 0)))
        (.set (.-scale s) (if flip (- scale) scale) scale)
        (.set (.-anchor s) (if flip 1 0) 0)
        (set! (.-alpha s) (num alpha 1))
        (set! (.-tint s) (if (and (number? glitch) (< (rand) (* 0.5 glitch))) 0xff66ff 0xffffff))))
    (doseq [i (range (count shapes) (.-length kids))]
      (set! (.-visible ^js (aget kids i)) false))))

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

(defn- tick! [^js ticker]
  (let [{:keys [^js g ^js app ^js back ^js front]} @!pixi
        [w h]  (size)
        px     (pixel-size w)
        _      (fit-resolution! app w h px)
        dt     (min 0.1 (/ (.-deltaMS ticker) 1000))
        {:keys [shapes notes background]} (engine/frame! {:dt dt :width w :height h :pixel px})]
    (reset! !fps (js/Math.round (.-FPS ticker)))
    (when (number? background)
      (set! (.. app -renderer -background -color) background))
    (.clear g)
    (let [shapes  (filter map? (take max-shapes shapes))
          sprite? #(and (= :sprite (:shape %)) (map? (:sprite %)))
          sprites (filter sprite? shapes)]
      (doseq [s shapes :when (not (sprite? s))] (draw-shape! g s))
      (draw-sprites! back (filter #(= :back (:layer %)) sprites) px)
      (draw-sprites! front (remove #(= :back (:layer %)) sprites) px)
      (reset! !drawn (count shapes)))
    (sound/play! notes)))

(defn- pointer [^js e]
  (when-let [[w h] (size)]
    (let [^js p (.-global e)]
      {:x (.-x p) :y (.-y p) :width w :height h})))

(defn- on-pointer-down
  "On a portal's ring: drag it. On a robot: open its profile. Anywhere
  else: the program's `tap`."
  [^js e]
  (when-let [at (pointer e)]
    (when-not (or (engine/grab! at) (engine/pick! at))
      (sound/play! (engine/tap! at)))))

(defn- on-pointer-move [^js e]
  (when (engine/dragging?)
    (some-> (pointer e) engine/drag!)))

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
      (watch-host! host))))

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
                         ^js back  (pixi/Container.)
                         ^js front (pixi/Container.)
                         ^js stage (.-stage app)]
                     (.addChild stage back)
                     (.addChild stage g)
                     (.addChild stage front)
                     (set! (.-eventMode stage) "static")
                     (set! (.-hitArea stage) (.-screen app))
                     (.on stage "pointerdown" on-pointer-down)
                     (.on stage "globalpointermove" on-pointer-move)
                     (.on stage "pointerup" engine/drop!)
                     (.on stage "pointerupoutside" engine/drop!)
                     (reset! !pixi {:app app :g g :back back :front front})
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
    (some-> (.-canvas app) (.remove))))

(defui stage
  "The canvas. Clicks on a robot open its profile; portals' rings drag;
  other clicks go to the program's `tap`."
  []
  (let [ref (uix/use-ref nil)]
    (uix/use-effect
     (fn []
       (engine/start!)
       (attach! @ref)
       detach!)
     [])
    ($ :div {:ref ref :class "pixi-host" :data-testid "stage"})))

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

(defn- size []
  (when-let [^js app (:app @!pixi)]
    (let [^js screen (.-screen app)]
      [(.-width screen) (.-height screen)])))

(defn- tick! [^js ticker]
  (let [{:keys [^js g ^js app]} @!pixi
        [w h]  (size)
        dt     (min 0.1 (/ (.-deltaMS ticker) 1000))
        {:keys [shapes notes background]} (engine/frame! {:dt dt :width w :height h})]
    (reset! !fps (js/Math.round (.-FPS ticker)))
    (when (number? background)
      (set! (.. app -renderer -background -color) background))
    (.clear g)
    (let [shapes (filter map? (take max-shapes shapes))]
      (doseq [s shapes] (draw-shape! g s))
      (reset! !drawn (count shapes)))
    (sound/play! notes)))

(defn- pointer [^js e]
  (when-let [[w h] (size)]
    (let [^js p (.-global e)]
      {:x (.-x p) :y (.-y p) :width w :height h})))

(defn- on-pointer-down
  "On a portal's ring: drag it. Anywhere else: the program's `tap`."
  [^js e]
  (when-let [at (pointer e)]
    (when-not (engine/grab! at)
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
      (set! (.-resizeTo app) host)
      (watch-host! host))))

(defn- create! []
  (when-not @!pixi
    (reset! !pixi {})
    (let [^js app (pixi/Application.)]
      (-> (.init app #js {:background  0x05050a
                          :antialias   true
                          :autoDensity true
                          :resolution  (or js/window.devicePixelRatio 1)})
          (.then (fn []
                   (let [^js g     (pixi/Graphics.)
                         ^js stage (.-stage app)]
                     (.addChild stage g)
                     (set! (.-eventMode stage) "static")
                     (set! (.-hitArea stage) (.-screen app))
                     (.on stage "pointerdown" on-pointer-down)
                     (.on stage "globalpointermove" on-pointer-move)
                     (.on stage "pointerup" engine/drop!)
                     (.on stage "pointerupoutside" engine/drop!)
                     (reset! !pixi {:app app :g g})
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
  "The canvas. Clicks on it go to the program's `tap`; portals' rings drag."
  []
  (let [ref (uix/use-ref nil)]
    (uix/use-effect
     (fn []
       (engine/start!)
       (attach! @ref)
       detach!)
     [])
    ($ :div {:ref ref :class "pixi-host" :data-testid "stage"})))

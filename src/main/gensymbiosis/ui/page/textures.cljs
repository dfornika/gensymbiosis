(ns gensymbiosis.ui.page.textures
  "Pixel sprites as PixiJS textures, made once and kept."
  (:require ["pixi.js" :as pixi]))

(defn num [x fallback]
  (if (and (number? x) (js/isFinite x)) x fallback))

;; Sprites: {:w :h :data [index ...] :palette [colour ...]}, made into
;; textures once and kept (the same map gives the same texture).
(defonce !textures (atom {}))
(def max-textures 800)

(defn make-texture
  "A new texture for `sprite`, not kept: whoever makes it destroys it."
  [{:keys [w h data palette]}]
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
          t)))

(defn texture-of [sprite]
  (or (get @!textures sprite)
      (let [^js t (make-texture sprite)]
          (when (> (count @!textures) max-textures)
            (doseq [[_ ^js old] @!textures] (.destroy old true))
            (reset! !textures {}))
          (swap! !textures assoc sprite t)
          t)))


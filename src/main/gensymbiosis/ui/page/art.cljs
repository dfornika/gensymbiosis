(ns gensymbiosis.ui.page.art
  "Colours and pixel sprites for the canvas, made once and kept."
  (:require [gensymbiosis.life.sprites :as sprites]))

(defn hsl
  "Hue 0-360, saturation and lightness 0-1 -> a colour number like 0xff8800."
  [h s l]
  (let [h (/ (mod h 360) 360)
        q (if (< l 0.5) (* l (+ 1 s)) (- (+ l s) (* l s)))
        p (- (* 2 l) q)
        channel (fn [t]
                  (let [t (cond (< t 0) (inc t) (> t 1) (dec t) :else t)]
                    (cond
                      (< t (/ 1 6)) (+ p (* (- q p) 6 t))
                      (< t 0.5)     q
                      (< t (/ 2 3)) (+ p (* (- q p) (- (/ 2 3) t) 6))
                      :else         p)))
        byte (fn [x] (js/Math.round (* 255 (max 0 (min 1 x)))))]
    (+ (* 65536 (byte (channel (+ h (/ 1 3)))))
       (* 256 (byte (channel h)))
       (byte (channel (- h (/ 1 3)))))))

(defn memo-bounded
  "Memoize `f`, forgetting everything once it holds `n` answers."
  [f n]
  (let [cache (atom {})]
    (fn [& args]
      (let [c @cache]
        (if (contains? c args)
          (get c args)
          (let [v (apply f args)]
            (swap! cache #(assoc (if (>= (count %) n) {} %) args v))
            v))))))

(def sprite-of
  "An organism's sprite (a virus's packet, say), kept."
  (memo-bounded sprites/of 600))

(def backdrop-of
  "The floor of an environment, `w` by `h` canvas pixels, kept."
  (memo-bounded sprites/backdrop 8))

(def hex-digit (zipmap "0123456789abcdef" (range 16)))

(def bloom-palette
  "Greens for a Lenia bloom, darkest (thinnest) first."
  (mapv #(hsl 88 0.5 (+ 0.18 (* 0.035 %))) (range 16)))

(defn- bloom* [pic]
  (let [n 32]
    {:w n :h n
     :data (vec (for [i (range (* n n))
                      :let [v (if (< i (count pic)) (get hex-digit (nth pic i) 0) 0)]]
                  (if (> v 2) v 0)))
     :palette bloom-palette}))

(def bloom-of
  "A food bloom (32 by 32 hex digits, one a cell, as the server sends it)
  as a 32 by 32 sprite: thicker is brighter, thin is see-through."
  (memo-bounded bloom* 8))

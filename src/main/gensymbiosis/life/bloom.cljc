(ns gensymbiosis.life.bloom
  "A Lenia field: a small continuous cellular automaton that a world's
  food can grow in. Each step every cell is nudged by a bell-shaped growth
  function of a ring-weighted average of its neighbours, then clipped to
  0-1 (Chan's Lenia). With these settings, on a 32 by 32 torus, a few
  random patches grow into a drifting pattern of spots and worms that
  covers about a fifth of the field. Robots graze it, and it grows back."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]))

(def size "Cells along each side." 32)
(def radius "How far a cell's ring of neighbours reaches." 5)
(def mu "The neighbourhood average that grows a cell fastest." 0.15)
(def sigma "How fussy growth is about that average." 0.017)
(def dt "How far one step moves a cell." 0.1)

(def kernel
  "[dx dy weight] for the ring: a bump peaking half way out, weights
  summing to 1."
  (let [raw (for [dy (range (- radius) (inc radius))
                  dx (range (- radius) (inc radius))
                  :let [d (/ (Math/sqrt (+ (* dx dx) (* dy dy))) radius)]
                  :when (< d 1)]
              [dx dy (Math/exp (- (/ (Math/pow (/ (- d 0.5) 0.15) 2) 2)))])
        total (reduce + (map #(nth % 2) raw))]
    (mapv (fn [[dx dy w]] [dx dy (/ w total)]) raw)))

(defn- clip [x] (max 0.0 (min 1.0 x)))

(defn seed
  "A field with `patches` (default 3) squares of noise, two radii across,
  at random places."
  ([] (seed 3))
  ([patches]
   (let [side (* 2 radius)
         cells (into {} (for [_ (range patches)
                              :let [x0 (rand-int size) y0 (rand-int size)]
                              dy (range side) dx (range side)]
                          [(+ (mod (+ x0 dx) size) (* size (mod (+ y0 dy) size))) (rand)]))]
     (mapv #(get cells % 0.0) (range (* size size))))))

(def ^:private kdx (#?(:clj long-array :cljs clj->js) (map first kernel)))
(def ^:private kdy (#?(:clj long-array :cljs clj->js) (map second kernel)))
(def ^:private kw (#?(:clj double-array :cljs clj->js) (map #(nth % 2) kernel)))

(defn step
  "The field one step on."
  [field]
  (let [n (long size)
        k (count kernel)
        #?@(:clj [^doubles a (double-array field) ^doubles kw kw ^longs kdx kdx ^longs kdy kdy]
            :cljs [a (to-array field)])]
    (mapv (fn [i]
            (let [i (long i)
                  x (mod i n) y (quot i n)
                  u (loop [j 0 acc 0.0]
                      (if (< j k)
                        (recur (inc j)
                               (+ acc (* (aget kw j)
                                         (aget a (+ (mod (+ x (aget kdx j)) n) (* n (mod (+ y (aget kdy j)) n)))))))
                        acc))
                  g (- (* 2.0 (Math/exp (- (/ (Math/pow (/ (- u mu) sigma) 2) 2)))) 1.0)]
              (clip (+ (aget a i) (* dt g)))))
          (range (* n n)))))

(defn mass "The field's total." [field] (reduce + 0.0 field))

(defn graze
  "The field with `amount` of its mass eaten, evenly by share, so the
  pattern keeps its shape. It can't go below empty."
  [field amount]
  (let [m (mass field)]
    (if (or (<= m 0) (<= amount 0))
      field
      (let [keep (max 0.0 (- 1.0 (/ amount m)))]
        (mapv #(* keep %) field)))))

(defn picture
  "The field as text, one hex digit (0-f) a cell, row by row: small enough
  to send to the pages every second."
  [field]
  (apply str (map #(let [v (min 15 (long (* 16 %)))] #?(:clj (Character/forDigit (int v) 16) :cljs (.toString v 16))) field)))

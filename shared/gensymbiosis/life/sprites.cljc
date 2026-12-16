(ns gensymbiosis.life.sprites
  "Pixel sprites for robots and viruses, made from their genomes.

  A robot is drawn from masks, as in pixel-sprite-generator: each body
  part protein it makes (wheels, legs, arms, an antenna...) puts a small
  half-width mask in its place on a body, and the whole is mirrored left
  to right. A mask cell is 0 (empty), 1 (body or empty), 2 (body or
  outline) or 3 (always body); which way each 1 or 2 goes is decided by a
  random seeded from the genome's bytes, so close relatives look alike
  and a mutation changes a pixel or two. Colours come from the lineage's
  hue, and the robot's lights show its state.

  A virus is a small glitchy packet: a 5 by 5 pattern read from its first
  bytes, mirrored, in hot colours.

  A sprite is {:w :h :data [index ...] :palette [colour ...]}: row by row,
  index 0 is transparent and the rest index into :palette."
  (:require [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.station :as station]))

(def w 12)
(def h 14)
(def half (quot w 2))

;; Half-width masks: rows of `half` cells, from the centre line outwards.
(def chassis
  "The body every robot has: a head (rows 0-3), a torso (4-8), hips (9-11)."
  [[0 0 0 0 0]
   [1 2 2 0 0]
   [3 3 2 2 0]
   [3 3 2 1 0]
   [1 2 1 0 0]
   [3 3 2 2 0]
   [3 3 3 2 0]
   [3 3 3 2 0]
   [3 3 2 1 0]
   [1 2 1 0 0]
   [0 0 0 0 0]
   [0 0 0 0 0]])

(def part-masks
  "Where each part goes ([row col] of its top left in the half) and its
  cells. Later parts are drawn over earlier ones."
  {:wheel   [[9 1]  [[0 2 2 0]
                     [2 3 3 2]
                     [0 2 2 0]]]
   :tread   [[9 0]  [[2 2 2 2 2]
                     [3 3 3 3 2]
                     [2 2 2 2 2]]]
   :legs    [[9 1]  [[0 3 0]
                     [0 3 0]
                     [2 3 2]]]
   :arm     [[5 3]  [[0 2]
                     [2 3]
                     [0 3]
                     [0 2]]]
   :antenna [[0 1]  [[0 2]
                     [0 1]]]
   :dish    [[0 2]  [[2 2 2]
                     [0 2 0]]]
   :panel   [[4 3]  [[2 2]
                     [3 3]
                     [2 2]]]
   :tank    [[5 0]  [[3 3]
                     [3 3]
                     [3 3]]]})

(defn- seeded
  "A little deterministic random from a seed: returns [n next-seed], n in
  0-1. (Park-Miller, so the page and the server agree.)"
  [seed]
  (let [s (mod (* 16807 (max 1 seed)) 2147483647)]
    [(/ s 2147483647.0) s]))

(defn- hash-bytes [bs]
  (reduce (fn [acc b] (mod (+ (* acc 31) (long b) 7) 2147483647)) 17 bs))

(defn- place [mask [r c] cells]
  (reduce (fn [m [i row]]
            (reduce (fn [m [j v]]
                      (if (and (pos? v) (< (+ r i) h) (< (+ c j) half))
                        (assoc-in m [(+ r i) (+ c j)] v)
                        m))
                    m (map-indexed vector row)))
          mask (map-indexed vector cells)))

(defn- clamp [x lo hi] (max lo (min hi x)))

(defn- hsl->rgb
  "Hue 0-360, saturation and lightness 0-1, as a 0xrrggbb number."
  [hue s l]
  (let [hue (/ (mod hue 360) 360.0)
        q   (if (< l 0.5) (* l (+ 1 s)) (- (+ l s) (* l s)))
        p   (- (* 2 l) q)
        ch  (fn [t]
              (let [t (cond (neg? t) (inc t) (> t 1) (dec t) :else t)]
                (cond (< t (/ 1 6.0)) (+ p (* (- q p) 6 t))
                      (< t 0.5)       q
                      (< t (/ 2 3.0)) (+ p (* (- q p) (- (/ 2 3.0) t) 6))
                      :else           p)))
        b   (fn [x] (long (Math/round (* 255 (clamp x 0 1)))))]
    (+ (* 65536 (b (ch (+ hue (/ 1 3.0)))))
       (* 256 (b (ch hue)))
       (b (ch (- hue (/ 1 3.0)))))))

(def state-lights {:S 0x5dff7a :I 0xff3b3b :R 0x4fb4ff :latent 0xb066ff})

(defn palette
  "Outline, shade, body, highlight, light: a lineage's hue as five colours."
  [hue state]
  [(hsl->rgb hue 0.45 0.12)
   (hsl->rgb hue 0.55 0.32)
   (hsl->rgb hue 0.6 0.5)
   (hsl->rgb (+ hue 20) 0.7 0.72)
   (get state-lights state 0xffe066)])

(defn- outline
  "Grid of 0 empty, 1 body: mark empty cells next to body as 2 (outline)."
  [grid]
  (vec (for [y (range h)]
         (vec (for [x (range w)]
                (let [v (get-in grid [y x])]
                  (cond
                    (= 1 v) 1
                    (some (fn [[dy dx]] (= 1 (get-in grid [(+ y dy) (+ x dx)])))
                          [[-1 0] [1 0] [0 -1] [0 1]]) 2
                    :else 0)))))))

(defn- mirror [half-row] (vec (concat (reverse half-row) half-row)))

(defn robot
  "A sprite for a robot with `genome` bytes, making `parts` (keywords), of
  lineage `hue`, in `state` (:S, :I or :R)."
  [genome parts hue state]
  (let [;; A one-pixel margin all round, so the outline fits.
        blank (vec (repeat h (vec (repeat half 0))))
        mask  (reduce (fn [m p]
                        (if-let [[[r c] cells] (part-masks p)] (place m [(inc r) c] cells) m))
                      (place blank [1 0] chassis) (distinct parts))
        seed0 (hash-bytes genome)
        [grid _] (reduce (fn [[g seed] [y x]]
                           (let [v (get-in mask [y x])
                                 [n seed] (seeded seed)
                                 on? (case v 0 false 3 true 1 (< n 0.5) 2 (< n 0.75))]
                             [(assoc-in g [y x] (if on? 1 0)) seed]))
                         [(vec (repeat h (vec (repeat half 0)))) seed0]
                         (for [y (range h) x (range half)] [y x]))
        full  (outline (mapv mirror grid))
        ;; Shade the bottom of the body, light the top, and put lights in the head.
        data  (vec (for [y (range h) x (range w)]
                     (let [v (get-in full [y x])]
                       (cond
                         (= 2 v) 1
                         (zero? v) 0
                         (and (= y 3) (#{4 7} x)) 5
                         (let [below (get-in full [(inc y) x])] (not= 1 below)) 2
                         (let [above (get-in full [(dec y) x])] (not= 1 above)) 4
                         :else 3))))]
    {:w w :h h :data data :palette (palette (or hue 0) state)}))

(defn virus
  "A sprite for a virus with `genome` bytes: a mirrored 5 by 5 packet."
  [genome hue]
  (let [bs    (vec (take 4 (concat (reverse genome) [0x55 0xaa 0x33 0x99])))
        bits  (for [b bs i (range 0 8 2)] (pos? (bit-and (bit-shift-right (long b) i) 3)))
        cells (vec (take 15 bits))
        data (vec (for [y (range 5) x (range 5)]
                    (let [x' (if (> x 2) (- 4 x) x)]
                      (cond
                        (= [y x] [2 2]) 3
                        (nth cells (+ (* y 3) x')) (if (even? (+ x y)) 1 2)
                        :else 0))))]
    {:w 5 :h 5 :data data
     :palette [(hsl->rgb (+ 300 (* 0.3 (or hue 0))) 0.95 0.55)
               (hsl->rgb (+ 330 (* 0.3 (or hue 0))) 0.95 0.7)
               0xffffff]}))

(defn of
  "The sprite for an organism map ({:kind :genome :hue :state ...})."
  [{:keys [kind genome hue state provirus]}]
  (let [genome (if (dna/byte-genome? genome) genome [])]
    (if (= :virus kind)
      (virus genome hue)
      (robot genome (:parts (dna/traits (dna/proteins genome))) hue
             ;; A sleeping virus shows as a purple light.
             (if (and provirus (not= :I state)) :latent state)))))

;; ---------------------------------------------------------------------------
;; Backdrops: the floor of each environment, as one big sprite.

(defn- noise-at
  "A hash of x, y and seed, 0-1."
  [x y seed]
  (let [n (+ (* 374761393 x) (* 668265263 y) (* 2147483647 seed))
        n (bit-and (bit-xor n (bit-shift-right n 13)) 0x7fffffff)
        n (bit-and (* n 1274126177) 0x7fffffff)]
    (/ (bit-and n 0xffff) 65535.0)))

(defn- smooth [x y cell seed]
  (let [gx (quot x cell) gy (quot y cell)
        fx (/ (mod x cell) (double cell)) fy (/ (mod y cell) (double cell))
        fx (* fx fx (- 3 (* 2 fx))) fy (* fy fy (- 3 (* 2 fy)))
        a (noise-at gx gy seed) b (noise-at (inc gx) gy seed)
        c (noise-at gx (inc gy) seed) d (noise-at (inc gx) (inc gy) seed)]
    (+ (* (- 1 fy) (+ (* (- 1 fx) a) (* fx b)))
       (* fy (+ (* (- 1 fx) c) (* fx d))))))

(defn- field [x y seed]
  (+ (* 0.6 (smooth x y 32 seed)) (* 0.3 (smooth x y 12 (inc seed))) (* 0.1 (noise-at x y (+ 2 seed)))))

(def backdrop-palettes
  {:station [0x0b0f1c 0x141b2e 0x1c2640 0x27324f 0x3a4a6e 0x0a0a12 0xd8e4ff 0xc89a2a 0x1a1a1a]
   :ocean   [0x061a2e 0x0b2b4a 0x12406a 0x1f6a8a 0x2f8f5a 0x1f6a3e 0x14482b 0x4fb09a 0x0d3320]
   :ice     [0x0a0f1e 0x9bb7d4 0xb9d3ea 0xdcebf7 0x7f9fc0 0x5e7da3 0x3f5a80 0xffffff 0x2a3a5a]
   :void    [0x020208 0x05050f 0x0a0a1a 0x8fa0ff 0xffffff 0xffd08a 0x10102a 0x181838 0x000000]})

(defn- station-pixel [x y seed]
  (let [tx (mod x 24) ty (mod y 24)
        plate (noise-at (quot x 24) (quot y 24) seed)
        window? (and (< plate 0.12) (< 3 tx 21) (< 5 ty 19))]
    (cond
      window? (let [s (noise-at x y (+ 9 seed))]
                (cond (> s 0.995) 7 (> s 0.985) 5 :else 6))
      (or (zero? tx) (zero? ty)) 6
      (or (= 23 tx) (= 23 ty)) 2
      (and (#{2 21} tx) (#{2 21} ty)) 5
      (and (> plate 0.88) (< 8 ty 15)) (if (even? (quot (+ tx ty) 3)) 8 9)
      :else (if (> (noise-at x y seed) 0.93) 3 (if (> plate 0.5) 2 1)))))

(defn- station-plan-pixel
  "Home: the station's floor plan (gensymbiosis.life.station) over the
  deck plates, with bulkheads where there's no floor and a bright rim
  where a bulkhead meets the floor."
  [w h]
  (let [tw (/ w (double station/cols)) th (/ h (double station/rows))
        floor-at (fn [x y] (station/floor? [(int (Math/floor (/ x tw))) (int (Math/floor (/ y th)))]))]
    (fn [x y seed]
      (if (floor-at x y)
        (station-pixel x y seed)
        (if (some (fn [[dx dy]] (floor-at (+ x dx) (+ y dy))) [[2 0] [-2 0] [0 2] [0 -2]])
          5
          (if (> (noise-at x y (+ 4 seed)) 0.9) 3 4))))))

(defn- ocean-pixel [x y seed]
  (let [v (field x y seed)
        d (noise-at x y (+ 5 seed))]
    (cond
      (< v 0.34) 1
      (< v 0.44) (if (> d 0.9) 3 2)
      (< v 0.5)  (if (> d 0.6) 4 3)
      (< v 0.54) 8
      (< v 0.66) (if (> d 0.85) 6 5)
      (< v 0.78) (if (> d 0.8) 5 6)
      :else      (if (> d 0.7) 7 9))))

(defn- ice-pixel [x y seed]
  (let [v (field x y seed)
        d (noise-at x y (+ 3 seed))
        ;; Craters: a few rings, from the seed.
        crater (some (fn [i]
                       (let [cx (* 384 (noise-at i 1 seed)) cy (* 216 (noise-at i 2 seed))
                             r  (+ 5 (* 16 (noise-at i 3 seed)))
                             dist (Math/sqrt (+ (* (- x cx) (- x cx)) (* (- y cy) (- y cy))))]
                         (cond (< dist (- r 1.5)) (if (< (- y cy) 0) 6 5)
                               (< dist (+ r 0.5)) (if (< (- y cy) 0) 4 8)
                               :else nil)))
                     (range 7))]
    (or crater
        (cond
          (> d 0.985) 7
          (< v 0.38) 5
          (< v 0.48) 2
          (< v 0.62) (if (> d 0.75) 4 3)
          :else      (if (> d 0.5) 4 3)))))

(defn- void-pixel [x y seed]
  (let [d (noise-at x y seed)]
    (cond (> d 0.997) 5 (> d 0.993) 4 (> d 0.985) 7
          (> (field x y seed) 0.62) 8 :else 1)))

(def env-backdrops {"home" :station "marsh" :ocean "highlands" :ice})

(defn backdrop
  "The floor of environment `env` (an id) as a `w` by `h` sprite: a
  space station's rooms and corridors for home, an ocean and jungle planet for
  marsh, an ice moon for highlands, open space anywhere else."
  [env w h]
  (let [kind  (get env-backdrops (str env) :void)
        seed  (inc (mod (hash-bytes (map int (str env))) 997))
        w     (max 1 (min 640 (long w)))
        h     (max 1 (min 400 (long h)))
        px    (case kind :station (station-plan-pixel w h) :ocean ocean-pixel :ice ice-pixel void-pixel)]
    {:w w :h h :kind kind
     :data (vec (for [y (range h) x (range w)] (px x y seed)))
     ;; Index 0 is see-through, so the palette starts at 1.
     :palette (vec (rest (cons 0 (backdrop-palettes kind))))}))

(ns gensymbiosis.life.sprites
  "Pixel sprites for robots and viruses, made from their genomes.

  A robot is put together from parts, each drawn from masks, as in
  pixel-sprite-generator: a head (dome, box, visor or one eye, with a dish
  or antennae if it makes those proteins), a body (with lights or tanks),
  something to stand on (tread, wheel, legs, or it hovers) and arms if it
  makes an arm protein. A mask cell is 0 (empty), 1 (body or empty), 2
  (body or outline) or 3 (always body); which way each 1 or 2 goes is
  decided by a random seeded from a quarter of the genome's bytes (one
  quarter per part), so close relatives look alike and a mutation changes
  a pixel or two of one part. Colours come from the lineage's hue, and
  the robot's eyes show its state. `rig` gives the parts separately, so
  the canvas can move them on their own.

  A virus is a small glitchy packet: a 5 by 5 pattern read from its first
  bytes, mirrored, in hot colours.

  A sprite is {:w :h :data [index ...] :palette [colour ...]}: row by row,
  index 0 is transparent and the rest index into :palette."
  (:require [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]))

(def w 18)
(def h 21)

;; Robots are put together from parts, each drawn from masks. Mask cells:
;; 0 empty, 1 body half the time, 2 body three times in four, 3 body,
;; 4 an eye, 5 a light, 6 a dark plate. Head, body and lower masks are
;; half width, from the centre line outwards, and mirrored; an arm mask is
;; the left arm, flipped for the right.

(def head-masks
  "Head shapes, rows 2-7 of the head (rows 0-1 are for a dish or antennae)."
  {:dome    [[3 3 1 0] [3 3 3 2] [3 4 3 2] [3 3 3 2] [2 2 2 1] [3 1 0 0]]
   :box     [[3 3 3 2] [3 3 3 2] [3 3 4 2] [3 3 3 2] [3 3 3 2] [3 0 0 0]]
   :visor   [[3 3 2 0] [3 3 3 2] [4 4 4 2] [3 3 3 2] [2 2 1 0] [3 1 0 0]]
   :cyclops [[3 2 1 0] [3 3 3 1] [4 3 3 2] [3 3 3 2] [2 3 2 0] [3 0 0 0]]})

(def toppers
  "What sits on a head, by body part protein."
  {:antenna [[0 0 5 0] [0 0 3 0]]
   :dish    [[2 2 2 0] [3 0 0 0]]})

(def body-masks
  {:barrel [[3 3 3 2 0] [3 3 3 3 2] [3 3 3 3 2] [3 3 3 3 2] [3 3 3 3 2] [3 3 3 2 0] [2 2 1 0 0]]
   :taper  [[3 3 3 3 2] [3 3 3 3 2] [3 3 3 3 1] [3 3 3 2 0] [3 3 3 2 0] [3 3 2 0 0] [2 2 0 0 0]]
   :boxy   [[3 3 3 3 3] [3 3 3 3 2] [3 3 3 3 2] [3 3 3 3 2] [3 3 3 3 2] [3 3 3 3 3] [2 2 2 0 0]]})

(def body-extras
  "Overlays on the body, by part: [row cells]."
  {:panel [[2 [0 5 0 0 0]] [4 [6 6 0 0 0]]]
   :tank  [[1 [0 0 0 0 3]] [2 [0 0 0 0 3]] [3 [0 0 0 0 3]] [4 [0 0 0 0 3]]]})

(def lower-masks
  "What a robot stands on: its first of tread, wheel or legs, or it hovers."
  {:legs  [[3 2 0 0 0] [0 3 0 0 0] [0 3 0 0 0] [0 3 3 0 0]]
   :wheel [[3 2 0 0 0] [0 2 3 2 0] [0 3 6 3 0] [0 2 3 2 0]]
   :tread [[3 3 2 0 0] [3 3 3 3 2] [6 3 6 3 6] [3 3 3 3 2]]
   :hover [[3 2 0 0 0] [5 5 0 0 0] [0 0 0 0 0] [0 0 0 0 0]]})

(def arm-masks
  {:claw [[0 0 3] [0 3 3] [0 3 0] [0 2 0] [3 3 3] [3 0 3]]
   :ball [[0 0 3] [0 3 3] [0 3 0] [0 3 0] [2 3 2] [0 3 0]]})

(def layout
  "Where each part's mask goes in the whole robot: [x y] of its top left
  (full width, after mirroring)."
  {:head [5 1] :body [4 9] :legs [4 16] :arm-l [1 10] :arm-r [14 10]})

(defn- seeded
  "A little deterministic random from a seed: returns [n next-seed], n in
  0-1. (Park-Miller, so the page and the server agree.)"
  [seed]
  (let [s (mod (* 16807 (max 1 seed)) 2147483647)]
    [(/ s 2147483647.0) s]))

(defn- hash-bytes [bs]
  (reduce (fn [acc b] (mod (+ (* acc 31) (long b) 7) 2147483647)) 17 bs))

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

(defn- mirror [half-row] (vec (concat (reverse half-row) half-row)))

(defn- resolve-cells
  "Turn a mask's chance cells into codes, with a seeded random: 0 empty,
  :b body, :e eye, :l light, :d dark."
  [rows seed]
  (first
   (reduce (fn [[out seed] row]
             (let [[cells seed] (reduce (fn [[cs seed] v]
                                          (let [[n seed] (seeded seed)]
                                            [(conj cs (case (long v)
                                                        0 0 3 :b 4 :e 5 :l 6 :d
                                                        1 (if (< n 0.5) :b 0)
                                                        2 (if (< n 0.75) :b 0)
                                                        0))
                                             seed]))
                                        [[] seed] row)]
               [(conj out cells) seed]))
           [[] seed] rows)))

(defn- pick [m n] (let [ks (vec (sort (keys m)))] (m (ks (min (dec (count ks)) (long (* n (count ks))))))))

(defn- chunk-seed
  "A seed from quarter `i` of the genome, so a mutation mostly changes one
  part, and relatives look alike part by part."
  [genome i salt]
  (let [g (vec genome) n (count g)
        a (quot (* i n) 4) b (quot (* (inc i) n) 4)]
    (hash-bytes (conj (subvec g a (max a b)) salt))))

(defn- part-rows
  "Each part's cells, full width, for a robot with `genome` making `parts`."
  [genome parts]
  (let [parts (set parts)
        [n0 s0] (seeded (chunk-seed genome 0 1))
        top   (cond (and (parts :antenna) (parts :dish)) [[2 2 5 0] [3 0 3 0]]
                    (parts :antenna) (toppers :antenna)
                    (parts :dish)    (toppers :dish)
                    :else            [[0 0 0 0] [0 0 0 0]])
        head  (into top (pick head-masks n0))
        [n1 s1] (seeded (chunk-seed genome 1 2))
        body  (reduce (fn [rows [r cells]]
                        (update rows r (fn [row] (mapv (fn [a b] (if (pos? b) b a)) row cells))))
                      (pick body-masks n1)
                      (mapcat body-extras (filter parts [:tank :panel])))
        [_ s2] (seeded (chunk-seed genome 2 3))
        lower (lower-masks (or (some parts [:tread :wheel :legs]) :hover))
        [n3 s3] (seeded (chunk-seed genome 3 4))
        arm   (when (parts :arm) (resolve-cells (pick arm-masks n3) s3))]
    (cond-> {:head (mapv mirror (resolve-cells head s0))
             :body (mapv mirror (resolve-cells body s1))
             :legs (mapv mirror (resolve-cells lower s2))}
      arm (assoc :arm-l arm :arm-r (mapv (comp vec reverse) arm)))))

(def draw-order
  "Later parts cover earlier ones."
  [:arm-l :arm-r :legs :body :head])

(def outline-order
  "Who an outline pixel belongs to, when it touches two parts."
  [:head :body :arm-l :arm-r :legs])

(defn robot-palette
  "Outline, shade, body, highlight, light, eyes. The eyes show the state."
  [hue state]
  [(hsl->rgb hue 0.45 0.12)
   (hsl->rgb hue 0.55 0.32)
   (hsl->rgb hue 0.6 0.5)
   (hsl->rgb (+ hue 20) 0.7 0.72)
   (hsl->rgb (+ hue 150) 0.95 0.62)
   (get state-lights state 0xffe066)])

(defn- assemble
  "The whole robot as two grids: palette indexes, and which part owns
  each pixel."
  [rows]
  (let [cells (reduce (fn [g p]
                        (if-let [rs (rows p)]
                          (let [[x0 y0] (layout p)]
                            (reduce (fn [g [y row]]
                                      (reduce (fn [g [x c]]
                                                (if (and (not= 0 c) (< -1 (+ y0 y) h) (< -1 (+ x0 x) w))
                                                  (assoc-in g [(+ y0 y) (+ x0 x)] [c p])
                                                  g))
                                              g (map-indexed vector row)))
                                    g (map-indexed vector rs)))
                          g))
                      (vec (repeat h (vec (repeat w nil)))) draw-order)
        at    (fn [y x] (get-in cells [y x]))
        solid? (fn [y x] (some? (at y x)))]
    (for [y (range h) x (range w)]
      (if-let [[c p] (at y x)]
        [(case c
           :e 6 :l 5 :d 2
           (cond (not (solid? (inc y) x)) 2
                 (not (solid? (dec y) x)) 4
                 :else 3))
         p]
        (if-let [p (some (fn [p] (when (some (fn [[dy dx]] (= p (second (at (+ y dy) (+ x dx)))))
                                               [[-1 0] [1 0] [0 -1] [0 1]])
                                   p))
                         outline-order)]
          [1 p]
          [0 nil])))))

(defn rig
  "A robot as parts that move on their own: {:w :h :palette :parts [{:part
  :x :y :sprite} ...]}, x and y the part's top left within the whole
  robot, in sprite pixels. Every robot has a head, a body and something
  to stand on; arms only if it makes an arm protein."
  [genome parts hue state]
  (let [px   (vec (assemble (part-rows genome parts)))
        pal  (robot-palette (or hue 0) state)
        idx  (fn [x y] (nth px (+ x (* y w))))]
    {:w w :h h :palette pal
     :parts (vec (for [p draw-order
                       :let [xy (for [y (range h) x (range w) :when (= p (second (idx x y)))] [x y])]
                       :when (seq xy)
                       :let [xs (map first xy) ys (map second xy)
                             x0 (reduce min xs) x1 (reduce max xs)
                             y0 (reduce min ys) y1 (reduce max ys)
                             pw (inc (- x1 x0)) ph (inc (- y1 y0))]]
                   {:part p :x x0 :y y0
                    :sprite {:w pw :h ph :palette pal
                             :data (vec (for [y (range y0 (inc y1)) x (range x0 (inc x1))]
                                          (let [[i q] (idx x y)] (if (= q p) i 0))))}}))}))

(defn robot
  "A sprite for a robot with `genome` bytes, making `parts` (keywords), of
  lineage `hue`, in `state` (:S, :I, :R or :latent): its parts put
  together."
  [genome parts hue state]
  {:w w :h h :palette (robot-palette (or hue 0) state)
   :data (mapv first (assemble (part-rows genome parts)))})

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

(defn rig-of
  "The parts of an organism map's robot (see `rig`), or nil for a virus."
  [{:keys [kind genome hue state provirus]}]
  (when-not (= :virus kind)
    (let [genome (if (dna/byte-genome? genome) genome [])]
      (rig genome (:parts (dna/traits (dna/proteins genome))) hue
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
   :dunes   [0x2a1408 0x5a2e12 0x8a4a1a 0xc0702a 0xe8a048 0xffd07a 0xfff0c0 0x3a1c0c 0xa0582a]
   :canyon  [0x1a0810 0x3a1220 0x5e1e2a 0x8a2e30 0xb44a36 0xd8724a 0xf4a878 0x12050a 0x6a2a4e]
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

(defn- dunes-pixel
  "Dunes: ridges of sand in long waves, bright crests and dark troughs."
  [x y seed]
  (let [v (field x y seed)
        wave (Math/sin (+ (* 0.11 x) (* 0.05 y) (* 9 v)))
        d (noise-at x y (+ 6 seed))]
    (cond
      (> wave 0.92) (if (> d 0.5) 6 7)
      (> wave 0.6)  5
      (> wave 0.1)  (if (> d 0.9) 5 4)
      (> wave -0.5) (if (> d 0.93) 9 3)
      (> wave -0.85) 2
      :else (if (> d 0.8) 8 1))))

(defn- canyon-pixel
  "Canyon: red rock in steps, like a contour map: each step's edge dark,
  the high mesas bright, shadow in the lowest ground."
  [x y seed]
  (let [v    (* 7 (field x y seed))
        band (Math/floor v)
        frac (- v band)
        d    (noise-at x y (+ 4 seed))]
    (cond
      (< frac 0.08) 8
      (< band 1)    (if (> d 0.85) 9 1)
      :else         (let [c (min 7 (+ 1 (long band)))]
                      (if (> d 0.95) (min 7 (inc c)) c)))))

(def env-backdrops
  "The floor each place gets (gensymbiosis.life.places); places not named
  there are open space."
  (into {} (keep (fn [{:keys [id backdrop]}] (when backdrop [id backdrop]))) places/places))

(defn backdrop
  "The floor of environment `env` (an id) as a `w` by `h` sprite: a
  space station's rooms and corridors for home, an ocean and jungle planet for
  marsh, an ice moon for highlands, sand dunes for dunes, red rock for
  canyon, open space anywhere else."
  [env w h]
  (let [kind  (get env-backdrops (str env) :void)
        seed  (inc (mod (hash-bytes (map int (str env))) 997))
        w     (max 1 (min 640 (long w)))
        h     (max 1 (min 400 (long h)))
        px    (case kind :station (station-plan-pixel w h) :ocean ocean-pixel :ice ice-pixel
                :dunes dunes-pixel :canyon canyon-pixel void-pixel)]
    {:w w :h h :kind kind
     :data (vec (for [y (range h) x (range w)] (px x y seed)))
     ;; Index 0 is see-through, so the palette starts at 1.
     :palette (vec (rest (cons 0 (backdrop-palettes kind))))}))

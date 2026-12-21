(ns gensymbiosis.cells.sim
  "Cells in a dish: async-life's particle-life physics with food, energy,
  birth and death, shared by the browser and (later) the server.

  The force law, the wrapped distances and the grid come from async-life's
  sim.cljs. Every cell has a type; type t belongs to side (quot t per-side).
  Each cell carries its own genes, one attraction per type, and they follow
  its side's genome slowly (`:uptake`), so a nudge takes a few seconds to
  spread through the population. A newborn copies its parent's genes with a
  little noise.

  Cells burn energy all the time and more when alone. They eat from food
  sources that wander and rise and fall. A full cell divides; an empty one
  dies. The drive dial trades a pull toward food against an extra pull
  toward your own side.

  State lives in arrays updated in place, sized for the most cells the dish
  can hold, so a step allocates almost nothing. Dead cells are swapped with
  the last live one, so cells 0..n-1 are always the live ones."
  (:require [gensymbiosis.cells.config :as config]))

(defn- f64 [n] #?(:clj (double-array n) :cljs (js/Float64Array. n)))
(defn- i32 [n] #?(:clj (int-array n) :cljs (js/Int32Array. n)))

;; ---------------------------------------------------------------------------
;; The dish's own random numbers
;;
;; Every random choice inside the dish comes from a Park-Miller generator
;; whose state lives in the world, so a snapshot holds it too and a run
;; restored from a snapshot repeats exactly. Its products stay below 2^53,
;; so doubles compute it exactly on the JVM and in the browser alike.

(def ^:private rng-m 2147483647.0)

(defn rand!
  "The world's next random number in [0, 1)."
  [world]
  (let [^doubles st (:rng world)
        x (aget st 0)
        p (* x 48271.0)
        x' (- p (* rng-m (Math/floor (/ p rng-m))))]
    (aset st 0 x')
    (/ (- x' 1.0) (- rng-m 1.0))))

(defn- rand-unit! [world] (- (* 2.0 (rand! world)) 1.0))

(defn seed!
  "Restart the world's random numbers from `seed` (any positive integer)."
  [world seed]
  (aset ^doubles (:rng world) 0 (double (inc (mod (long seed) 2147483646))))
  world)
(defn- clamp-unit [v] (-> v (max -1.0) (min 1.0)))

;; ---------------------------------------------------------------------------
;; Force law (async-life's)

(defn force-kernel
  "Force at normalised distance `r` (0..1, where 1 is r-max) for attraction
  `a` in [-1, 1]. Below `beta` everything repels; between `beta` and 1 a
  triangular bump peaks at `a` halfway across."
  [r a beta]
  (cond
    (< r beta) (- (/ r beta) 1.0)
    (< r 1.0)  (* a (- 1.0 (/ (Math/abs (- (* 2.0 r) 1.0 beta))
                              (- 1.0 beta))))
    :else      0.0))

(defn wrap-delta
  "Shortest signed difference between two coordinates on a unit torus."
  [d]
  (- d (Math/round (double d))))

(defn wrap-pos [x]
  (let [p (- x (Math/floor x))]
    (if (< p 1.0) p 0.0)))

;; ---------------------------------------------------------------------------
;; Genomes

(defn side-of [cfg t] (quot t (:per-side cfg)))

(defn type-count [cfg] (* (:sides cfg) (:per-side cfg)))

(defn clamp-genome
  "Every number of a side's genome inside its range."
  [{:keys [within rival drive] :as g}]
  (assoc g
         :within (mapv #(mapv clamp-unit %) within)
         :rival  (mapv clamp-unit rival)
         :drive  (-> (double drive) (max 0.0) (min 1.0))))

(defn target-matrix
  "The full k×k matrix the sides' genomes describe, flat: row i, column j
  is how type i treats type j."
  [cfg sides]
  (let [per (:per-side cfg)
        k   (type-count cfg)
        m   (f64 (* k k))]
    (dotimes [i k]
      (let [si (quot i per)
            g  (nth sides si)]
        (dotimes [j k]
          (aset ^doubles m (+ (* i k) j)
                (double (if (= si (quot j per))
                          (get-in g [:within (mod i per) (mod j per)] 0.0)
                          (get-in g [:rival (mod i per)] 0.0)))))))
    m))

(defn drift-genome
  "A genome wandered for `secs` seconds at `rate` per second: each number
  moves by up to rate·secs either way."
  ([g rate secs] (drift-genome g rate secs rand))
  ([g rate secs rnd]
   (let [d     (* rate secs)
         shake (fn [v] (+ v (* d (- (* 2.0 (rnd)) 1.0))))]
     (clamp-genome (-> g
                       (update :within (fn [w] (mapv #(mapv shake %) w)))
                       (update :rival #(mapv shake %)))))))

(defn drift-rate
  "How fast a genome drifts after `untended` seconds without a nudge."
  [cfg untended]
  (let [{:keys [drift-base drift-max drift-ramp]} cfg]
    (+ drift-base (* (- drift-max drift-base) (min 1.0 (/ untended drift-ramp))))))

(defn tune-toward
  "Move genome `g` the fraction `frac` of the way to `ideal`."
  [g ideal frac]
  (let [mix (fn [a b] (+ a (* frac (- b a))))]
    (clamp-genome
     (assoc g
            :within (mapv (fn [r ri] (mapv mix r ri)) (:within g) (:within ideal))
            :rival  (mapv mix (:rival g) (:rival ideal))
            :drive  (mix (:drive g) (:drive ideal))))))

(defn genome-distance
  "Mean absolute difference between two genomes' matrices."
  [a b]
  (let [xs (concat (flatten (:within a)) (:rival a))
        ys (concat (flatten (:within b)) (:rival b))]
    (/ (reduce + (map #(Math/abs (double (- %1 %2))) xs ys)) (count xs))))

;; ---------------------------------------------------------------------------
;; World

(defn live-count [world] (aget ^ints (:n world) 0))

(defn- in-dish
  "A random point within `r` of (cx, cy), pulled inside the dish."
  [world cfg cx cy r]
  (let [a  (* 2.0 Math/PI (rand! world))
        d  (* r (Math/sqrt (rand! world)))
        x  (+ cx (* d (Math/cos a)))
        y  (+ cy (* d (Math/sin a)))
        dx (- x 0.5) dy (- y 0.5)
        l  (Math/sqrt (+ (* dx dx) (* dy dy)))
        R  (- (:dish-radius cfg) (:wall-width cfg))]
    (if (> l R)
      [(+ 0.5 (* R (/ dx l))) (+ 0.5 (* R (/ dy l)))]
      [x y])))

(defn make-world
  "A dish with each side's cells gathered in its own half, every cell's
  genes set from its side's genome, and food sources scattered about.
  The same `seed` (default: a random one) gives the same dish."
  ([cfg sides] (make-world cfg sides (inc (rand-int 2000000000))))
  ([cfg sides seed]
   (let [k      (type-count cfg)
         per    (:per-side cfg)
         cap    (* (:sides cfg) (:side-cap cfg))
         m      (:food-sources cfg)
         world  {:cap cap :k k
                 :n (i32 1)
                 :xs (f64 cap) :ys (f64 cap) :vxs (f64 cap) :vys (f64 cap)
                 :fxs (f64 cap) :fys (f64 cap) :energy (f64 cap)
                 :types (i32 cap) :nbrs (i32 cap) :kins (i32 cap)
                 :cell-of (i32 cap) :order (i32 cap)
                 :genes (f64 (* cap k))
                ;; :rad is each source's eating reach; a planted patch
                ;; (see plant-patch!) has a bigger one and stays put
                 :food {:xs (f64 m) :ys (f64 m) :vxs (f64 m) :vys (f64 m)
                        :stock (f64 m) :phase (f64 m) :rad (f64 m)}
                ;; seconds of dish time so far
                 :clock (f64 1)
                ;; the random number generator's state
                 :rng (f64 1)
                ;; per side: born, starved, died alone, eaten
                 :tally {:born (f64 (:sides cfg)) :starved (f64 (:sides cfg))
                         :lonely (f64 (:sides cfg)) :eaten (f64 (:sides cfg))}}
         target (target-matrix cfg sides)
         {:keys [xs ys types energy genes]} world
         n      (* (:sides cfg) (:start-per-side cfg))]
     (seed! world seed)
     (aset ^ints (:n world) 0 (int n))
     (dotimes [s (:sides cfg)]
       (let [a  (+ (* Math/PI 0.5) (* 2.0 Math/PI (/ s (:sides cfg))))
             off (if (= 1 (:sides cfg)) 0.0 0.22)
             cx (+ 0.5 (* off (Math/cos a)))
             cy (+ 0.5 (* off (Math/sin a)))]
         (dotimes [q (:start-per-side cfg)]
           (let [i     (+ (* s (:start-per-side cfg)) q)
                 t     (+ (* s per) (mod q per))
                 [x y] (in-dish world cfg cx cy (:start-spread cfg 0.2))]
             (aset ^doubles xs i (double x))
             (aset ^doubles ys i (double y))
             (aset ^ints types i (int t))
             (aset ^doubles energy i (* (:start-energy cfg) (+ 0.5 (rand! world))))
             (dotimes [c k]
               (aset ^doubles genes (+ (* k i) c) (aget ^doubles target (+ (* k t) c))))))))
     (let [{:keys [xs ys stock phase rad]} (:food world)]
       (dotimes [f m]
         (let [[x y] (in-dish world cfg 0.5 0.5 0.35)]
           (aset ^doubles rad f (double (:food-radius cfg)))
           (aset ^doubles xs f (double x))
           (aset ^doubles ys f (double y))
           (aset ^doubles stock f (* 0.5 (:food-stock cfg)))
           (aset ^doubles phase f (* 2.0 Math/PI (/ f m))))))
     world)))

;; ---------------------------------------------------------------------------
;; Forces

(defn grid-size [r-max] (int (Math/floor (/ 1.0 r-max))))

(defn- cell-coord [g x] (min (dec g) (int (* x g))))

(defn- build-grid!
  "Counting-sort live cells into a g×g grid. Fills :cell-of and :order and
  returns the cell start offsets."
  [world g]
  (let [{:keys [xs ys cell-of order]} world
        n      (live-count world)
        ncells (* g g)
        starts (i32 (inc ncells))
        filled (i32 ncells)]
    (dotimes [i n]
      (let [c (+ (* g (cell-coord g (aget ^doubles ys i)))
                 (cell-coord g (aget ^doubles xs i)))]
        (aset ^ints cell-of i (int c))
        (aset ^ints starts (inc c) (int (inc (aget ^ints starts (inc c)))))))
    (dotimes [c ncells]
      (aset ^ints starts (inc c) (int (+ (aget ^ints starts (inc c)) (aget ^ints starts c)))))
    (dotimes [i n]
      (let [c    (aget ^ints cell-of i)
            slot (+ (aget ^ints starts c) (aget ^ints filled c))]
        (aset ^ints order slot (int i))
        (aset ^ints filled c (int (inc (aget ^ints filled c))))))
    starts))

(defn compute-forces!
  "Cell-to-cell forces into :fxs/:fys, and neighbour counts (all, and own
  side) into :nbrs/:kins. A same-side pair gets an extra pull when its
  side's drive leans toward staying together. With (:invert cfg), every
  pull is turned inside out (a kick)."
  [world cfg ^doubles bonus]
  (let [{:keys [k xs ys types genes fxs fys nbrs kins cell-of order]} world
        {:keys [r-max beta per-side invert]} cfg
        sign   (if invert -1.0 1.0)
        n      (live-count world)
        g      (grid-size r-max)
        starts (build-grid! world g)
        ;; the running force (x, y) and counts (all, own side) for one cell:
        ;; arrays, so the innermost loops allocate nothing
        sum    (f64 2)
        seen   (i32 2)]
    (dotimes [i n]
      (let [xi (aget ^doubles xs i)
            yi (aget ^doubles ys i)
            ti (aget ^ints types i)
            si (quot ti per-side)
            bi (aget bonus si)
            gi (* k i)
            c  (aget ^ints cell-of i)
            cx (mod c g)
            cy (quot c g)]
        (aset ^doubles sum 0 0.0)
        (aset ^doubles sum 1 0.0)
        (aset ^ints seen 0 (int 0))
        (aset ^ints seen 1 (int 0))
        (dotimes [o 9]
          (let [nc  (+ (* g (mod (+ cy (quot o 3) -1) g))
                       (mod (+ cx (mod o 3) -1) g))
                end (aget ^ints starts (inc nc))]
            (loop [s (aget ^ints starts nc)]
              (when (< s end)
                (let [j (aget ^ints order s)]
                  (when-not (== i j)
                    (let [rx (wrap-delta (- (aget ^doubles xs j) xi))
                          ry (wrap-delta (- (aget ^doubles ys j) yi))
                          r  (Math/sqrt (+ (* rx rx) (* ry ry)))]
                      (when (and (> r 0.0) (< r r-max))
                        (let [tj   (aget ^ints types j)
                              own? (== si (quot tj per-side))
                              a    (* sign (+ (aget ^doubles genes (+ gi tj)) (if own? bi 0.0)))
                              f    (double (force-kernel (/ r r-max) a beta))]
                          (aset ^doubles sum 0 (+ (aget ^doubles sum 0) (* (/ rx r) f)))
                          (aset ^doubles sum 1 (+ (aget ^doubles sum 1) (* (/ ry r) f)))
                          (aset ^ints seen 0 (int (inc (aget ^ints seen 0))))
                          (when own? (aset ^ints seen 1 (int (inc (aget ^ints seen 1))))))))))
                (recur (inc s))))))
        (aset ^doubles fxs i (aget ^doubles sum 0))
        (aset ^doubles fys i (aget ^doubles sum 1))
        (aset ^ints nbrs i (aget ^ints seen 0))
        (aset ^ints kins i (aget ^ints seen 1))))
    world))

;; ---------------------------------------------------------------------------
;; Food

(defn food-strength
  "How strongly source `f` is flowing now, 0..1: it rises and falls."
  [world cfg f]
  (let [t (aget ^doubles (:clock world) 0)
        p (aget ^doubles (get-in world [:food :phase]) f)]
    (+ 0.5 (* 0.5 (Math/sin (+ p (/ (* 2.0 Math/PI t) (:food-period cfg))))))))

(defn patch?
  "Whether food source `f` is a planted patch (bigger, and it stays put)."
  [world cfg f]
  (> (aget ^doubles (get-in world [:food :rad]) f) (:food-radius cfg)))

(defn plant-patch!
  "Turn food source 0 into one big patch at x, y: full, still, with a wide
  reach. It shrinks as cells eat and grows back at (:patch-regen cfg)."
  [world cfg x y]
  (let [{:keys [xs ys vxs vys stock rad]} (:food world)]
    (aset ^doubles xs 0 (double x))
    (aset ^doubles ys 0 (double y))
    (aset ^doubles vxs 0 0.0)
    (aset ^doubles vys 0 0.0)
    (aset ^doubles stock 0 (double (:patch-stock cfg)))
    (aset ^doubles rad 0 (double (:patch-radius cfg)))
    world))

(defn release-patch!
  "Let a planted patch go back to being an ordinary wandering source."
  [world cfg]
  (let [{:keys [stock rad]} (:food world)]
    (aset ^doubles rad 0 (double (:food-radius cfg)))
    (aset ^doubles stock 0 (min (aget ^doubles stock 0) (double (:food-stock cfg))))
    world))

(defn cells-centre
  "The mean position of the live cells, [x y]."
  [world]
  (let [n (live-count world)
        {:keys [xs ys]} world]
    (if (zero? n) [0.5 0.5]
        [(/ (reduce + (map #(aget ^doubles xs %) (range n))) n)
         (/ (reduce + (map #(aget ^doubles ys %) (range n))) n)])))

(defn patch-spot
  "Where to plant the food patch: a step from the cells' centre toward the
  middle of the dish (or to one side when they're already in the middle),
  far enough to need steering, inside the dish."
  [world cfg]
  (let [[cx cy] (cells-centre world)
        dx (- 0.5 cx) dy (- 0.5 cy)
        d  (Math/sqrt (+ (* dx dx) (* dy dy)))
        a  (if (> d 0.05) (Math/atan2 dy dx) (* 2.0 Math/PI (rand! world)))
        step (:patch-step cfg 0.2)
        x  (+ cx (* step (Math/cos a)))
        y  (+ cy (* step (Math/sin a)))
        ex (- x 0.5) ey (- y 0.5)
        e  (Math/sqrt (+ (* ex ex) (* ey ey)))
        R  (- (:dish-radius cfg) (:patch-radius cfg) 0.02)]
    (if (> e R) [(+ 0.5 (* R (/ ex e))) (+ 0.5 (* R (/ ey e)))] [x y])))

(defn- move-food!
  "Sources wander slowly, stay inside the dish, and refill as they flow.
  A planted patch stays put and grows back at its own steady rate."
  [world cfg dt]
  (let [{:keys [xs ys vxs vys stock]} (:food world)
        sp (:food-speed cfg)
        R  (- (:dish-radius cfg) 0.08)]
    (dotimes [f (:food-sources cfg)]
      (if (patch? world cfg f)
        (aset ^doubles stock f
              (min (double (:patch-stock cfg))
                   (+ (aget ^doubles stock f) (* dt (:patch-regen cfg)))))
        (let [vx (+ (* 0.98 (aget ^doubles vxs f)) (* 0.2 sp (rand-unit! world)))
              vy (+ (* 0.98 (aget ^doubles vys f)) (* 0.2 sp (rand-unit! world)))
              l  (Math/sqrt (+ (* vx vx) (* vy vy)))
              [vx vy] (if (> l sp) [(* sp (/ vx l)) (* sp (/ vy l))] [vx vy])
              x  (+ (aget ^doubles xs f) (* dt vx))
              y  (+ (aget ^doubles ys f) (* dt vy))
              dx (- x 0.5) dy (- y 0.5)
              d  (Math/sqrt (+ (* dx dx) (* dy dy)))
            ;; at the rim, turn back toward the middle
              [x y vx vy] (if (> d R)
                            [(+ 0.5 (* R (/ dx d))) (+ 0.5 (* R (/ dy d))) (- vx) (- vy)]
                            [x y vx vy])]
          (aset ^doubles xs f (double x))
          (aset ^doubles ys f (double y))
          (aset ^doubles vxs f (double vx))
          (aset ^doubles vys f (double vy))
          (aset ^doubles stock f
                (min (:food-stock cfg)
                     (+ (aget ^doubles stock f) (* dt (:food-regen cfg) (food-strength world cfg f))))))))))

;; ---------------------------------------------------------------------------
;; Life and death

(defn- copy-cell!
  "Move cell `from` into slot `to`, with whatever a game keeps about each
  cell in arrays of its own, listed under :extra in the world."
  [world from to]
  (let [{:keys [k xs ys vxs vys energy types genes extra]} world]
    (doseq [a extra]
      (aset ^doubles a to (aget ^doubles a from)))
    (doseq [a [xs ys vxs vys energy]]
      (aset ^doubles a to (aget ^doubles a from)))
    (aset ^ints types to (aget ^ints types from))
    (dotimes [c k]
      (aset ^doubles genes (+ (* k to) c) (aget ^doubles genes (+ (* k from) c))))))

(defn side-counts
  "How many live cells each side has."
  [world cfg]
  (let [counts (i32 (:sides cfg))
        types  (:types world)]
    (dotimes [i (live-count world)]
      (let [s (side-of cfg (aget ^ints types i))]
        (aset ^ints counts s (int (inc (aget ^ints counts s))))))
    (vec counts)))

(defn add-cells!
  "Drop up to `m` new cells of type `t` around x, y (within `r`), each with
  the starting energy and genes from `sides`. Stops at the side's cap.
  Returns how many were added."
  [world cfg sides t x y m r]
  (let [{:keys [k xs ys vxs vys energy types genes n]} world
        target (target-matrix cfg sides)
        s      (side-of cfg t)
        room   (- (:side-cap cfg) (nth (side-counts world cfg) s))
        m      (max 0 (min m room (- (:cap world) (aget ^ints n 0))))]
    (dotimes [_ m]
      (let [j     (aget ^ints n 0)
            [px py] (in-dish world cfg x y r)]
        (aset ^doubles xs j (double px))
        (aset ^doubles ys j (double py))
        (aset ^doubles vxs j 0.0)
        (aset ^doubles vys j 0.0)
        (aset ^doubles energy j (double (:start-energy cfg)))
        (aset ^ints types j (int t))
        (dotimes [c k]
          (aset ^doubles genes (+ (* k j) c) (aget ^doubles target (+ (* k t) c))))
        (aset ^ints n 0 (int (inc j)))))
    m))

(defn transmute!
  "Turn up to `m` cells within `r` of x, y, nearest first, into type `t`
  (same side only), with that type's genes from `sides`. Returns how many
  changed."
  [world cfg sides t x y m r]
  (let [{:keys [k xs ys types genes]} world
        target (target-matrix cfg sides)
        s      (side-of cfg t)
        near   (->> (range (live-count world))
                    (keep (fn [i]
                            (let [dx (- (aget ^doubles xs i) x) dy (- (aget ^doubles ys i) y)
                                  d2 (+ (* dx dx) (* dy dy))
                                  ti (aget ^ints types i)]
                              (when (and (< d2 (* r r)) (not= ti t) (= s (side-of cfg ti)))
                                [d2 i]))))
                    (sort-by first)
                    (take m))]
    (doseq [[_ i] near]
      (aset ^ints types i (int t))
      (dotimes [c k]
        (aset ^doubles genes (+ (* k i) c) (aget ^doubles target (+ (* k t) c)))))
    (count near)))

(defn- tally! [world cfg key t]
  (let [^doubles a (get-in world [:tally key])
        s (side-of cfg t)]
    (aset a s (inc (aget a s)))))

(defn- cull!
  "Remove cells with no energy left, swapping the last live cell into each
  hole. A cell that dies with too few neighbours died alone. With a
  (:type-floor cfg), a type down to that many cells loses no more: its
  last cells hold on with nothing in reserve (resting) until food comes."
  [world cfg]
  (let [{:keys [energy types nbrs n]} world
        floor  (:type-floor cfg)
        counts (when floor
                 (let [c (i32 (type-count cfg))]
                   (dotimes [i (aget ^ints n 0)]
                     (let [t (aget ^ints types i)] (aset ^ints c t (int (inc (aget ^ints c t))))))
                   c))]
    (loop [i 0]
      (when (< i (aget ^ints n 0))
        (if (<= (aget ^doubles energy i) 0.0)
          (let [t (aget ^ints types i)]
            (if (and counts (<= (aget ^ints counts t) floor))
              (do (aset ^doubles energy i 0.0)
                  (recur (inc i)))
              (let [last (dec (aget ^ints n 0))]
                (tally! world cfg (if (< (aget ^ints nbrs i) (:lonely-below cfg)) :lonely :starved) t)
                (when counts (aset ^ints counts t (int (dec (aget ^ints counts t)))))
                (copy-cell! world last i)
                (aset ^ints nbrs i (aget ^ints nbrs last))
                (aset ^ints n 0 (int last))
                (recur i))))
          (recur (inc i)))))
    world))

(defn- divide!
  "Full cells split in two while their side has room. The child is born
  beside its parent with half the energy and slightly changed genes."
  [world cfg]
  (let [{:keys [k xs ys vxs vys energy types genes n]} world
        counts (i32 (:sides cfg))
        _      (doseq [[s c] (map-indexed vector (side-counts world cfg))]
                 (aset ^ints counts s (int c)))
        n0     (aget ^ints n 0)
        spread (* 0.3 (:r-max cfg))]
    (dotimes [i n0]
      (let [t (aget ^ints types i)
            s (side-of cfg t)
            j (aget ^ints n 0)]
        (when (and (>= (aget ^doubles energy i) (:divide-at cfg))
                   (< (aget ^ints counts s) (:side-cap cfg))
                   (< j (:cap world)))
          (let [half (* 0.5 (aget ^doubles energy i))]
            (aset ^doubles energy i half)
            (aset ^doubles energy j half)
            (aset ^doubles xs j (wrap-pos (+ (aget ^doubles xs i) (* spread (rand-unit! world)))))
            (aset ^doubles ys j (wrap-pos (+ (aget ^doubles ys i) (* spread (rand-unit! world)))))
            (aset ^doubles vxs j (aget ^doubles vxs i))
            (aset ^doubles vys j (aget ^doubles vys i))
            (aset ^ints types j (int t))
            (dotimes [c k]
              (aset ^doubles genes (+ (* k j) c)
                    (clamp-unit (+ (aget ^doubles genes (+ (* k i) c))
                                   (* (:mutation cfg) (rand-unit! world))))))
            (aset ^ints counts s (int (inc (aget ^ints counts s))))
            (aset ^ints n 0 (int (inc j)))
            (tally! world cfg :born t)))))
    world))

;; ---------------------------------------------------------------------------
;; Step

(defn step!
  "Advance the dish by one step of (:dt cfg) seconds, in place, with the
  sides' genomes as they stand now. `scents` are [x y strength] points that
  draw every cell within (:scent-sense cfg), whatever its drive. With (:wrap
  cfg) there is no dish: a cell leaving one edge comes in at the other."
  ([world cfg sides] (step! world cfg sides nil))
  ([world cfg sides scents]
   (let [{:keys [dt r-max friction-half-life force-factor dish-radius wall-width wall-force
                 metabolism lonely-below lonely-cost crowd-above crowd-cost uptake food-sense
                 food-pull bite cohesion per-side wrap]} cfg
         k      (:k world)
         bonus  (f64 (:sides cfg))
         drives (f64 (:sides cfg))
         _      (doseq [[s g] (map-indexed vector sides)]
                  (aset ^doubles drives s (double (:drive g)))
                  (aset ^doubles bonus s (* cohesion (- 1.0 (:drive g)))))
         _      (compute-forces! world cfg bonus)
         target (target-matrix cfg sides)
         {:keys [xs ys vxs vys fxs fys energy types nbrs genes]} world
         {fx :xs fy :ys stock :stock frad :rad} (:food world)
         ^doubles eaten (get-in world [:tally :eaten])
         n        (live-count world)
         friction (Math/pow 0.5 (/ dt friction-half-life))
         scale    (* dt r-max force-factor)
         take     (min 1.0 (* uptake dt))
         inner    (- dish-radius wall-width)
         sources  (long (:food-sources cfg))
         scent-r  (double (:scent-sense cfg 0.3))
         scent-p  (double (:scent-pull cfg 1.0))
         scents   (f64 (mapcat identity scents))
         nscents  (quot (alength ^doubles scents) 3)
         ;; what one cell feels besides its neighbours (x, y) and what it
         ;; ate: an array, so the loops over cells allocate nothing
         feel     (f64 3)]
     (dotimes [i n]
       (let [x  (aget ^doubles xs i)
             y  (aget ^doubles ys i)
             t  (aget ^ints types i)
             s  (quot t per-side)
             dr (aget drives s)
             _  (do (aset ^doubles feel 0 0.0)
                    (aset ^doubles feel 1 0.0)
                    (aset ^doubles feel 2 0.0))
            ;; food: pull toward sources in reach, and eat from one close by
             _  (dotimes [f sources]
                  (let [dx (- (aget ^doubles fx f) x)
                        dy (- (aget ^doubles fy f) y)
                        d  (Math/sqrt (+ (* dx dx) (* dy dy)))]
                    (when (and (> d 1e-6) (< d food-sense))
                      (let [p (double (* dr food-pull (- 1.0 (/ d food-sense))))]
                        (aset ^doubles feel 0 (+ (aget ^doubles feel 0) (* p (/ dx d))))
                        (aset ^doubles feel 1 (+ (aget ^doubles feel 1) (* p (/ dy d))))))
                    (when (and (< d (aget ^doubles frad f)) (zero? (aget ^doubles feel 2)))
                      (let [got (double (min (* bite dt) (aget ^doubles stock f)))]
                        (when (pos? got)
                          (aset ^doubles stock f (- (aget ^doubles stock f) got)))
                        (aset ^doubles feel 2 (+ (aget ^doubles feel 2) got))))))
            ;; scents the player dropped
             _  (dotimes [q nscents]
                  (let [dx (- (aget ^doubles scents (* 3 q)) x)
                        dy (- (aget ^doubles scents (+ 1 (* 3 q))) y)
                        dx (double (if wrap (wrap-delta dx) dx))
                        dy (double (if wrap (wrap-delta dy) dy))
                        d  (Math/sqrt (+ (* dx dx) (* dy dy)))]
                    (when (and (> d 1e-6) (< d scent-r))
                      (let [p (* scent-p (aget ^doubles scents (+ 2 (* 3 q))) (- 1.0 (/ d scent-r)))]
                        (aset ^doubles feel 0 (+ (aget ^doubles feel 0) (* p (/ dx d))))
                        (aset ^doubles feel 1 (+ (aget ^doubles feel 1) (* p (/ dy d))))))))
             px  (aget ^doubles feel 0)
             py  (aget ^doubles feel 1)
             ate (aget ^doubles feel 2)
            ;; the dish wall pushes back toward the middle
             dx (- x 0.5) dy (- y 0.5)
             d  (Math/sqrt (+ (* dx dx) (* dy dy)))
             wall (if (and (not wrap) (> d inner)) (* wall-force (/ (- d inner) wall-width)) 0.0)
             wx (if (zero? wall) 0.0 (- (* wall (/ dx d))))
             wy (if (zero? wall) 0.0 (- (* wall (/ dy d))))
             vx (+ (* friction (aget ^doubles vxs i))
                   (* scale (+ (aget ^doubles fxs i) px wx)))
             vy (+ (* friction (aget ^doubles vys i))
                   (* scale (+ (aget ^doubles fys i) py wy)))
             nx (+ x (* dt vx))
             ny (+ y (* dt vy))
            ;; never past the rim
             ddx (- nx 0.5) ddy (- ny 0.5)
             dd  (Math/sqrt (+ (* ddx ddx) (* ddy ddy)))
             nx (cond wrap               (wrap-pos nx)
                      (> dd dish-radius) (+ 0.5 (* dish-radius (/ ddx dd)))
                      :else              nx)
             ny (cond wrap               (wrap-pos ny)
                      (> dd dish-radius) (+ 0.5 (* dish-radius (/ ddy dd)))
                      :else              ny)]
         (aset ^doubles vxs i (double vx))
         (aset ^doubles vys i (double vy))
         (aset ^doubles xs i (double nx))
         (aset ^doubles ys i (double ny))
         (when (pos? ate) (aset eaten s (+ (aget eaten s) ate)))
         (aset ^doubles energy i
               (- (+ (aget ^doubles energy i) ate)
                  (* dt metabolism)
                  (let [nb (aget ^ints nbrs i)]
                    (cond (< nb lonely-below) (* dt lonely-cost)
                          (> nb crowd-above)  (* dt crowd-cost (- nb crowd-above))
                          :else               0.0))))
        ;; genes follow the side's genome
         (let [gi (* k i) row (* k t)]
           (dotimes [c k]
             (let [g (aget ^doubles genes (+ gi c))]
               (aset ^doubles genes (+ gi c)
                     (+ g (* take (- (aget ^doubles target (+ row c)) g)))))))))
     (move-food! world cfg dt)
     (cull! world cfg)
     (divide! world cfg)
     (aset ^doubles (:clock world) 0 (+ (aget ^doubles (:clock world) 0) dt))
     world)))

(defn clock [world] (aget ^doubles (:clock world) 0))

(defn shift-genes!
  "Every cell's genes moved at once by the change from genomes `before` to
  `after` (one per side), instead of drifting there at (:uptake cfg): each
  cell keeps its own difference from its side's genome."
  [world cfg before after]
  (let [k     (:k world)
        old   (target-matrix cfg before)
        new   (target-matrix cfg after)
        {:keys [genes types]} world]
    (dotimes [i (live-count world)]
      (let [gi (* k i) row (* k (aget ^ints types i))]
        (dotimes [c k]
          (let [v (+ (aget ^doubles genes (+ gi c))
                     (- (aget ^doubles new (+ row c)) (aget ^doubles old (+ row c))))]
            (aset ^doubles genes (+ gi c) (double (clamp-unit v)))))))
    world))

(defn togetherness
  "For each side, the mean number of own-side neighbours per cell in the
  last step: how bound together its cells are."
  [world cfg]
  (let [sums (f64 (:sides cfg))
        cnts (f64 (:sides cfg))
        {:keys [types kins]} world]
    (dotimes [i (live-count world)]
      (let [s (side-of cfg (aget ^ints types i))]
        (aset ^doubles sums s (+ (aget ^doubles sums s) (aget ^ints kins i)))
        (aset ^doubles cnts s (inc (aget ^doubles cnts s)))))
    (mapv (fn [s] (if (pos? (aget ^doubles cnts s)) (/ (aget ^doubles sums s) (aget ^doubles cnts s)) 0.0))
          (range (:sides cfg)))))

(defn tally
  "Births, deaths and food eaten so far, per side."
  [world]
  (into {} (map (fn [[k a]] [k (vec a)])) (:tally world)))

(defn run
  "Step a fresh dish for `secs` seconds of dish time with fixed genomes;
  for tuning numbers from a REPL. Returns counts and the tally."
  ([secs] (run config/config [config/your-start config/rival-ideal] secs))
  ([cfg sides secs]
   (let [w (make-world cfg sides)]
     (dotimes [_ (int (/ secs (:dt cfg)))] (step! w cfg sides))
     {:counts (side-counts w cfg) :together (togetherness w cfg) :tally (tally w)})))

;; ---------------------------------------------------------------------------
;; Snapshots

(defn- copy-array [a]
  #?(:clj  (if (instance? (Class/forName "[I") a) (aclone ^ints a) (aclone ^doubles a))
     :cljs (.slice a)))

(def ^:private array-keys
  [:n :xs :ys :vxs :vys :fxs :fys :energy :types :nbrs :kins :genes :clock :rng])

(defn snapshot
  "A copy of everything that changes as the dish runs. Restoring it with
  `restore!` and running the same steps repeats the run exactly."
  [world]
  (-> (reduce (fn [m k] (assoc m k (copy-array (get world k)))) world array-keys)
      (update :food #(update-vals % copy-array))
      (update :tally #(update-vals % copy-array))))

(defn restore!
  "Put `snap` (from `snapshot`) back into `world`, in place."
  [world snap]
  (let [put! (fn [to from]
               #?(:clj  (System/arraycopy from 0 to 0 (java.lang.reflect.Array/getLength from))
                  :cljs (.set to from)))]
    (doseq [k array-keys] (put! (get world k) (get snap k)))
    (doseq [k (keys (:food world))] (put! (get-in world [:food k]) (get-in snap [:food k])))
    (doseq [k (keys (:tally world))] (put! (get-in world [:tally k]) (get-in snap [:tally k])))
    world))

(defn same-state?
  "Whether two worlds (or snapshots) hold exactly the same cells and food."
  [a b]
  (let [n (live-count a)
        eq (fn [k len] (every? #(== (aget ^doubles (get a k) %) (aget ^doubles (get b k) %)) (range len)))]
    (and (= n (live-count b))
         (every? #(eq % n) [:xs :ys :vxs :vys :energy])
         (every? #(== (aget ^ints (:types a) %) (aget ^ints (:types b) %)) (range n))
         (== (aget ^doubles (:rng a) 0) (aget ^doubles (:rng b) 0)))))

;; ---------------------------------------------------------------------------
;; Colonies

(defn colonies
  "Groups of cells linked by chains of neighbours closer than (:link cfg)
  times r-max, biggest first, each {:n :cx :cy :rim :spin :types}. Colonies
  smaller than (:colony-min cfg) are left out. :spin is the colony's
  turning, -1..1: how much of its cells' motion goes round its middle;
  :turn is how fast that is; :rim is the share of its cells against the
  dish wall."
  [world cfg]
  (let [n      (live-count world)
        {:keys [xs ys vxs vys types]} world
        link   (* (:link cfg 0.5) (:r-max cfg))
        g      (grid-size (:r-max cfg))
        _      (build-grid! world g)
        cell-of (:cell-of world)
        order  (:order world)
        starts (let [st (i32 (inc (* g g)))]
                 (dotimes [i n]
                   (let [c (aget ^ints cell-of i)]
                     (aset ^ints st (inc c) (int (inc (aget ^ints st (inc c)))))))
                 (dotimes [c (* g g)]
                   (aset ^ints st (inc c) (int (+ (aget ^ints st (inc c)) (aget ^ints st c)))))
                 st)
        parent (i32 n)
        root   (fn [i]
                 ;; path halving, so long chains stay short
                 (loop [i i]
                   (let [p (aget ^ints parent i)]
                     (if (== p i) i
                         (let [gp (aget ^ints parent p)]
                           (aset ^ints parent i (int gp))
                           (recur gp))))))]
    (dotimes [i n] (aset ^ints parent i (int i)))
    (dotimes [i n]
      (let [c  (aget ^ints cell-of i)
            cx (mod c g) cy (quot c g)
            xi (aget ^doubles xs i) yi (aget ^doubles ys i)]
        (dotimes [o 9]
          (let [nc (+ (* g (mod (+ cy (quot o 3) -1) g)) (mod (+ cx (mod o 3) -1) g))]
            (loop [s (aget ^ints starts nc)]
              (when (< s (aget ^ints starts (inc nc)))
                (let [j (aget ^ints order s)]
                  (when (< i j)
                    (let [rx (wrap-delta (- (aget ^doubles xs j) xi))
                          ry (wrap-delta (- (aget ^doubles ys j) yi))]
                      (when (< (+ (* rx rx) (* ry ry)) (* link link))
                        (let [a (root i) b (root j)]
                          (when-not (== a b) (aset ^ints parent a (int b))))))))
                (recur (inc s))))))))
    (let [groups (vals (group-by root (range n)))]
      (->> groups
           (filter #(>= (count %) (:colony-min cfg 5)))
           (map (fn [ids]
                  (let [m   (count ids)
                        cx  (/ (reduce + (map #(aget ^doubles xs %) ids)) m)
                        cy  (/ (reduce + (map #(aget ^doubles ys %) ids)) m)
                        vx  (/ (reduce + (map #(aget ^doubles vxs %) ids)) m)
                        vy  (/ (reduce + (map #(aget ^doubles vys %) ids)) m)
                        [l a t] (reduce (fn [[l a t] i]
                                          (let [rx (- (aget ^doubles xs i) cx) ry (- (aget ^doubles ys i) cy)
                                                ux (- (aget ^doubles vxs i) vx) uy (- (aget ^doubles vys i) vy)
                                                cr (- (* rx uy) (* ry ux))
                                                rr (Math/sqrt (+ (* rx rx) (* ry ry)))]
                                            [(+ l cr)
                                             (+ a (* rr (Math/sqrt (+ (* ux ux) (* uy uy)))))
                                             (+ t (if (pos? rr) (/ cr rr) 0.0))]))
                                        [0.0 0.0 0.0] ids)]
                    {:n m :cx cx :cy cy :vx vx :vy vy
                     ;; share of its cells hugging the dish wall
                     :rim (let [edge (- (:dish-radius cfg) (:rim-band cfg 0.07))]
                            (/ (count (filter #(> (Math/sqrt (+ (Math/pow (- (aget ^doubles xs %) 0.5) 2)
                                                                (Math/pow (- (aget ^doubles ys %) 0.5) 2)))
                                                  edge)
                                              ids))
                               m))
                     :spin (if (pos? a) (/ l a) 0.0)
                     ;; mean speed round the middle, in dish widths per second
                     :turn (/ t m)
                     :types (frequencies (map #(aget ^ints types %) ids))})))
           (sort-by (comp - :n))
           vec))))

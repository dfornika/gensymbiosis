(ns gensymbiosis.cells.gauges
  "Readings of a dish, and the bench's goals, which are readings held for a
  while. Plain functions of a world, so they work in the page and on the
  server.

  Some readings are plain (how clumped, how many colonies, how fast) and
  some come from cybernetics and take longer to learn to use:
  - order: 1 minus the Shannon entropy of where the cells are, so 0 is an
    even mist and 1 is everything in one spot;
  - variety: Ashby's word for how many different states a system can be in,
    here how many different kinds of colony the dish holds right now;
  - settling: after a change, how long until the dish holds steady again
    (homeostasis: a stable system settles fast);
  - divergence: how far a rerun has drifted from the run it started from,
    which grows fast when tiny differences blow up (sensitive dependence on
    initial conditions)."
  (:require [gensymbiosis.cells.sim :as sim]))

(defn occupancy
  "How many cells fall in each square of a bins×bins grid over the world."
  [world bins]
  (let [counts (vec (repeat (* bins bins) 0))
        {:keys [xs ys]} world]
    (reduce (fn [acc i]
              (let [bx (min (dec bins) (int (* bins (aget ^doubles xs i))))
                    by (min (dec bins) (int (* bins (aget ^doubles ys i))))]
                (update acc (+ (* by bins) bx) inc)))
            counts (range (sim/live-count world)))))

(defn order
  "1 - H/Hmax for the cells' spread over the grid: 0 even, 1 all in one square."
  [occ]
  (let [n (reduce + occ)]
    (if (< n 2)
      1.0
      (let [h    (- (reduce + (for [c occ :when (pos? c)]
                                (let [p (/ c n)] (* p (Math/log p))))))
            hmax (Math/log (min n (count occ)))]
        (if (pos? hmax) (max 0.0 (- 1.0 (/ h hmax))) 1.0)))))

(defn divergence
  "Total variation distance between two occupancy grids, 0 same to 1 apart."
  [a b]
  (let [na (max 1 (reduce + a)) nb (max 1 (reduce + b))]
    (* 0.5 (reduce + (map (fn [x y] (Math/abs (double (- (/ x na) (/ y nb))))) a b)))))

(defn mean-speed
  "Mean cell speed, in dish widths per second."
  [world]
  (let [n (sim/live-count world)
        {:keys [vxs vys]} world]
    (if (zero? n) 0.0
        (/ (reduce + (map #(let [vx (aget ^doubles vxs %) vy (aget ^doubles vys %)]
                             (Math/sqrt (+ (* vx vx) (* vy vy))))
                          (range n)))
           n))))

(defn at-food
  "The share of cells within reach of a food source (1.5 times its eating
  reach). While a patch is planted, only the patch counts."
  [world cfg]
  (let [n (sim/live-count world)
        {:keys [xs ys]} world
        {fx :xs fy :ys frad :rad} (:food world)
        all     (range (:food-sources cfg))
        patches (filter #(sim/patch? world cfg %) all)
        sources (if (seq patches) patches all)]
    (if (zero? n) 0.0
        (/ (count (filter (fn [i]
                            (some (fn [f]
                                    (let [dx (- (aget ^doubles fx f) (aget ^doubles xs i))
                                          dy (- (aget ^doubles fy f) (aget ^doubles ys i))
                                          r  (* 1.5 (aget ^doubles frad f))]
                                      (< (+ (* dx dx) (* dy dy)) (* r r))))
                                  sources))
                          (range n)))
           n))))

(defn- kind
  "A colony's kind, for variety: its size class, whether one type dominates
  it, whether it moves and whether it turns."
  [cfg {:keys [n types vx vy spin]}]
  [(cond (< n 10) :small (< n 30) :medium :else :large)
   (let [[t c] (apply max-key val types)] (if (> c (* 0.6 n)) t :mixed))
   (> (Math/sqrt (+ (* vx vx) (* vy vy))) (:travel-speed cfg))
   (> (Math/abs (double spin)) (:spin-min cfg))])

(defn type-counts
  "How many live cells of each type, as a vector."
  [world cfg]
  (let [types (:types world)]
    (reduce (fn [acc i] (update acc (aget ^ints types i) inc))
            (vec (repeat (sim/type-count cfg) 0))
            (range (sim/live-count world)))))

(defn- off-rim
  "The colonies that aren't running along the dish wall."
  [cols cfg]
  (filter #(<= (:rim %) (:spin-rim-max cfg)) cols))

(defn read-dish
  "Every gauge at once, plus what the goals need."
  [world cfg]
  (let [n    (sim/live-count world)
        cols (sim/colonies world cfg)
        occ  (occupancy world (:bins cfg))]
    {:n         n
     :per-type  (type-counts world cfg)
     :occ       occ
     :colonies  (count cols)
     :clumping  (if (pos? n) (/ (reduce + (map :n cols)) n) 0.0)
     :biggest   (if (and (pos? n) (seq cols)) (/ (:n (first cols)) n) 0.0)
     :split     (count (filter #(>= (:n %) (* (:split-share cfg) n)) cols))
     ;; only colonies away from the wall can count as spinning: running
     ;; laps round the dish's edge isn't turning round your own middle
     :spinning  (some #(and (>= (:n %) (:spin-cells cfg))
                            (<= (:rim %) (:spin-rim-max cfg))
                            (>= (Math/abs (double (:spin %))) (:spin-min cfg))
                            (>= (Math/abs (double (:turn %))) (:turn-speed cfg)))
                      cols)
     :travelling (some #(and (>= (:n %) (* (:travel-share cfg) n))
                             (>= (Math/sqrt (+ (* (:vx %) (:vx %)) (* (:vy %) (:vy %))))
                                 (:travel-speed cfg)))
                       cols)
     ;; the biggest colonies, for saying how close the goals are
     :cols      (vec (for [c (take 6 cols)]
                       {:n (:n c) :spin (Math/abs (double (:spin c))) :turn (Math/abs (double (:turn c)))
                        :rim (:rim c) :speed (Math/sqrt (+ (* (:vx c) (:vx c)) (* (:vy c) (:vy c))))}))
     :speed     (mean-speed world)
     :order     (order occ)
     :variety   (count (distinct (map #(kind cfg %) cols)))
     :at-food   (at-food world cfg)
     :spin      (reduce max 0.0 (map #(Math/abs (double (:spin %))) (off-rim cols cfg)))
     :turn      (reduce max 0.0 (map #(Math/abs (double (:turn %))) (off-rim cols cfg)))
     :drift     (reduce max 0.0 (map #(Math/sqrt (+ (* (:vx %) (:vx %)) (* (:vy %) (:vy %)))) cols))}))

(defn- pct [x] (str (Math/round (* 100.0 (double x))) "%"))

(defn- pct-down
  "A reading as a percentage rounded down, so one just short of its
  target doesn't show as reaching it."
  [x] (str (long (Math/floor (* 100.0 (double x)))) "%"))

(defn- f2 [x] (let [r (/ (Math/round (* 100.0 (double x))) 100.0)] (str r)))

(defn- f3 [x] (let [r (/ (Math/round (* 1000.0 (double x))) 1000.0)] (str r)))

(defn- not-yet-spin
  "How close the dish is to having a spinning colony, and what's missing."
  [r cfg]
  (let [ok-size  #(>= (:n %) (:spin-cells cfg))
        ok-wall  #(<= (:rim %) (:spin-rim-max cfg))
        ok-spin  #(>= (:spin %) (:spin-min cfg))
        ok-turn  #(>= (:turn %) (:turn-speed cfg))
        cols     (:cols r)
        big      (filter ok-size cols)
        best     (first (sort-by #(- (* (:spin %) (min 1.0 (/ (:turn %) (:turn-speed cfg))))) big))
        whirl    (first (filter #(and (ok-spin %) (ok-turn %) (not (ok-size %))) cols))]
    (cond
      (empty? cols) "No colonies yet: pull the cells into clumps first."
      (and whirl (or (nil? best) (not (ok-spin best))))
      (str "A " (:n whirl) "-cell colony is whirling nicely, but a spinner needs " (:spin-cells cfg)
           " cells or more. Let it grow, or merge it with its neighbours.")
      (nil? best) (str "Every colony is under " (:spin-cells cfg) " cells. Grow one bigger first.")
      (not (ok-wall best)) (str "Your best spinner (" (:n best) " cells) is pressed against the wall: "
                                "draw it into open water.")
      (not (ok-spin best))
      (str "Your best spinner (" (:n best) " cells) is " (f2 (:spin best)) " of " (f2 (:spin-min cfg)) " spin. "
           (when (> (:n best) 80) "Big colonies churn. ")
           "Spinners keep each colour to its own kind and chasing the next: cohesion 0.5, spread -0.17, chase 0.5.")
      (not (ok-turn best)) (str "Your best spinner (" (:n best) " cells) circles but too slowly: "
                                (f3 (:turn best)) " of " (f3 (:turn-speed cfg)) ". Chase drives the turning.")
      :else "Spinning! Hold it there.")))

(defn not-yet
  "What goal `g` still needs, in a short line a player can act on, from
  reading `r`; nil once the reading passes."
  [g r cfg]
  (when (and g r (not ((:test g) r cfg)))
    (case (:id g)
      :stick (str "Order is " (f2 (/ (Math/floor (* 100.0 (:order r))) 100.0)) " of " (f2 (:stick-order cfg))
                  ": the cells are still too spread out. Raise every row a little (to about 0.3).")
      :food  (str (pct-down (:at-food r)) " of your cells are on the patch; " (pct (:food-share cfg))
                  " need to be. Scents just ahead of a clump lead it in.")
      :split (let [need (* (:split-share cfg) (:n r))
                   [a b] (map :n (:cols r))]
               (str "Each of two colonies needs " (Math/round (double need)) " cells (" (pct (:split-share cfg))
                    "). The biggest now: " (or a 0) (when b (str " and " b)) ". "
                    "Clumps stop growing at about 60 cells: herd them into two piles with scents just beyond the strays."))
      :spin  (not-yet-spin r cfg)
      :travel (let [need (* (:travel-share cfg) (:n r))
                    big  (filter #(>= (:n %) need) (:cols r))
                    best (first (sort-by #(- (:speed %)) big))]
                (if best
                  (str "Your " (:n best) "-cell colony is moving at " (f3 (:speed best)) " of "
                       (f3 (:travel-speed cfg)) ". Lead it with scents just ahead of it.")
                  (str "No colony holds a fifth of your cells (" (Math/round (double need))
                       ") yet. Herd them into one pile with scents just beyond the strays.")))
      nil)))

(def goals
  "The bench's ladder: each goal is a reading held for :hold seconds, and
  reaching it unlocks :unlocks."
  [{:id :stick  :name "Stick together"
    :short "pull the mist into tight clumps"
    :hint "Pull your cells out of the mist into tight clumps, with open space between. The order gauge shows how gathered they are."
    :test (fn [r cfg] (>= (:order r) (:stick-order cfg)))
    :hold 3 :unlocks [:cohesion :spread]}
   {:id :food   :name "Reach the food"
    :short "most of your cells on the big green patch"
    :hint "A big green patch appears near your cells. Get most of them onto it. Try the drive, or tap the dish to leave a scent."
    :test (fn [r cfg] (>= (:at-food r) (:food-share cfg)))
    :hold 3 :unlocks [:chase]}
   {:id :split  :name "Split in two"
    :short "two big colonies at once"
    :hint "Make two colonies that each hold a quarter of your cells."
    :test (fn [r _] (>= (:split r) 2))
    :hold 5 :unlocks [:cells]}
   {:id :spin   :name "Spin a colony"
    :short "a colony turning round its middle, off the wall"
    :hint "Get a colony of 15 or more cells turning round its middle, away from the dish wall."
    :test (fn [r _] (boolean (:spinning r)))
    :hold 4 :unlocks []}
   {:id :travel :name "Travel as a group"
    :short "a big colony on the move"
    :hint "Move a colony holding a fifth of your cells across the dish."
    :test (fn [r _] (boolean (:travelling r)))
    :hold 5 :unlocks []}])

(ns cells-lab
  "Experiments on the cells bench: play its goal ladder from many seeds at
  once, faster than real time, to see what works and how settings change
  that. For tuning (config/bench) and for finding strategies.

  From a REPL with the :dev alias:

    (require 'cells-lab :reload)
    (in-ns 'cells-lab)
    (trial config/bench human (range 1 17) 240)
    ;; => {:reached [16 16 13 13 12] :median-finish 122.5 :final-cells 116}

  `:reached` counts the dishes that reached each goal in turn (stick,
  food, split, spin, travel). What was found (round 8, 16 seeds):

  - Stick: every row to 0.3 (the start is a mist that repels itself);
    about 9 seconds. Self-liking alone doesn't do it.
  - Food: drive 1, or herd onto the patch.
  - Split: clumps stop growing at fifty or sixty cells, because a cell feels
    others only within r-max (0.075), so big colonies need herding
    (rules/herd). Cohesion 0.3, spread -0.27, no chase, herd to two spots.
  - Spin: each colour likes its own kind and the pulls between colours
    are about zero, with chase round the cycle: cohesion 0.5, spread -0.17,
    chase 0.5. From mist, 8 dishes of 8 spin in about 10 seconds. Mutual
    attraction between colours makes one blob that churns instead.
  - Travel: herd everything toward the far side of the dish (a herd that
    has arrived sits still).

  Herding every half second (cells_run's `herd`) finishes the ladder on 15
  dishes of 16, in under a minute; a player tapping a scent every 3
  seconds, on 12 of 16, in about two minutes. Round 8's settings (crowding
  from 48 neighbours, split at 25%, travel at 20%) were picked this way."
  (:require [gensymbiosis.cells.bench :as rules]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.sim :as sim]))

(defn steps
  "Bench `b` run on for `secs` of dish time under settings `c`."
  [c b secs]
  (let [n (long (Math/round (/ secs (:dt c))))]
    (loop [b b i 0] (if (< i n) (recur (rules/advance c b) (inc i)) b))))

(defn cyc
  "A matrix with self `s`, a pull `o` between colours, and chase `c` round
  0→1→2→0."
  [s o c]
  [[s (+ o c) (- o c)]
   [(- o c) s (+ o c)]
   [(+ o c) (- o c) s]])

(defn patch-xy
  "Where the food patch is, while one is planted."
  [c b]
  (let [w (:world b) {fx :xs fy :ys} (:food w)]
    (when-let [f (first (filter #(sim/patch? w c %) (range (:food-sources c))))]
      [(aget ^doubles fx f) (aget ^doubles fy f)])))

(defn legal-pull
  "Pull levers as a player would: only the open ones, paid for."
  [c b moves]
  (let [moves (into {} (filter #(rules/lever-open? (:unlocked b) (key %)) moves))]
    (if (empty? moves) b (or (rules/pull-levers c b moves) b))))

(def recipes
  "Goal index -> {:levers set once on arriving, :herd (fn [c b] targets)}.
  :tap-every is how often a scent goes down while herding."
  {0 {:levers {[:row 0] 0.3 [:row 1] 0.3 [:row 2] 0.3}}
   1 {:levers {[:drive] 0.0} :herd (fn [c b] (when-let [p (patch-xy c b)] [p]))}
   2 {:levers {[:cohesion] 0.3 [:spread] -0.27 [:chase] 0.0} :herd (fn [_ _] [[0.33 0.5] [0.67 0.5]])}
   3 {:levers {[:cohesion] 0.5 [:spread] -0.167 [:chase] 0.5}}
   ;; toward the far side of the dish from where the cells are: a herd that
   ;; has arrived sits still
   4 {:levers {[:chase] 0.0 [:cohesion] 0.3 [:spread] -0.27}
      :herd (fn [_ b] (let [[x y] (sim/cells-centre (:world b))]
                        [[(if (< x 0.5) 0.75 0.25) (if (< y 0.5) 0.7 0.3)]]))}
   :tap-every 0.5})

(def human
  "The recipes at a player's pace: a scent every 3 seconds, drive for food."
  (assoc recipes
         1 {:levers {[:drive] 1.0} :herd (fn [c b] (when-let [p (patch-xy c b)] [p]))}
         :tap-every 3.0))

(defn ladder
  "Play the ladder from a fresh dish `seed` with recipes `rec` under
  settings `c`, for at most `secs`. -> {:times [when each goal was done]
  :cells n, :stuck goal}"
  [c seed rec secs]
  (loop [b (rules/fresh c seed) t 0.0 applied -1 times []]
    (let [gi (:goal b)]
      (cond (>= gi 5) {:times times :cells (:n (:reading b))}
            (or (>= t secs) (not= :live (:mode b))) {:times times :stuck gi :cells (:n (:reading b))}
            :else
            (let [{:keys [levers herd]} (get rec gi)
                  b   (if (not= applied gi) (legal-pull c b levers) b)
                  tap (zero? (mod (long (Math/round (* 2 t))) (long (* 2 (:tap-every rec)))))
                  b   (if-let [ts (and herd tap (herd c b))] (rules/herd c b ts) b)
                  b'  (steps c b 0.5)]
              (recur b' (+ t 0.5) gi (if (> (:goal b') gi) (conj times (+ t 0.5)) times)))))))

(defn trial
  "The ladder under settings `c` over `seeds`: how many dishes reached each
  goal, the median time to finish, and the mean final population."
  [c rec seeds secs]
  (let [rs (doall (pmap #(ladder c % rec secs) seeds))
        fin (sort (keep #(when (= 5 (count (:times %))) (last (:times %))) rs))]
    {:reached (mapv (fn [k] (count (filter #(> (count (:times %)) k) rs))) (range 5))
     :median-finish (when (seq fin) (nth fin (quot (count fin) 2)))
     :final-cells (Math/round (double (/ (reduce + (map #(or (:cells %) 0) rs)) (count rs))))}))

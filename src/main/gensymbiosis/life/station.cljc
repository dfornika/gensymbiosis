(ns gensymbiosis.life.station
  "The home station's floor plan: rooms joined by corridors on a grid of
  tiles, with walls everywhere else. Robots on home wander inside rooms
  and find their way between them (A*); the canvas draws the walls.

  Positions outside this namespace run from 0 to 1 across the world, as
  everywhere on the canvas; tiles are [column row]."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]))

(def cols 72)
(def rows 48)

(def size
  "How much bigger the station is than a planet, each way: its rooms and
  corridors are the same size as a planet's paces, there are just more of
  them (gensymbiosis.battle and the canvas both scale by this)."
  1.5)

(def rooms
  "The rooms, in tiles. Each planet's gate opens in a corner room of its
  own, the rebels' in the bunks (gensymbiosis.battle); robots of the
  station are made in the reactor and eat in the greenhouse. The Command
  Deck in the middle is everyone's to fight over."
  [{:id :command    :name "Command Deck"    :x 29 :y 18 :w 14 :h 12}
   {:id :sequencing :name "Sequencing lab"  :x 4  :y 4  :w 13 :h 11}
   {:id :archive    :name "Archive"         :x 55 :y 4  :w 13 :h 11}
   {:id :hangar     :name "Hangar"          :x 4  :y 34 :w 13 :h 10}
   {:id :repair     :name "Repair bay"      :x 55 :y 34 :w 13 :h 10}
   {:id :dreams     :name "Dream tank"      :x 30 :y 3  :w 12 :h 7}
   {:id :bunks      :name "Bunks"           :x 30 :y 38 :w 12 :h 7}
   {:id :greenhouse :name "Greenhouse"      :x 3  :y 19 :w 12 :h 10}
   {:id :reactor    :name "Reactor"         :x 57 :y 19 :w 12 :h 10}])

(def corridors
  [{:x 17 :y 8  :w 38 :h 2}    ; north: sequencing, dream tank, archive
   {:x 17 :y 39 :w 38 :h 2}    ; south: greenhouse, bunks, repair bay
   {:x 35 :y 10 :w 2  :h 8}    ; north corridor to command
   {:x 35 :y 30 :w 2  :h 9}    ; command to south corridor
   {:x 15 :y 23 :w 14 :h 2}    ; greenhouse to command
   {:x 43 :y 23 :w 14 :h 2}    ; command to reactor
   {:x 9  :y 15 :w 2  :h 4}    ; west: sequencing, greenhouse, hangar
   {:x 9  :y 29 :w 2  :h 5}
   {:x 61 :y 15 :w 2  :h 4}    ; east: archive, reactor, repair bay
   {:x 61 :y 29 :w 2  :h 5}])

(defn- inside? [{:keys [x y w h]} [c r]]
  (and (<= x c) (< c (+ x w)) (<= y r) (< r (+ y h))))

(def floor-tiles
  (set (for [c (range cols) r (range rows)
             :when (some #(inside? % [c r]) (concat rooms corridors))]
         [c r])))

(def ^:private floor-grid
  "floor-tiles as a flat vector of booleans, column by column: floor? is
  asked for every robot on every battle step, and this is cheaper than
  hashing a [c r] vector into a set."
  (vec (for [c (range cols) r (range rows)] (contains? floor-tiles [c r]))))

(defn floor?
  "Is tile [c r] floor (a room or a corridor)?"
  [[c r]]
  (and (integer? c) (integer? r) (< -1 c cols) (< -1 r rows)
       (nth floor-grid (+ (* c rows) r))))

(defn tile
  "The tile under world position x, y."
  [x y]
  [(int (Math/floor (* cols (max 0 (min 0.9999 x)))))
   (int (Math/floor (* rows (max 0 (min 0.9999 y)))))])

(defn walkable?
  "Can a robot stand at world position x, y?"
  [x y]
  (and (<= 0 x 1) (<= 0 y 1) (floor? (tile x y))))

(defn room-at
  "The room at world position x, y, or nil in a corridor or a wall."
  [x y]
  (let [t (tile x y)]
    (first (filter #(inside? % t) rooms))))

(defn centre
  "The middle of tile [c r], as a world position."
  [[c r]]
  [(/ (+ c 0.5) cols) (/ (+ r 0.5) rows)])

(defn room-centre
  "The middle of room `id`, as a world position."
  [id]
  (let [{:keys [x y w h]} (first (filter #(= id (:id %)) rooms))]
    (centre [(+ x (quot w 2)) (+ y (quot h 2))])))

(def gate-rooms
  "The station's gate rooms, by a place's :gate (gensymbiosis.life.places):
  the four planets' in the four corners, the rebels' in the bunks."
  [:sequencing :archive :greenhouse :repair :hangar :bunks :dreams :reactor])

(defn gate-side
  "Which side of the station the gate to place `p` (a places entry) opens
  on: :left or :right, or nil when it has no gate room."
  [p]
  (when-let [{:keys [x w]} (some (fn [r] (when (= (get gate-rooms (:gate p)) (:id r)) r)) rooms)]
    (if (< (+ x (/ w 2)) (/ cols 2)) :left :right)))

(defn random-spot
  "A world position somewhere inside a random room, away from its walls."
  []
  (let [{:keys [x y w h]} (rand-nth rooms)]
    (centre [(+ x 1 (rand-int (- w 2))) (+ y 1 (rand-int (- h 2)))])))

(defn- neighbours [[c r]]
  (for [[dc dr] [[1 0] [-1 0] [0 1] [0 -1]]
        :let [t [(+ c dc) (+ r dr)]]
        :when (floor? t)]
    t))

(defn- mag
  "The size of `x`. (Math/abs on an untyped number is a slow reflective
  call on the JVM, and these run on every step of the battle.)"
  [x]
  (if (neg? x) (- x) x))

(defn- manhattan [[a b] [c d]]
  (+ (mag (- a c)) (mag (- b d))))

(defn path
  "A* over floor tiles from world position `from` to `to`: the tile
  centres to walk through, as world positions, ending at `to`. Starts
  from the nearest floor tile if `from` is in a wall. Nil if there's no
  way."
  [[fx fy] [tx ty]]
  (let [goal  (tile tx ty)
        start (let [t (tile fx fy)]
                (if (floor? t) t (first (sort-by #(manhattan t %) floor-tiles))))]
    (when (floor? goal)
      (loop [open  (sorted-set [(manhattan start goal) 0 start])
             g     {start 0}
             came  {}
             seen  #{}]
        (if-let [[_ _ cur :as top] (first open)]
          (if (= cur goal)
            (let [tiles (reverse (take-while some? (iterate came goal)))]
              (conj (mapv centre (rest tiles)) [tx ty]))
            (let [open (disj open top)]
              (if (seen cur)
                (recur open g came seen)
                (let [steps (for [n (neighbours cur)
                                  :let [gn (inc (g cur))]
                                  :when (and (not (seen n)) (< gn (get g n ##Inf)))]
                              [n gn])]
                  (recur (into open (for [[n gn] steps] [(+ gn (manhattan n goal)) gn n]))
                         (into g steps)
                         (into came (for [[n _] steps] [n cur]))
                         (conj seen cur))))))
          nil)))))

;; ---------------------------------------------------------------------------
;; Finding the way, many robots at once

(defn clear?
  "Can a robot see straight from a to b without a wall in between? (A
  point every half tile or so along the line.)"
  [[x1 y1] [x2 y2]]
  (let [n (max 2 (long (* 2 (max (* cols (mag (- x2 x1))) (* rows (mag (- y2 y1)))))))]
    (every? (fn [i] (let [f (/ i (double n))]
                      (walkable? (+ x1 (* f (- x2 x1))) (+ y1 (* f (- y2 y1))))))
            (range 1 n))))

;; The nearest floor tile to each wall tile, worked out the first time it's
;; asked for (sorting every floor tile by distance is slow, and robots ask
;; on every battle step) and kept: there are only cols x rows of them.
(defonce ^:private nearest-floors (atom {}))

(defn- nearest-floor [t]
  (cond
    (floor? t) t
    :else (or (get @nearest-floors t)
              (let [n (first (sort-by #(manhattan t %) floor-tiles))]
                (swap! nearest-floors assoc t n)
                n))))

(defn- field
  "Steps from every floor tile to `goal` (a floor tile), walking the
  floor: a breadth-first flood."
  [goal]
  (loop [d (transient {goal 0}) frontier [goal] steps 0]
    (if (empty? frontier)
      (persistent! d)
      (let [steps (inc steps)
            [d next] (reduce (fn [[d next] t]
                               (reduce (fn [[d next] n]
                                         (if (nil? (get d n))
                                           [(assoc! d n steps) (conj next n)]
                                           [d next]))
                                       [d next] (neighbours t)))
                             [d []] frontier)]
        (recur d next steps)))))

;; Floods by goal tile, shared by every robot heading the same way. Robots
;; chase a few hundred places at most, so the cache is dropped when it fills.
(defonce ^:private fields (atom {}))

(defn- field-to [goal]
  (or (get @fields goal)
      (let [f (field goal)]
        (swap! fields (fn [m] (assoc (if (> (count m) 600) {} m) goal f)))
        f)))

(defn next-spot
  "Where a robot at `from` should head next to reach `to` by the corridors:
  `to` itself when nothing is in the way, otherwise a tile a few steps
  along the shortest way round the walls."
  [from to]
  (if (clear? from to)
    to
    (let [goal  (nearest-floor (apply tile to))
          f     (field-to goal)
          start (nearest-floor (apply tile from))]
      (if (or (= start goal) (nil? (f start)))
        to
        ;; Down the flood a few tiles, as far as it can see.
        (loop [t start k 0 best start]
          (let [n (first (sort-by f (neighbours t)))]
            (if (or (nil? n) (>= (f n) (f t)) (>= k 6))
              (centre best)
              (recur n (inc k) (if (clear? from (centre n)) n best)))))))))

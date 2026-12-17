(ns gensymbiosis.life.station
  "The home station's floor plan: rooms joined by corridors on a grid of
  tiles, with walls everywhere else. Robots on home wander inside rooms
  and find their way between them (A*); the canvas draws the walls.

  Positions outside this namespace run from 0 to 1 across the world, as
  everywhere on the canvas; tiles are [column row]."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]))

(def cols 48)
(def rows 32)

(def rooms
  "The rooms, in tiles. Portals start in the four corner rooms."
  [{:id :command    :name "Central command" :x 18 :y 12 :w 12 :h 8}
   {:id :sequencing :name "Sequencing lab"  :x 4  :y 5  :w 12 :h 9}
   {:id :archive    :name "Archive"         :x 32 :y 5  :w 12 :h 9}
   {:id :greenhouse :name "Greenhouse"      :x 4  :y 19 :w 12 :h 9}
   {:id :repair     :name "Repair bay"      :x 32 :y 19 :w 12 :h 9}
   {:id :dreams     :name "Dream tank"      :x 20 :y 2  :w 8  :h 6}
   {:id :bunks      :name "Bunks"           :x 20 :y 24 :w 8  :h 6}])

(def corridors
  [{:x 16 :y 8  :w 16 :h 2}    ; north: sequencing, dream tank, archive
   {:x 16 :y 22 :w 16 :h 2}    ; south: greenhouse, bunks, repair bay
   {:x 23 :y 10 :w 2  :h 2}    ; north corridor to command
   {:x 23 :y 20 :w 2  :h 2}    ; command to south corridor
   {:x 9  :y 14 :w 3  :h 5}    ; west: sequencing to greenhouse
   {:x 37 :y 14 :w 3  :h 5}])  ; east: archive to repair bay

(defn- inside? [{:keys [x y w h]} [c r]]
  (and (<= x c) (< c (+ x w)) (<= y r) (< r (+ y h))))

(def floor-tiles
  (set (for [c (range cols) r (range rows)
             :when (some #(inside? % [c r]) (concat rooms corridors))]
         [c r])))

(defn floor?
  "Is tile [c r] floor (a room or a corridor)?"
  [t]
  (contains? floor-tiles t))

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

(defn- manhattan [[a b] [c d]]
  (+ (Math/abs (- a c)) (Math/abs (- b d))))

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

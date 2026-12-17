(ns gensymbiosis.sight
  "Fog of war: what each side can see of a world.

  A world is cut into a grid of `cols` by `rows` cells. Every snapshot,
  each side marks the cells within `radius` of its robots there as seen
  now; a side also always sees the middle of its own world. A cell stays
  clear while robots are near and fades over `fade-steps` once they've
  gone. Robots of other sides show on a player's page only in cells their
  side can see, or saw a moment ago; so do the shots, sparks and wrecks.

  Each side's view travels as a string with one character per cell, row
  by row: \"0\" in sight now, \"1\" to \"3\" fading, \"4\" dark. The page
  draws it over the world (gensymbiosis.ui.page.battlefield).

  Positions are 0-1 across and down; on the station
  (gensymbiosis.battle/size-of) the same radius covers fewer cells."
  (:require [gensymbiosis.battle :as battle]))

(def cols 30)
(def rows 20)

(def radius
  "How far a robot sees, in heights of a planet."
  0.26)

(def fade-steps
  "Battle steps for a cell to go dark once no robot of a side sees it: three
  seconds."
  30)

(def dark 4)

(defn- cell-of [x y]
  (+ (* cols (min (dec rows) (max 0 (long (* y rows)))))
     (min (dec cols) (max 0 (long (* x cols))))))

(defn- mark!
  "Mark, in `last` (a long array, one per cell), every cell within the
  radius of [x y] as seen at `frame`."
  [^longs last size frame [x y]]
  (let [r  (/ (* radius rows) size)        ; in cells (cells are square)
        cx (* x cols) cy (* y rows)
        r2 (* r r)]
    (doseq [j (range (max 0 (long (- cy r))) (min rows (inc (long (+ cy r)))))
            i (range (max 0 (long (- cx r))) (min cols (inc (long (+ cx r)))))
            :let [dx (- (+ i 0.5) cx) dy (- (+ j 0.5) cy)]
            :when (<= (+ (* dx dx) (* dy dy)) r2)]
      (aset last (+ (* j cols) i) (long frame)))))

(defn observe
  "`fog` ({side long-array}) brought up to world `s`'s frame: every side in
  `sides` marks what its robots there see, and its own world's middle."
  [fog s sides]
  (let [size  (battle/size-of s)
        frame (:frame s 0)
        own   (:faction s "home")
        by    (group-by :faction (filter :pos (vals (:hosts s))))]
    (reduce (fn [fog side]
              (let [^longs last (or (get fog side)
                                    (doto (long-array (* cols rows)) (java.util.Arrays/fill -1)))]
                (doseq [h (get by side)] (mark! last size frame (:pos h)))
                (doseq [b (vals (:builds s)) :when (= side (:faction b))] (mark! last size frame (:pos b)))
                (when (= side own) (mark! last size frame (battle/home-spot s own)))
                (assoc fog side last)))
            fog sides)))

(defn level
  "How dark a cell last seen at `seen` is at `frame`: 0 (in sight) to 4."
  [seen frame]
  (if (neg? seen)
    dark
    (let [age (- frame seen)]
      (cond
        (<= age 2)          0
        (>= age fade-steps) dark
        :else               (min 3 (inc (quot (* 3 age) fade-steps)))))))

(defn view
  "Side's view as a string of levels, one character per cell."
  [fog side frame]
  (if-let [^longs last (get fog side)]
    (let [sb (StringBuilder. (* cols rows))]
      (dotimes [k (alength last)] (.append sb (char (+ 48 (level (aget last k) frame)))))
      (str sb))
    (apply str (repeat (* cols rows) dark))))

(defn- seen-at? [^String v x y]
  (< (- (int (.charAt v (cell-of (/ x 1000.0) (/ y 1000.0)))) 48) dark))

(defn for-side
  "A snapshot (gensymbiosis.battle/snapshot, numbers 0-1000) as `side`
  (its faction index) sees it through view `v`: its own robots, and
  others only where it can see."
  [snap side v]
  (let [robots (into [] (comp (partition-all 4)
                              (filter (fn [[_ x y flags]]
                                        (or (= side (bit-and (bit-shift-right (long flags) 3) 7))
                                            (seen-at? v x y))))
                              cat)
                     (:robots snap))
        shown  (set (take-nth 4 robots))]
    (assoc snap
           :fog v
           :robots robots
           :pilots (into [] (comp (partition-all 2) (filter (comp shown first)) cat) (:pilots snap))
           :shots  (filterv (fn [[x1 y1 x2 y2]] (or (seen-at? v x1 y1) (seen-at? v x2 y2))) (:shots snap))
           :sparks (filterv (fn [[x y]] (seen-at? v x y)) (:sparks snap))
           :wrecks (filterv (fn [[x y]] (seen-at? v x y)) (:wrecks snap))
           :builds (filterv (fn [[_ x y _ f]] (or (= side f) (seen-at? v x y))) (:builds snap))
           :energy (select-keys (:energy snap) [side]))))

(defn in-sight
  "A test for whether `side` (a faction) sees the point [x y] (0-1) of
  world `s` right now, with its robots and builds there as they are."
  [s side]
  (let [^longs last (get (observe {} s [side]) side)
        frame       (long (:frame s 0))]
    (fn [[x y]] (= frame (aget last (cell-of x y))))))

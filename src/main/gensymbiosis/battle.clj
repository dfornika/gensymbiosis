(ns gensymbiosis.battle
  "Where the robots of a world are, and the fighting. Each world
  (gensymbiosis.world) is also a battlefield: every robot has a place, a
  heading and hit points, and ten times a second (:move-ms) they move and
  fight. The genetics (eating, dividing, infection) keeps its own slower
  tick; this namespace only reads what the genome made.

  Factions: a robot takes its parent's faction wherever it's born (now
  and then one born on a rival's world defects, see world/divide); robots
  a world makes from scratch are of that world's faction (its :faction,
  its environment's id). It keeps its faction when it goes through a gate
  to another world, where it's an invader. Robots of a faction flock: they keep a little apart, line up,
  and close in. They go for robots of other factions they can see, or run
  from them when they can't fight, and head for the food when hungry.

  Weapons are body parts, so they come from genes:
    dish     a laser, fired at the nearest enemy in range every second or so
    arm      a claw, for enemies within reach
    antenna  more laser range
    panel    armour, a quarter less damage each (at most 60%)
    tank     more hit points
    wheel, legs, tread  speed
  A virus that writes itself into the middle of a gene breaks it (see
  world/infect), so a sick robot can lose its dish and stop firing until
  it recovers and the viral bytes are cut out.

  Builds: a side can build turrets and walls on its own world, paid
  from its store (`battery`, `build`). Turrets shoot at enemy robots
  in range; walls stop robots and lasers. Enemy robots that find a build
  with nothing better to fight attack it.

  Gates: each link between two worlds is a pair of gates, one for each
  planet's side. A side's gate has two ends: the near end on its own
  world and the far end on the world it leads to (`sync-gates`). Only
  the side's own robots go through, either way: out from home and back
  again. Each planet starts with one gate, to the station; a side builds
  any others (`build-gate`) and can move both their ends (`move-gate`).
  Where a side has players (:claimed), its near ends use up power to
  stay open (`gate-drain`); the side keeps them going from its store
  (`power-gate`). A far end on someone else's world is a threat
  there: the world's side can shoot it down and wall it in. A built gate
  that runs out of power, or that enemies shoot down at either end, is
  gone (`lose-gate`): the planet's own gate to the station only shuts,
  until it is charged again, or for a minute (`far-shut-steps`) when its
  end on the station is shot.

  A robot shot to nothing leaves a wreck and gives its killer some energy.
  Gates lead to the other worlds this one links to: a robot picked to
  leave (`send-off`) walks to the gate and goes through (:departures).

  Positions run from 0 to 1 across and down the world, which is
  `aspect` times as wide as it is high; distances are in heights of a
  planet. The station is `station/size` times bigger each way, so there
  the same distances and speeds cover less of it (`*size*`)."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]
            [gensymbiosis.contest :as contest]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]
            [clojure.string :as str]))

(def aspect 1.5)

(def factions
  "Factions with a colour of their own on the page, by index (see
  gensymbiosis.life.places)."
  places/ids)

(defn faction-index
  "A faction's number on the page: its place in `factions`, or one of the
  numbers after them, up to 7."
  [f]
  (let [i (.indexOf ^java.util.List factions (str f))
        n (count factions)]
    (if (neg? i) (+ n (mod (hash (str f)) (- 8 n))) i)))

(def kit
  "What a robot with these parts can do."
  (memoize
   (fn [parts]
     (let [f (frequencies parts)]
       {:lasers (f :dish 0)
        :arms   (f :arm 0)
        :armour (min 0.6 (* 0.25 (f :panel 0)))
        :max-hp (+ 20.0 (* 15.0 (f :tank 0)))
        :range  (* 0.16 (if (pos? (f :antenna 0)) 1.35 1.0))
        :speed  (* 0.075 (cond (f :wheel) 1.5 (f :legs) 1.3 (f :tread) 1.15 :else 1.0))}))))

(defn kit-of [host] (kit (get-in host [:traits :parts])))

(def cell 0.13)
(def reach 0.035)
(def sense 0.22)
(def gate-radius 0.03)

(defn station? [s] (= "home" (:faction s "home")))

(def ^:dynamic *size*
  "How big the world being stepped is, in planets each way (see `sized`)."
  1.0)

(defn size-of [s] (if (station? s) station/size places/planet-size))

(defmacro ^:private sized
  "Body with distances and speeds scaled to world `s`'s size."
  [s & body]
  `(binding [*size* (size-of ~s)] ~@body))

(defn- dist [[x1 y1] [x2 y2]]
  (* *size* (Math/hypot (* aspect (- x2 x1)) (- y2 y1))))

;; ---------------------------------------------------------------------------
;; Places: gates, where each faction comes in, the food

(def ^:private open-gates [[0.06 0.5] [0.94 0.5] [0.5 0.08] [0.5 0.92] [0.1 0.12] [0.9 0.88]])
(def ^:private station-gates
  "The middles of the station's gate rooms (gensymbiosis.life.station/gate-rooms)."
  (mapv station/room-centre station/gate-rooms))

(defn gate
  "Where the gate to world `to` is in this world: where its side put it
  (see `build-gate`), or the spot for `to`."
  [s to]
  (or (get-in s [:gate-spots (str to)])
      (let [spots (if (station? s) station-gates open-gates)
            spot  (get-in places/by-id [(str to) :gate])]
        (nth spots (or spot (mod (hash (str to)) 4))))))

(defn gates-out
  "The worlds this world's side has a gate of its own to."
  [s]
  (:gates-out s (:gates s)))

(defn gates-in
  "The worlds whose sides have a gate into this world."
  [s]
  (:gates-in s (:gates s)))

(defn- far-spot
  "Where the far end of side `to`'s gate stands in this world: where its
  side moved it (`move-gate`), or on a planet a little in from the near
  end of the gate there to `to`, so the two show as a pair; in the
  station's room for `to`."
  [s to]
  (or (get-in s [:far-spots (str to)])
      (let [[x y] (gate s to)]
        (if (station? s) [x y] [(+ x (* 0.15 (- 0.5 x))) (+ y (* 0.15 (- 0.5 y)))]))))

(defn- near-end?
  "Does `faction` go to world `to` from `s` through its own near end?
  (The station's side has no gates: it makes no robots.)"
  [s faction]
  (and (= (str faction) (str (:faction s "home"))) (not (station? s))))

(defn- far-end?
  "Does `faction` go to world `to` from `s` through the far end of its
  own gate? Only `to`'s own side does, going home; the station has no
  gates of its own."
  [s to faction]
  (and (= (str faction) (str to)) (not= "home" (str to)) (not (near-end? s faction))))

(defn- has-end?
  "Is there a gate end in `s` for `faction` to world `to`: its side's own
  gate there, or the far end of `to`'s gate into here?"
  [s to faction]
  (let [to (str to)]
    (cond (nil? (:gates s)) (or (near-end? s faction) (far-end? s to faction)) ; not synced yet
          (near-end? s faction)  (contains? (set (map str (gates-out s))) to)
          (far-end? s to faction) (contains? (set (map str (gates-in s))) to)
          :else false)))

(defn end-spot
  "Where robots of `faction` leave `s` for world `to`, and come in from
  it: their near end at home, the far end of their gate elsewhere."
  [s to faction]
  (if (far-end? s to faction) (far-spot s to) (gate s to)))

(defn home-spot
  "Where robots of `faction` come into being here: the middle of the
  world for its own faction (the reactor on the station, leaving the
  Command Deck to be fought over), the
  rebels' gate for the rebels, otherwise the far end of their gate."
  [s faction]
  (let [own (:faction s "home")]
    (cond
      (= faction own) (if (station? s) (station/room-centre :reactor) [0.5 0.5])
      :else (end-spot s faction faction))))

(defn food-spot
  "Where the food is: the greenhouse on the station, the middle elsewhere."
  [s]
  (if (station? s) (station/room-centre :greenhouse) [0.5 0.5]))

(defn goal-spot
  "Where invaders with nobody to fight make for: the Command Deck on the
  station, the Replicator on a planet."
  [s]
  (if (station? s) (station/room-centre (get-in contest/config [:deck :room])) [0.5 0.5]))

(declare replicator-id)

(defn raid-goal
  "Where raiders coming out of a gate here make for: the Command Deck on
  the station, the Replicator on a planet (the middle once it's gone)."
  [s]
  (or (when-not (station? s) (get-in s [:builds replicator-id :pos]))
      (goal-spot s)))

(defn- jitter [[x y] r]
  [(+ x (* r (- (rand) 0.5))) (+ y (* r (- (rand) 0.5)))])

(defn- clamp01 [v] (max 0.01 (min 0.99 v)))

(defn- standable [s [x y :as p] fallback]
  (let [p [(clamp01 x) (clamp01 y)]]
    (if (or (not (station? s)) (apply station/walkable? p)) p fallback)))

(defn place
  "`host` with a place, heading and hit points, if it has none yet: by its
  parent if the parent is here, at the gate it came in by, or where its
  faction comes into being."
  [s host]
  (if (:pos host)
    (cond-> host
      (nil? (:hp host))  (assoc :hp (:max-hp (kit-of host)))
      (nil? (:vel host)) (assoc :vel [0.0 0.0]))
    (let [parent (some->> (:parent host) (get (:hosts s)))
          base   (cond
                   (:pos parent) (:pos parent)
                   (:entry host) (end-spot s (:entry host) (:faction host))
                   :else         (home-spot s (:faction host)))
          a      (* 2 Math/PI (rand))]
      (-> host
          (assoc :pos (standable s (jitter base (if (:entry host) (get-in contest/config [:raid :spread]) 0.04)) base)
                 :vel [(* 0.03 (Math/cos a)) (* 0.03 (Math/sin a))]
                 :hp (:max-hp (kit-of host))
                 :cool (rand-int 10))
          (dissoc :entry)))))

;; ---------------------------------------------------------------------------
;; Neighbours

(defn- cell-of [[x y]] [(long (/ (* *size* aspect x) cell)) (long (/ (* *size* y) cell))])

(defn- grid [hosts]
  (persistent!
   (reduce (fn [g h] (let [c (cell-of (:pos h))] (assoc! g c (conj (get g c []) h))))
           (transient {}) hosts)))

(def max-near
  "The most neighbours a robot pays attention to (its own cell's first):
  in a crowd, a few dozen are plenty to flock with and pick a target from."
  32)

(def ^:private offsets [[0 0] [-1 0] [1 0] [0 -1] [0 1] [-1 -1] [1 -1] [-1 1] [1 1]])

(defn- around [g h]
  (let [[cx cy] (cell-of (:pos h))
        id      (:id h)]
    (loop [[[dx dy] & more] offsets acc (transient [])]
      (if (or (nil? dx) (>= (count acc) max-near))
        (persistent! acc)
        (recur more
               (reduce (fn [acc o]
                         (cond (>= (count acc) max-near) (reduced acc)
                               (= id (:id o)) acc
                               :else (conj! acc o)))
                       acc (get g [(+ cx dx) (+ cy dy)])))))))

(declare build-kinds)

(defn- off-segment
  "How far point p is from the segment a-b, in heights."
  [p a b]
  (let [k  *size*
        [px py] p [ax ay] a [bx by] b
        px (* k aspect px) py (* k py) ax (* k aspect ax) ay (* k ay) bx (* k aspect bx) by (* k by)
        dx (- bx ax) dy (- by ay)
        l2 (+ (* dx dx) (* dy dy))
        t  (if (< l2 1e-12) 0.0 (max 0.0 (min 1.0 (/ (+ (* (- px ax) dx) (* (- py ay) dy)) l2))))]
    (Math/hypot (- px (+ ax (* t dx))) (- py (+ ay (* t dy))))))

(defn- clear-line?
  "No wall between a and b: on the station, the station's walls (a few
  points along the line); anywhere, the walls a side built, but for
  `except` (the build being shot at)."
  ([s a b] (clear-line? s a b nil))
  ([s a b except]
   (and (or (not (station? s))
            (every? (fn [f] (let [[x1 y1] a [x2 y2] b]
                              (station/walkable? (+ x1 (* f (- x2 x1))) (+ y1 (* f (- y2 y1))))))
                    [0.25 0.5 0.75]))
        (not-any? (fn [w] (and (= :wall (:kind w)) (not= except (:id w))
                               (< (off-segment (:pos w) a b) (:radius (build-kinds :wall)))
                               ;; a shooter or target inside the wall isn't stopped by it
                               (> (dist a (:pos w)) (:radius (build-kinds :wall)))
                               (> (dist b (:pos w)) (:radius (build-kinds :wall)))))
                  (vals (:builds s))))))

;; ---------------------------------------------------------------------------
;; Moving

(defn- add [[a b] [c d]] [(+ a c) (+ b d)])

(defn- sub [[a b] [c d]] [(- a c) (- b d)])
(defn- scale [[a b] k] [(* a k) (* b k)])
(defn- towards
  "A unit vector from a to b, in height units (x stretched by the aspect)."
  [a b]
  (let [[dx dy] (sub b a)
        dx (* aspect dx)
        d  (Math/hypot dx dy)]
    (if (< d 1e-6) [0.0 0.0] [(/ dx d) (/ dy d)])))

(defn- toward
  "A unit vector for going from p to q: straight there, but on the station
  by the corridors when a wall is in the way (station/next-spot)."
  [s p q]
  (towards p (if (station? s) (station/next-spot p q) q)))

(defn- unit [[a b]] (let [d (Math/hypot a b)] (if (< d 1e-6) [0.0 0.0] [(/ a d) (/ b d)])))

(defn- scan
  "What `h` sees around it, in one pass over its neighbours: how many
  friends are close, where they are and where they're heading on
  average, which are too close, and the nearest enemy (and its distance)."
  [h near]
  (let [[x y] (:pos h)
        f     (:faction h)
        k     *size*
        n     (count near)]
    (loop [i 0 friends 0 mx 0.0 my 0.0 vx 0.0 vy 0.0 sx 0.0 sy 0.0 ed Double/MAX_VALUE enemy nil]
      (if (< i n)
        (let [o  (nth near i)
              [ox oy] (:pos o)
              dx (* k aspect (- ox x))
              dy (* k (- oy y))
              d  (Math/sqrt (+ (* dx dx) (* dy dy)))]
          (if (= f (:faction o))
            (if (< d 0.12)
              (let [[ovx ovy] (:vel o)
                    push (if (and (< d 0.045) (> d 1e-6)) (/ (* 2.5 (- 1.0 (/ d 0.045))) d) 0.0)]
                (recur (inc i) (inc friends) (+ mx ox) (+ my oy) (+ vx ovx) (+ vy ovy)
                       (- sx (* push dx)) (- sy (* push dy)) ed enemy))
              (recur (inc i) friends mx my vx vy sx sy ed enemy))
            (if (< d ed)
              (recur (inc i) friends mx my vx vy sx sy d o)
              (recur (inc i) friends mx my vx vy sx sy ed enemy))))
        {:friends friends
         :mid     (when (pos? friends) [(/ mx friends) (/ my friends)])
         :heading (when (pos? friends) [vx vy])
         :apart   [sx sy]
         :enemy   enemy
         :enemy-d ed}))))

(defn- aimed
  "`seen` for a robot sent after one robot: where that robot is, and, once
  it's in sight, it as the enemy to fight. A target that's gone, or on
  its own side, is no target."
  [seen s h]
  (let [t (get-in s [:hosts (get-in h [:order :target])])]
    (if (or (nil? t) (= (:faction t) (:faction h)) (nil? (:pos t)))
      seen
      (let [[x y] (:pos h) [ox oy] (:pos t)
            dx (* *size* aspect (- ox x)) dy (* *size* (- oy y))
            d  (Math/sqrt (+ (* dx dx) (* dy dy)))]
        (cond-> (assoc seen :target-pos (:pos t))
          (< d sense) (assoc :enemy t :enemy-d d))))))

(defn- fronts
  "Where each faction here is, on average: {faction [x y]}."
  [hosts]
  (into {} (for [[f hs] (group-by :faction hosts)
                 :let [n (count hs)]]
             [f [(/ (reduce + (map (comp first :pos) hs)) n) (/ (reduce + (map (comp second :pos) hs)) n)]])))

(defn- nearest-front [s h]
  (let [p (:pos h)]
    (->> (::fronts s)
         (remove (fn [[f _]] (= f (:faction h))))
         (map second)
         (sort-by #(dist p %))
         first)))

(def modes
  "What a robot does when its side gives it an order (see `order`):
    :hold   stay on the spot and fire at whatever comes in range
    :guard  stay near the spot, chase off enemies that come close, come back
    :swarm  go to the spot together, packed tight, fighting on the way
    :hunt   go after the nearest enemies anywhere, eating only when starving
    :retreat  fall back to the spot (or where its side comes in here), keeping
            away from enemies; it still fires at what comes in range"
  #{:hold :guard :swarm :hunt :retreat})

(defn- wants
  "Where `h` would like to go, as a vector: its flock, the enemy, the food,
  the gate, and the spot its side sent it to."
  [s h kit {:keys [mid heading apart enemy enemy-d] :as seen}]
  (let [{:keys [lasers arms range max-hp]} kit
        p       (:pos h)
        {mode :mode to :to fire :fire} (when-not (:exit h) (:order h))
        to      (if (= mode :retreat) (or to (home-spot s (:faction h))) to)
        away?   (= mode :retreat)
        quiet?  (false? fire)
        tpos    (:target-pos seen)
        d-to    (when to (dist p to))
        armed?  (and (pos? (+ lasers arms)) (> (:hp h) (* 0.35 max-hp)))
        hungry? (and (< (:energy h 0) 10)
                     (not= mode :hold)
                     (or (not= mode :hunt) (< (:energy h 0) 4)))
        ;; Raiders and robots going home march past fights (they still
        ;; shoot what comes in range).
        engage? (and enemy (< enemy-d sense) (not quiet?) (not away?) (not (:march h))
                     (not= mode :hold)
                     (or (not= mode :guard) (< d-to 0.3)))
        {build :build build-d :build-d} seen
        free?   (nil? mode)
        siege?  (and build (not engage?) armed? (< build-d sense) (not (:exit h)) (not quiet?) (not away?)
                     (not= mode :hold)
                     (or (not= mode :guard) (< (dist to (:pos build)) 0.3)))
        a       (* 2 Math/PI (rand))
        wander  (if (= mode :hold) 0.05 0.3)]
    (cond-> [(* wander (Math/cos a)) (* wander (Math/sin a))]
      (:exit h) (add (scale (toward s p (end-spot s (:exit h) (:faction h))) 3.0))
      mid       (add (scale (towards p mid) (if (= mode :swarm) 1.2 0.4)))
      heading   (add (scale (unit heading) 0.5))
      true      (add apart)
      engage?
      (add (cond
             (not armed?)  (scale (towards (:pos enemy) p) 1.5)
             (pos? lasers) (scale (toward s p (:pos enemy)) (if (> enemy-d (* 0.7 range)) 1.2 -0.6))
             :else         (scale (toward s p (:pos enemy)) (if (= mode :hunt) 2.0 1.6))))
      siege?
      (add (if (pos? lasers)
             (scale (toward s p (:pos build)) (if (> build-d (* 0.7 range)) 1.2 0.0))
             (scale (toward s p (:pos build)) 1.6)))
      hungry?   (add (scale (toward s p (food-spot s)) 0.6))
      ;; Falling back: away from the nearest enemy it can see.
      (and away? enemy (< enemy-d sense))
      (add (scale (towards (:pos enemy) p) (* 2.0 (- 1.0 (/ enemy-d sense)))))
      ;; The robot it was sent after, while it's still out of sight.
      (and tpos (not engage?) (not away?) (not (:exit h)))
      (add (scale (toward s p tpos) 1.6))
      ;; Armed robots with nobody in sight go looking: toward the middle
      ;; of the nearest other faction here. Hunters always do.
      (and (or free? (= mode :hunt)) armed? (not (:exit h)) (or (nil? enemy) (>= enemy-d sense)))
      (add (if-let [front (nearest-front s h)] (scale (toward s p front) (if free? 0.7 1.4)) [0.0 0.0]))
      ;; Invaders with nobody to fight push on toward the middle. Rebels
      ;; who woke on a planet fight where they stand instead.
      (and free? (not= (:faction h) (:faction s "home")) (not (:exit h))
           (or (station? s) (not= "rebels" (:faction h)))
           (or (nil? enemy) (>= enemy-d sense)))
      (add (scale (toward s p (goal-spot s)) 0.4))
      ;; The spot it was sent to.
      (and to (not= mode :hunt))
      (add (scale (toward s p to)
                  (case mode
                    :hold  (min 4.0 (/ d-to 0.015))
                    :guard (min 3.0 (/ d-to 0.08))
                    (if (> d-to 0.04) 1.6 0.3)))))))

(def march-speed
  "How much faster robots go when sent through a gate on purpose (a raid,
  or home): they march straight there."
  1.5)

(defn- bumps?
  "Would going from `from` to `to` walk into a build? A robot already
  inside one (born in the Replicator, or one it was built on) walks
  freely until it's out, whichever way it goes."
  [s from to]
  (some (fn [b] (let [r (:radius (build-kinds (:kind b)))
                      d (dist to (:pos b))]
                  (and (not= :gate (:kind b)) (< d r) (>= (dist from (:pos b)) r))))
        (vals (:builds s))))

(defn- move-free
  "`h` a step on, dt seconds, steering towards what it wants."
  [s h kit seen dt]
  (let [speed   (* (:speed kit) (if (= :I (:state h)) 0.7 1.0) (if (:march h) march-speed 1.0))
        desired (scale (unit (wants s h kit seen)) speed)
        vel     (add (scale (:vel h) 0.75) (scale desired 0.25))
        [x y]   (:pos h)
        [vx vy] vel
        nx      (+ x (/ (* vx dt) aspect *size*))
        ny      (+ y (/ (* vy dt) *size*))
        ok?     (fn [a b] (and (< 0.01 a 0.99) (< 0.01 b 0.99)
                               (or (not (station? s)) (station/walkable? a b))
                               (not (bumps? s [x y] [a b]))))]
    (cond
      (ok? nx ny) (assoc h :pos [nx ny] :vel vel)
      (ok? nx y)  (assoc h :pos [nx y] :vel [vx (- vy)])
      (ok? x ny)  (assoc h :pos [x ny] :vel [(- vx) vy])
      :else       (assoc h :vel (scale vel -1.0)))))

(defn- held?
  "Is `h` being held by someone on a page (see `carry`)?"
  [s h]
  (< (:frame s 0) (:held h 0)))

(defn- move
  "`h` a step on, dt seconds, steering towards what it wants. A robot
  someone is holding stays where it's held."
  [s h kit seen dt]
  (if (held? s h)
    (assoc h :vel [0.0 0.0])
    (move-free s h kit seen dt)))

;; ---------------------------------------------------------------------------
;; Fighting

(defn- attacks
  "What `h` does to the nearest enemy this step (as seen before anyone
  moved): a laser shot if it's in range, in sight and the laser is
  ready, a claw if it's within reach."
  [s h kit {:keys [enemy enemy-d build build-d]}]
  (let [{:keys [lasers arms range]} kit
        ready? (and (pos? lasers) (<= (:cool h 0) 0) (not (false? (get-in h [:order :fire]))))
        shoot? (and enemy ready? (<= enemy-d range)
                    (clear-line? s (:pos h) (:pos enemy)))
        hold?  (false? (get-in h [:order :fire]))
        claw?  (and enemy (pos? arms) (<= enemy-d reach) (not hold?))
        ;; Nobody to fight: a build of another side will do.
        b-shoot? (and build (not shoot?) ready? (<= build-d range)
                      (clear-line? s (:pos h) (:pos build) (:id build)))
        b-claw?  (and build (not claw?) (pos? arms) (not hold?)
                      (<= build-d (+ reach (:radius (build-kinds (:kind build))))))]
    {:hits   (cond-> []
               shoot?   (conj [(:id enemy) (* 5.0 lasers) (:id h)])
               claw?    (conj [(:id enemy) (* 1.2 arms) (:id h)])
               b-shoot? (conj [(:id build) (* 5.0 lasers) (:id h)])
               b-claw?  (conj [(:id build) (* 1.2 arms) (:id h)]))
     :shot   (cond shoot?   [(:pos h) (:pos enemy)]
                   b-shoot? [(:pos h) (:pos build)])
     :spark  (cond (and claw? (< (rand) 0.3))   (:pos enemy)
                   (and b-claw? (< (rand) 0.3)) (:pos build))
     :fired? (boolean (or shoot? b-shoot?))}))

(defn- wreck [h]
  (let [[x y] (:pos h)] [x y (long (:hue h 0)) (faction-index (:faction h))]))

;; ---------------------------------------------------------------------------
;; Builds

(def build-kinds
  "What a side can build on its own world. cost is energy, taken from
  its robots there; radius is how much room it takes, in heights; most
  is how many a world can hold. Turrets shoot the nearest enemy robot in
  range every `every` steps."
  {:turret {:cost 40.0 :hp 120.0 :radius 0.022 :range 0.24 :damage 6.0 :every 12 :most 12}
   :wall   {:cost 15.0 :hp 360.0 :radius 0.026 :most 60}
   :gate   {:hp 200.0 :radius 0.03}
   ;; Each planet's own, in its middle: its side's robots come from it
   ;; (gensymbiosis.contest). Nobody builds one.
   :replicator (select-keys (:replicator contest/config) [:hp :radius])})

(def gate-power
  "A gate's power when full; what a fill costs in energy and gives."
  {:full 100.0 :cost 20.0 :gives 30.0 :mends 40.0})

(def gate-drain
  "Power a claimed world's open gate uses each step: a full gate lasts
  about twenty minutes."
  (/ 100.0 12000))

(def ^:private keep-energy
  "What each robot's energy counts from, as its side's energy (`energy-of`)."
  2.0)

(defn energy-of
  "How much energy `faction`'s robots in `s` have between them, past what
  each keeps (`keep-energy`). Theirs to live on: a side builds from its
  store (`battery`), never from its robots."
  [s faction]
  (reduce + 0.0 (keep #(when (and (= faction (:faction %)) (not (:pilot %))) (max 0.0 (- (:energy % 0) keep-energy)))
                      (vals (:hosts s)))))

;; ---------------------------------------------------------------------------
;; The store and the flywheel

(defn store-cap
  "The most a side's store holds (gensymbiosis.contest :store)."
  []
  (double (get-in contest/config [:store :cap])))

(def flywheel
  "Players spin a flywheel on their page to fill their side's store, which
  building, charging gates and moving them draw from. :rate is the most
  energy one player adds a second (a little can be saved up, to twice
  that); :cap the most one player adds before their wheel cools (a turret
  and a half); :cool-ms how long it cools. At :rate 1 and :cap 60, filling
  your share takes about a minute of steady spinning (the page's top-rate
  and friction in gensymbiosis.ui.page.flywheel go with these). The store
  also fills by itself from its robots' surplus (`bank`), up to
  `store-cap`."
  {:rate 1.0 :cap 60.0 :cool-ms 300000})

(defn battery
  "What's in side `faction`'s store, kept on its own world `s` (as
  :battery, from when only the flywheel filled it)."
  [s faction]
  (if (= faction (:faction s "home")) (:battery s 0.0) 0.0))

(defn spendable
  "What side `faction` could spend in `s`: its store, on its own world."
  [s faction]
  (battery s faction))

(defn bank
  "`s`, its own side's world, with `amount` more in the store, up to
  `store-cap`. -> [s took]."
  [s amount]
  (let [level (:battery s 0.0)
        took  (max 0.0 (min (double amount) (- (store-cap) level)))]
    [(assoc s :battery (+ level took)) took]))

(defn spin
  "Player `who` of side `faction` spins the flywheel at `now` (ms),
  offering `amount` energy to the battery on its own world `s`. The
  battery takes what the player's allowance has saved up (:rate a
  second, at most two seconds' worth), until they've given :cap; then
  their wheel cools for :cool-ms. -> [s info], info {:took :given :left
  :cool-ms :battery} and, if nothing could go in, :why: \"world\",
  \"cool\" or \"full\". An amount of 0 only asks how things stand."
  [s faction who amount now]
  (let [{:keys [rate cap cool-ms]} flywheel
        full  (store-cap)
        k     (str who)
        fresh {:given 0.0 :bank rate :at now}
        me    (let [m (get-in s [:spinners k])]
                (if (or (nil? m) (and (:cool-until m) (<= (:cool-until m) now))) fresh m))
        level (:battery s 0.0)
        info  (fn [took me]
                {:took took :given (:given me cap) :left (max 0.0 (- cap (:given me cap)))
                 :cool-ms (max 0 (- (:cool-until me 0) now)) :battery (+ level took)})]
    (cond
      (not= faction (:faction s "home")) [s {:why "world" :took 0.0 :battery 0.0}]
      (:cool-until me)                   [s (assoc (info 0.0 me) :why "cool")]
      (>= level full)                    [s (assoc (info 0.0 me) :why "full")]
      :else
      (let [bank  (min (* 2 rate) (+ (:bank me rate) (* rate (/ (max 0 (- now (:at me now))) 1000.0))))
            took  (max 0.0 (min (double amount) bank (- cap (:given me)) (- full level)))
            given (+ (:given me) took)
            me'   (if (>= given (- cap 1e-9))
                    {:cool-until (+ now cool-ms)}
                    {:given given :bank (- bank took) :at now})]
        [(-> s (assoc :battery (+ level took)) (assoc-in [:spinners k] me'))
         (info took me')]))))

(defn- pay
  "`s` with `cost` energy taken from `faction`'s store (see `spendable`)."
  [s faction cost]
  (let [b (battery s faction)]
    (cond-> s (pos? cost) (assoc :battery (max 0.0 (- b cost))))))

(defn pay-store
  "Side `faction` pays `cost` from its store on its own world `s`, for
  something elsewhere (moving its gate's far end). -> [s nil], or [s
  \"energy\"]."
  [s faction cost]
  (if (< (spendable s faction) cost) [s "energy"] [(pay s faction cost) nil]))

(defn- build-sized [s faction kind [x y :as p]]
  (let [{:keys [cost hp radius most]} (build-kinds kind)
        same (filter #(= kind (:kind %)) (vals (:builds s)))]
    (cond
      (nil? cost)                                "kind"
      (not= faction (:faction s "home"))         "world"
      (>= (count same) most)                     "full"
      (not (and (< 0.02 x 0.98) (< 0.02 y 0.98))) "place"
      (and (station? s) (not (station/walkable? x y))) "place"
      (some #(and (= :gate (:kind %)) (< (dist p (:pos %)) 0.045)) (vals (:builds s))) "gate"
      (some #(< (dist p (:pos %)) (* 0.8 (+ radius (:radius (build-kinds (:kind %)))))) (vals (:builds s))) "taken"
      (< (spendable s faction) cost)             "energy"
      :else
      (let [id (str "b" (:next-build s 1))]
        (-> s
            (pay faction cost)
            (assoc-in [:builds id] {:id id :kind kind :pos [(double x) (double y)] :faction faction :hp hp :cool 0})
            (assoc :next-build (inc (:next-build s 1))))))))

(defn build
  "Side `faction` builds a `kind` (a key of `build-kinds`) at [x y] (0-1)
  on its own world `s`, paid from its store. Not on another
  side's world, too near a gate or another build, off the station's
  floor, or past the most a world holds. -> [s nil], or [s why not]:
  \"kind\" \"world\" \"full\" \"place\" \"gate\" \"taken\" \"energy\"."
  [s faction kind p]
  (let [r (sized s (build-sized s faction kind p))]
    (if (string? r) [s r] [r nil])))

(def player-gate
  "A gate a side builds from its own planet to a rival's (see
  `build-gate`): what it costs, how often its link sends a robot through
  of its own accord (gensymbiosis.environments/migrate-once!), and what
  moving one of its ends costs (`move-gate`)."
  {:cost 40 :rate 0.05 :move-cost 10})

(defn build-gate
  "Side `faction` puts the near end of a new gate to rival planet `to` at
  [x y] (0-1) on its own planet `s`, paid from its store.
  The far end opens on `to`'s edge once the link is made
  (gensymbiosis.environments/link!). Only that side can use it. ->
  [s nil], or [s why not]: \"world\" (not your planet), \"to\" (not a
  rival planet), \"linked\" (you have a gate there), \"place\" \"gate\"
  \"taken\" \"energy\"."
  [s faction to [x y :as p]]
  (sized s
    (let [to   (str to)
          cost (:cost player-gate)
          r    (:radius (build-kinds :gate))]
      (cond
        (or (station? s) (not= faction (:faction s "home"))) [s "world"]
        (or (= to (str faction)) (not (contest/contender? to))) [s "to"]
        (contains? (set (map str (gates-out s))) to) [s "linked"]
        (not (and (< 0.06 x 0.94) (< 0.06 y 0.94))) [s "place"]
        (some #(and (= :gate (:kind %)) (< (dist p (:pos %)) 0.08)) (vals (:builds s))) [s "gate"]
        (some #(< (dist p (:pos %)) (* 0.8 (+ r (:radius (build-kinds (:kind %)))))) (vals (:builds s))) [s "taken"]
        (< (spendable s faction) cost) [s "energy"]
        :else [(-> s (pay faction cost) (assoc-in [:gate-spots to] [(double x) (double y)])) nil]))))

(defn home-gate?
  "Is gate end `b` in `s` part of a planet's gate to the station: the near
  end to home on a planet, or any end on the station? Those are never
  lost, only shut."
  [s b]
  (or (station? s) (= "home" (str (:to b)))))

(defn- spot-free
  "Why gate end `id` can't stand at [x y] in `s`, or nil: \"place\" (too
  near the edge) \"gate\" (too near another gate) \"taken\" (on
  another build)."
  [s id [x y :as p]]
  (let [r (:radius (build-kinds :gate))
        others (remove #(= id (:id %)) (vals (:builds s)))]
    (cond
      (not (and (< 0.06 x 0.94) (< 0.06 y 0.94))) "place"
      (some #(and (= :gate (:kind %)) (< (dist p (:pos %)) 0.08)) others) "gate"
      (some #(< (dist p (:pos %)) (* 0.8 (+ r (:radius (build-kinds (:kind %)))))) others) "taken")))

(defn move-gate
  "Side `faction` moves its gate end `id` in `s` to [x y] (0-1): its near
  end on its own planet (\"g-<to>\"), or the far end of its gate on
  someone else's planet (\"f-<faction>\"), for :move-cost of
  `player-gate` from its store. A near end is paid for here; a far end's
  store is on another world, so whoever moves it pays first (`pay-store`,
  gensymbiosis.world/move-gate!). Not its gate to the station. -> [s
  nil], or [s why not]: \"gate\" (no gate of yours there) \"home\" (your
  gate to the station stays put) \"place\" \"taken\" \"energy\"."
  [s faction id [x y :as p]]
  (sized s
    (let [b    (get-in s [:builds (str id)])
          cost (if (:far b) 0.0 (:move-cost player-gate))]
      (cond
        (not (and b (= :gate (:kind b)) (= (str faction) (str (:faction b))))) [s "gate"]
        (home-gate? s b) [s "home"]
        :else
        (if-let [why (spot-free s (:id b) p)]
          [s why]
          (if (< (spendable s faction) cost)
            [s "energy"]
            [(-> s
                 (pay faction cost)
                 (assoc-in [(if (:far b) :far-spots :gate-spots) (str (:to b))] [(double x) (double y)])
                 (assoc-in [:builds (:id b) :pos] [(double x) (double y)]))
             nil]))))))
(def field-cost
  "Energy a side pays for each robot its player's agent fields from a
  genome it designed (see gensymbiosis.pilot)."
  15.0)

(declare pilot-thrift)

(defn calibration
  "How much of its designer's factory calibration robot `h` still has: 1
  for a robot a player's agent fielded, halved at each birth down its line
  (its :line-gen), like a cell's inherited cytoplasm; 0 for a robot of no
  founded line."
  [h]
  (if-let [g (:line-gen h)] (Math/pow 0.5 g) 0.0))

(defn calibrated-upkeep
  "The share of the usual upkeep robot `h` pays for its calibration: none
  of it off for an ordinary robot, all the way down to `pilot-thrift` for a
  founder (the same as being driven). Children pay a half, grandchildren
  three quarters, and so on."
  [h]
  (max pilot-thrift (- 1.0 (calibration h))))

(defn field
  "Side `faction` pays for `n` new robots of its agent's design on its own
  planet `s`. -> [s' nil], or [s why]: \"world\" (not its own planet) or
  \"energy\" (it can't afford them)."
  [s faction n]
  (let [cost (* n field-cost)]
    (cond
      (or (station? s) (not= faction (:faction s "home"))) [s "world"]
      (< (spendable s faction) cost) [s "energy"]
      :else [(pay s faction cost) nil])))

(defn unbuild
  "Side `faction` takes down its build `id` in `s` (no energy back)."
  [s faction id]
  (if (and (= faction (get-in s [:builds id :faction]))
           (not (#{:gate :replicator} (get-in s [:builds id :kind]))))
    (update s :builds dissoc id)
    s))

;; ---------------------------------------------------------------------------
;; The Replicator

(def replicator-id "The id of a planet's Replicator." "rep")

(defn- replicator-down-steps
  "How many steps a Replicator stays down once it's shot down."
  [s]
  (long (/ (* 1000 (get-in contest/config [:replicator :down-s])) (get-in s [:params :move-ms] 100))))

(defn replicator-down?
  "Is the Replicator of planet `s` shot down, so it makes no robots for
  its side?"
  [s]
  (and (not (station? s)) (some? (:replicator-back s)) (nil? (get-in s [:builds replicator-id]))))

(defn replicator-back-in
  "Seconds until planet `s`'s Replicator is back, or nil while it stands."
  [s]
  (when (replicator-down? s)
    (max 0 (long (Math/ceil (/ (* (- (:replicator-back s) (:frame s 0)) (get-in s [:params :move-ms] 100)) 1000.0))))))

(defn sync-replicator
  "`s` with its Replicator: a planet has one in its middle, for its own
  side, put back at full health once the time it's down has passed."
  [s]
  (if (or (station? s) (get-in s [:builds replicator-id])
          (< (:frame s 0) (:replicator-back s 0)))
    s
    (-> s
        (assoc-in [:builds replicator-id] {:id replicator-id :kind :replicator :pos [0.5 0.5]
                                           :faction (:faction s "home")
                                           :hp (get-in contest/config [:replicator :hp])})
        (dissoc :replicator-back))))

;; ---------------------------------------------------------------------------
;; The Command Deck

(defn deck-step
  "Station `s` with its Command Deck brought up to now, once a second,
  and the holder's time on today's leaderboard (gensymbiosis.contest)."
  [s]
  (if (or (not (station? s)) (pos? (mod (:frame s 0) (max 1 (quot 1000 (get-in s [:params :move-ms] 100))))))
    s
    (let [now  (quot (System/currentTimeMillis) 1000)
          deck (-> (contest/deck-second (:deck s {}) (contest/who-is-on-deck s) now)
                   (contest/hold-second now))]
      (cond-> (assoc s :deck deck)
        (not= (:holder deck) (get-in s [:deck :holder]))
        (update-in [:events :deck] (fnil conj []) (:holder deck))))))

(def far-shut-steps
  "How long a far end shot shut stays shut, in steps (a minute)."
  600)

(defn- gate-id [to] (str "g-" to))
(defn- far-id [to] (str "f-" to))

(defn- wanted-gates
  "The gate ends `s` should have, by id: the near end of its side's gate
  to each world it links to, full of power, and the far end of each
  linked planet's gate to it."
  [s]
  (let [own (:faction s "home")
        hp  (:hp (build-kinds :gate))]
    (into {}
          (for [to (map str (:gates s))
                [id b] [(when (and (near-end? s own) (contains? (set (map str (gates-out s))) to))
                          [(gate-id to) {:kind :gate :to to :faction own :pos (gate s to) :hp hp
                                         :power (:full gate-power)}])
                        (when (and (far-end? s to to) (contains? (set (map str (gates-in s))) to))
                          [(far-id to) {:kind :gate :to to :faction to :far true :pos (far-spot s to) :hp hp}])]
                :when id]
            [id (assoc b :id id)]))))

(defn sync-gates
  "`s` with the gate ends its links call for (see `wanted-gates`), and
  none for links that went away. Ends already there keep their state."
  [s]
  (let [want (sized s (wanted-gates s))
        have (set (keep (fn [b] (when (= :gate (:kind b)) (:id b))) (vals (:builds s))))]
    (if (= (set (keys want)) have)
      s
      (as-> s s
        (reduce (fn [s id] (update s :builds dissoc id)) s (remove want have))
        (reduce (fn [s id] (assoc-in s [:builds id] (want id))) s (remove have (keys want)))))))

(defn- end-open [e]
  (and (pos? (:hp e 0)) (pos? (:power e 1.0)) (not (:shut e))))

(defn end-of
  "The gate end in `s` that robots of `faction` use for world `to`, if
  there is one yet."
  [s to faction]
  (cond (near-end? s faction)  (get-in s [:builds (gate-id to)])
        (far-end? s to faction) (get-in s [:builds (far-id to)])))

(defn end-open?
  "Can robots of `faction` go between `s` and world `to` through their
  end here? Only through their own side's gate, and only while that end
  is open (one not synced yet lets them)."
  [s to faction]
  (let [to (str to)]
    (boolean (and (has-end? s to faction)
                  (if-let [e (end-of s to faction)] (end-open e) true)))))

(defn gate-open?
  "Is the near end of this world's side's gate to world `to` open? Yes
  unless it is out of power or worn down. A world with no gate build for
  it (none synced yet) lets robots through."
  [s to]
  (if-let [g (get-in s [:builds (gate-id to)])]
    (end-open g)
    true))

(defn power-gate
  "Side `faction` fills its gate to world `to` in `s` with power (and
  mends it), paid from its store. -> [s nil] or [s why
  not]: \"world\" \"gate\" \"full\" \"energy\"."
  [s faction to]
  (let [{:keys [full cost gives mends]} gate-power
        g (get-in s [:builds (gate-id to)])]
    (cond
      (not= faction (:faction s "home")) [s "world"]
      (nil? g) [s "gate"]
      (and (>= (:power g) (- full 1)) (>= (:hp g) (:hp (build-kinds :gate)))) [s "full"]
      (< (spendable s faction) cost) [s "energy"]
      :else [(-> s
                 (pay faction cost)
                 (update-in [:builds (gate-id to)]
                            (fn [g] (-> g
                                        (update :power #(min full (+ % gives)))
                                        (update :hp #(min (:hp (build-kinds :gate)) (+ % mends)))))))
             nil])))

(declare lose-gate)

(defn- drain-gates
  "On a world its side's players keep (:claimed), each open gate uses up
  a little power, and a built gate that runs out is gone (`lose-gate`);
  elsewhere gates stay full."
  [s]
  (reduce (fn [s b]
            (if (and (= :gate (:kind b)) (not (:far b)))
              (let [p (if (:claimed s) (max 0.0 (- (:power b 0) gate-drain)) (:full gate-power))]
                (if (and (<= p 0) (not (home-gate? s b)))
                  (lose-gate s b)
                  (assoc-in s [:builds (:id b) :power] p)))
              s))
          s (vals (:builds s))))

(defn- gates-later?
  "Does `h` leave enemy gates alone for now? Hunters, and robots doing as
  they please, go after the enemy's robots first: a gate waits while
  there are enemies here (see `fronts`)."
  [s h]
  (and (let [m (get-in h [:order :mode])] (or (nil? m) (= :hunt m)))
       (some? (nearest-front s h))))

(defn- nearest-build
  "The nearest build of another side than `h`'s within sense: [build d].
  Gates only once `h` has no enemies here to go after (`gates-later?`)."
  [s builds h]
  (let [p (:pos h) f (:faction h)
        later? (gates-later? s h)]
    (reduce (fn [[_ bd :as best] b]
              (if (or (= f (:faction b)) (and later? (= :gate (:kind b))))
                best
                (let [d (dist p (:pos b))]
                  (if (and (< d sense) (< d bd)) [b d] best))))
            [nil Double/MAX_VALUE] builds)))

(defn- turret-fire
  "What the turrets of `s` do this step, at `hosts` (as they were before
  anyone moved): [builds' hits shots]."
  [s hosts]
  (let [{:keys [range damage every]} (build-kinds :turret)]
    (reduce (fn [[bs hits shots] b]
              (if (or (not= :turret (:kind b)) (pos? (:cool b 0)))
                [(cond-> bs (= :turret (:kind b)) (update-in [(:id b) :cool] dec)) hits shots]
                (let [[t d] (reduce (fn [[_ bd :as best] h]
                                      (if (= (:faction b) (:faction h))
                                        best
                                        (let [d (dist (:pos b) (:pos h))]
                                          (if (< d bd) [h d] best))))
                                    [nil Double/MAX_VALUE] hosts)]
                  (if (and t (<= d range) (clear-line? s (:pos b) (:pos t)))
                    [(assoc-in bs [(:id b) :cool] every)
                     (conj hits [(:id t) damage (:id b)])
                     (conj shots [(:pos b) (:pos t)])]
                    [bs hits shots]))))
            [(:builds s) [] []] (vals (:builds s)))))

(defn lose-gate
  "`s` without gate end `b`, gone for good: shot down or out of power.
  Its link goes too (gensymbiosis.environments takes [owner to] from
  :gates-lost), so the other end goes on the other world, and until then
  this world doesn't put it back (`wanted-gates`)."
  [s b]
  (let [owner (if (:far b) (str (:to b)) (str (:faction s "home")))
        to    (if (:far b) (str (:faction s "home")) (str (:to b)))
        [x y] (:pos b)]
    (-> s
        (update :builds dissoc (:id b))
        (update (if (:far b) :far-spots :gate-spots) dissoc (str (:to b)))
        (update (if (:far b) :gates-in :gates-out) #(disj (into (sorted-set) (map str) (or % (:gates s))) (str (:to b))))
        (update :gates-lost (fnil conj #{}) [owner to])
        (update-in [:events :wrecks] (fnil conj []) [x y 0 (faction-index (:faction b))]))))

(defn- damage-builds
  "`s` with the damage done to its builds this step; builds worn to
  nothing come down and leave a wreck, but a gate only shuts. Builds
  mend slowly."
  [s dmg]
  (reduce (fn [s b]
            (let [most (:hp (build-kinds (:kind b)))
                  hp (min most (- (+ (:hp b) 0.02) (get-in dmg [(:id b) :d] 0.0)))]
              (if (and (<= hp 0) (not= :gate (:kind b)))
                (-> s
                    (update :builds dissoc (:id b))
                    (update-in [:events :wrecks] (fnil conj [])
                               (let [[x y] (:pos b)] [x y 0 (faction-index (:faction b))]))
                    ;; A Replicator shot down: no robots for a while.
                    (cond-> (= :replicator (:kind b))
                      (assoc :replicator-back (+ (:frame s 0) (replicator-down-steps s)))))
                (cond
                  ;; A built gate shot down at either end is gone.
                  (and (<= hp 0) (not (home-gate? s b)) (not (:shut b)))
                  (lose-gate s b)
                  ;; A far end shot shut stays shut a while, whatever comes
                  ;; at it, then opens again at half health.
                  (:shut b)
                  (if (>= (:frame s 0) (:shut-until b 0))
                    (update-in s [:builds (:id b)] #(-> % (assoc :hp (* 0.5 most)) (dissoc :shut :shut-until)))
                    s)
                  (and (<= hp 0) (:far b))
                  (update-in s [:builds (:id b)] assoc :hp 0.0 :shut true :shut-until (+ (:frame s 0) far-shut-steps))
                  ;; A near end worn down loses its power: it stays shut
                  ;; until its side fills it again.
                  (and (<= hp 0) (= :gate (:kind b)))
                  (update-in s [:builds (:id b)] assoc :hp 0.0 :power 0.0)
                  :else (assoc-in s [:builds (:id b) :hp] hp)))))
          s (vals (:builds s))))

;; ---------------------------------------------------------------------------
;; A step

(defn send-to-gate
  "Pick a robot to walk to world `to` (one not already leaving, or under
  orders): one of this world's side, through its open near end, or one
  of `to`'s side going home through the far end of its gate. Robots far
  from home are likelier to be picked."
  [s to]
  (let [to    (str to)
        own   (:faction s "home")
        cands (remove #(or (:exit %) (:order %)) (vals (:hosts s)))
        home  (when (end-open? s to own) (filter #(= own (:faction %)) cands))
        away  (when (end-open? s to to) (filter #(= to (:faction %)) cands))
        h     (cond (and (seq away) (or (empty? home) (< (rand) 0.7))) (rand-nth (vec away))
                    (seq home) (rand-nth (vec home)))]
    (if h (assoc-in s [:hosts (:id h) :exit] to) s)))

(def plating
  "Command plating: the armour a robot gains while a player's agent drives
  it, on top of its panels' (see `plated-armour`)."
  0.35)

(def plated-armour "The most armour a driven robot can have." 0.8)

(def plated-mend
  "Hit points a driven robot mends a step (ten steps a second); an
  ordinary one mends 0.04."
  0.15)

(def pilot-thrift
  "The share of its upkeep a driven robot pays (see gensymbiosis.world's
  feed): an agent's robot runs lean."
  0.25)

(def pilot-floor
  "The least energy a driven robot has: it can't starve while an agent
  drives it, though it can still be destroyed."
  5.0)

(defn news
  "Robot `h` with `f` applied to its pilot's news at `k` (what has
  happened to it since its pilot last looked); a robot nobody drives is
  left alone."
  [h k f & args]
  (if (:pilot h) (apply update-in h [:pilot :news k] f args) h))

(declare step-sized)

(declare quiet-pilots-leave)

(defn step
  "The robots of world `s` one step on: placed if new, moved, firing.
  Destroyed robots go (bury is world's `bury`, called with the state, the
  robot and why); robots at their gate go to :departures. Shots, sparks
  and wrecks are added to :events for the pages."
  [s bury]
  (sized s (deck-step (step-sized (quiet-pilots-leave (drain-gates (sync-replicator (sync-gates s)))) bury))))

(defn- step-sized [s bury]
  (let [p     (:params s)
        dt    (/ (:move-ms p 100) 1000.0)
        hosts (mapv #(place s %) (vals (:hosts s)))
        g     (grid hosts)
        s     (assoc s ::fronts (fronts hosts))
        kits  (mapv kit-of hosts)
        builds (vals (:builds s))
        seen  (mapv (fn [h] (cond-> (scan h (around g h))
                              builds (merge (let [[b d] (nearest-build s builds h)]
                                              (when b {:build b :build-d d})))
                              (get-in h [:order :target]) (aimed s h)))
                    hosts)
        [bs t-hits t-shots] (if builds (turret-fire s hosts) [nil [] []])
        s     (cond-> s builds (assoc :builds bs))
        acts  (mapv (fn [h kit sn] [(move s h kit sn dt) (attacks s h kit sn)]) hosts kits seen)
        moved (mapv first acts)
        dmg   (reduce (fn [m [id d by]]
                        (-> m (update-in [id :d] (fnil + 0.0) d) (assoc-in [id :by] by)))
                      {} (concat t-hits (mapcat (comp :hits second) acts)))
        by-id (into {} (map (juxt :id identity)) moved)
        s     (reduce
               (fn [s [h {:keys [fired?]}]]
                 (let [{:keys [armour max-hp]} (kit-of h)
                       ;; Command plating: a driven robot takes less and mends.
                       [armour mend] (if (:pilot h)
                                       [(min plated-armour (+ armour plating)) plated-mend]
                                       [armour 0.04])
                       {:keys [d by]} (get dmg (:id h))
                       hp  (min max-hp (+ (- (:hp h max-hp) (* (or d 0.0) (- 1 armour))) mend))
                       h   (cond-> (assoc h :hp hp :cool (if fired? (+ 8 (rand-int 5)) (dec (:cool h 0))))
                             (and d (pos? d))
                             (-> (news :hits (fnil inc 0))
                                 (news :damage (fnil + 0.0) (* d (- 1 armour)))
                                 (news :hit-by (fnil conj #{})
                                       (or (some-> (get-in s [:builds by]) :faction (str " turret"))
                                           (:faction (get by-id by)) "something"))))]
                   (cond
                     (<= hp 0)
                     (let [killer (get by-id by)
                           turret (get-in s [:builds by])]
                       (-> s
                           (update :hosts dissoc (:id h))
                           (bury h (if turret
                                     (str "destroyed by a " (:faction turret) " turret")
                                     (str "destroyed by a " (or (:faction killer) "stranger") " robot")))
                           (update-in [:events :wrecks] (fnil conj []) (wreck h))
                           (cond-> (get-in s [:hosts by])
                             (update-in [:hosts by :energy] #(min (:max-energy p 40) (+ (or % 0) 6.0))))
                           (cond-> (get-in s [:hosts by :pilot])
                             (update-in [:hosts by] news :kills (fnil conj [])
                                        (str (:name h) " (" (:faction h) ")")))))

                     (and (:exit h) (not (end-open? s (:exit h) (:faction h))))
                     (assoc-in s [:hosts (:id h)] (dissoc h :exit :raid :march))

                     ;; A marching squad crowds the gate, so it goes
                     ;; through from a little further out.
                     (and (:exit h) (< (dist (:pos h) (end-spot s (:exit h) (:faction h)))
                                       (if (:march h) (* 2.5 gate-radius) gate-radius)))
                     (-> s
                         (update :hosts dissoc (:id h))
                         (update :departures (fnil conj []) h)
                         (bury h (str "left for " (:exit h))))

                     :else (assoc-in s [:hosts (:id h)] h))))
               s acts)
        ;; A robot that took its killer's last shot this step may have been
        ;; written back after the loot: the loot goes to the living only.
        s      (cond-> s builds (damage-builds dmg))
        shots  (concat t-shots (keep (fn [[_ {:keys [shot]}]] shot) acts))
        sparks (keep (fn [[_ {:keys [spark]}]] spark) acts)]
    (-> s
        (update :frame (fnil inc 0))
        (update-in [:events :shots] (fnil into []) (map (fn [[a b]] (into a b))) shots)
        (update-in [:events :sparks] (fnil into []) sparks)
        (dissoc ::fronts))))

(defn take-departures
  "-> [s robots that went through a gate]"
  [s]
  [(dissoc s :departures) (:departures s)])

;; ---------------------------------------------------------------------------
;; What the pages see

(def state-bits {:S 0 :I 1 :R 2})

(defn- q [v] (Math/round (* 1000.0 (double v))))

(defn look
  "What a page needs to draw `h`: its id, name, faction, hue and parts,
  and the genome (for the shapes of its parts)."
  [h]
  {:id (:id h) :name (:name h) :faction (faction-index (:faction h)) :hue (long (:hue h 0))
   :parts (get-in h [:traits :parts]) :genome (:genome h)
   :parent (:parent h) :age (:age h 0) :energy (Math/round (double (:energy h 0)))})

(defn looks-to-send
  "Robots whose looks go with this snapshot, given `known` (id -> parts,
  as last sent): new robots, robots whose parts changed (a virus broke a
  gene, or was cut out), and a tenth of the rest in turn, so a page that
  just opened knows everyone within ten snapshots. -> [robots known']"
  [s known]
  (let [hs   (filter :pos (vals (:hosts s)))
        slot (mod (:frame s 0) 10)]
    [(filterv (fn [h] (or (not= (get known (:id h)) (get-in h [:traits :parts]))
                          (= slot (mod (hash (:id h)) 10))))
              hs)
     (into {} (map (juxt :id #(get-in % [:traits :parts]))) hs)]))

(defn snapshot
  "The battlefield for the pages, compact: robots as a flat vector
  [id-number x y flags ...] (x and y 0-1000; flags: state in bits 0-1,
  provirus bit 2, faction in bits 3-5, facing left bit 6, health 0-3 in
  bits 7-8, lasers working bit 9, under orders bit 10, driven by a pilot
  bit 11), and what happened since the events
  were last cleared. `robots` are the ones whose looks go along."
  [s robots]
  (let [hs (vals (:hosts s))]
    {:frame  (:frame s 0)
     :robots (vec (mapcat (fn [h]
                            (let [[x y] (:pos h [0.5 0.5])
                                  {:keys [max-hp lasers]} (kit-of h)
                                  health (min 3 (long (* 4 (/ (max 0 (:hp h max-hp)) max-hp))))]
                              [(parse-long (subs (:id h) 1)) (q x) (q y)
                               (bit-or (state-bits (:state h) 0)
                                       (if (and (:provirus h) (not= :I (:state h))) 4 0)
                                       (bit-shift-left (bit-and (faction-index (:faction h)) 7) 3)
                                       (if (neg? (first (:vel h [0 0]))) 64 0)
                                       (bit-shift-left health 7)
                                       (if (pos? lasers) 512 0)
                                       (if (:order h) 1024 0)
                                       (if (:pilot h) 2048 0))]))
                          (filter :pos hs)))
     :looks  (mapv look robots)
     ;; Who drives the driven robots: [id-number name ...].
     :pilots (vec (mapcat (fn [h] [(parse-long (subs (:id h) 1)) (str (get-in h [:pilot :name] "pilot"))])
                          (filter :pilot hs)))
     :shots  (mapv #(mapv q %) (get-in s [:events :shots]))
     :sparks (mapv #(mapv q %) (get-in s [:events :sparks]))
     :wrecks (mapv (fn [[x y hue f]] [(q x) (q y) hue f]) (get-in s [:events :wrecks]))
     ;; Gate ends here, by id: near ends "g-<to>", far ends "f-<owner>".
     :gates  (into {} (for [b (vals (:builds s)) :when (= :gate (:kind b))] [(:id b) (mapv q (:pos b))]))
     ;; Builds: [id-number x y kind faction health 0-3], kind 0 turret 1
     ;; wall 2 Replicator (id-number 0).
     :builds (mapv (fn [b] (let [[x y] (:pos b) most (:hp (build-kinds (:kind b)))]
                             [(or (parse-long (subs (:id b) 1)) 0) (q x) (q y) (case (:kind b) :wall 1 :replicator 2 0)
                              (faction-index (:faction b)) (min 3 (long (* 4 (/ (max 0 (:hp b)) most))))]))
                   (remove #(= :gate (:kind %)) (vals (:builds s))))
     ;; Each gate end's power (nil for a far end) and health, 0-100,
     ;; whether it's open, its side and the world it leads to:
     ;; {id [power health open side to]}.
     :gate-state (into {} (for [b (vals (:builds s)) :when (= :gate (:kind b))]
                            [(:id b) [(when-not (:far b) (Math/round (* 100.0 (/ (:power b 0) (:full gate-power)))))
                                      (Math/round (* 100.0 (/ (max 0.0 (:hp b 0)) (:hp (build-kinds :gate)))))
                                      (end-open b) (faction-index (:faction b)) (:to b)]]))
     ;; What's in the battery of this world's side (see `spin`).
     :battery (Math/round (double (:battery s 0.0)))
     ;; A shot-down Replicator: [seconds until it's back, seconds it's
     ;; down in all] (nil while it stands).
     :rep-down (some-> (replicator-back-in s) (vector (get-in contest/config [:replicator :down-s])))
     ;; What each side's robots here have over what they keep:
     ;; {faction energy} (only shown; building draws on the store).
     :energy (into {} (for [[f hs] (group-by :faction hs)]
                        [(faction-index f)
                         (Math/round (reduce + 0.0 (map #(max 0.0 (- (:energy % 0) keep-energy)) hs)))]))}))

(def hold-steps
  "How long a robot stays held after the last word from the page holding
  it, in battle steps."
  20)

(declare carry-sized)

(defn carry
  "Robot `id` of world `s`, picked up on a page and held at x, y (0-1);
  with `drop?`, put down there. Held robots don't walk, but can still be
  shot. On the station a robot can't be held over a wall: it stays at the
  last spot on the floor. Put down on a gate, it goes through."
  [s id x y drop?]
  (sized s (carry-sized s id x y drop?)))

(defn- carry-sized [s id x y drop?]
  (if-let [h (get-in s [:hosts id])]
    (let [x    (max 0.02 (min 0.98 (double x)))
          y    (max 0.02 (min 0.98 (double y)))
          ok?  (or (not (station? s)) (station/walkable? x y))
          h    (cond-> (assoc h :vel [0.0 0.0])
                 ok?   (assoc :pos [x y])
                 true  (assoc :held (if drop? 0 (+ (:frame s 0) hold-steps))))
          gate (when drop?
                 (some #(when (and (end-open? s % (:faction h))
                                   (< (dist (:pos h) (end-spot s % (:faction h))) (* 2 gate-radius)))
                          %)
                       (map str (:gates s))))]
      (assoc-in s [:hosts id] (cond-> h gate (assoc :exit gate))))
    s))

(defn raid
  "Robots `ids` of side `faction` in `s` march through their side's own
  gate to rival world `to`; they come out fed and make for its Replicator,
  or the Command Deck on the station (`raid-goal`). With `to`
  their own planet, on a world that isn't theirs, they march back home
  through the far end of their gate instead: a side's gates go both ways
  for it. -> [s how many went], or [s 0 why not]: \"gate\" (no open
  gate of yours there)."
  [s ids faction to]
  (let [to    (str to)
        home? (= to (str faction))
        ok?   (and (end-open? s to faction)
                   (if home? (not (near-end? s faction)) (near-end? s faction)))]
    (if-not ok?
      [s 0 "gate"]
      (let [ids (filter #(= faction (get-in s [:hosts % :faction])) ids)]
        [(reduce (fn [s id] (update-in s [:hosts id] #(-> % (dissoc :order :raid)
                                                          (assoc :exit to :march true)
                                                          (cond-> (not home?) (assoc :raid true)))))
                 s ids)
         (count ids)]))))

(defn order
  "Robots `ids` of world `s` that belong to `faction` get an order: mode
  (one of `modes`, or nil to let them go) and the spot [x y] (0-1) to
  go to. Holding or guarding with no spot stays where each one is. Robots of other
  factions, or not here, are left alone. -> [s how many took it]"
  [s ids faction mode to]
  (let [ids (filter #(= faction (get-in s [:hosts % :faction])) ids)]
    [(reduce (fn [s id]
               (update-in s [:hosts id]
                          (fn [h]
                            (if mode
                              (assoc h :order {:mode mode :to (or to (when (#{:hold :guard} mode) (:pos h)))})
                              (dissoc h :order)))))
             s ids)
     (count ids)]))

;; ---------------------------------------------------------------------------
;; Pilots: an agent acting for a player drives a few of their side's robots

(def pilot-quiet-steps
  "How long a pilot can say nothing before its robots go back to their own
  ways, in battle steps (three minutes)."
  1800)

(def max-said "The longest a pilot's line can be, in characters." 140)

(defn- pilot-of [s id] (get-in s [:hosts id :pilot]))

(defn- yours?
  "Is robot `id` driven by the player `sub`?"
  [s id sub]
  (= sub (:sub (pilot-of s id))))

(defn inhabit
  "Player `pilot` ({:sub :name}), on side `faction`, takes the wheel of
  robot `id`. -> [s nil], or [s why]: \"robot\" (none here), \"side\" (not
  theirs) or \"taken\" (someone else drives it)."
  [s id faction pilot]
  (let [h (get-in s [:hosts id])]
    (cond
      (nil? h) [s "robot"]
      (not= faction (:faction h)) [s "side"]
      (and (:pilot h) (not= (:sub pilot) (get-in h [:pilot :sub]))) [s "taken"]
      :else [(assoc-in s [:hosts id :pilot] (assoc (select-keys pilot [:sub :name]) :at (:frame s 0))) nil])))

(defn release
  "Player `sub` lets go of robot `id`: its pilot's order goes too."
  [s id sub]
  (if (yours? s id sub)
    (update-in s [:hosts id] (fn [h] (cond-> (dissoc h :pilot)
                                       (get-in h [:order :pilot?]) (dissoc :order))))
    s))

(defn pilot-order
  "Player `sub`'s order for robot `id`, which they drive: `mode` (one of
  `modes`; :hunt with a target, else :guard), the spot `to` [x y] (0-1), a `target` robot
  to go after, and `fire` (false holds fire). The order stays until the
  next one, or until the pilot goes quiet. -> [s nil] or [s why]:
  \"robot\" or \"pilot\" (not driven by them)."
  [s id sub {:keys [mode to target fire]}]
  (cond
    (nil? (get-in s [:hosts id])) [s "robot"]
    (not (yours? s id sub)) [s "pilot"]
    :else
    [(update-in s [:hosts id]
                (fn [h]
                  (-> h
                      (assoc :order (cond-> {:mode (or mode (if target :hunt :guard)) :pilot? true
                                             ;; With no spot, a retreat falls back to
                                             ;; where its side comes in (see `wants`),
                                             ;; a hunt goes anywhere, as the page's
                                             ;; hunt does; anything else stays about here.
                                             :to (or to (when-not (#{:retreat :hunt} mode) (:pos h)))}
                                      target       (assoc :target target)
                                      (false? fire) (assoc :fire false)))
                      (assoc-in [:pilot :at] (:frame s 0)))))
     nil]))

(defn say
  "Player `sub`'s robot `id` says `text` (cut to max-said), signed with the
  pilot's name. -> [s nil] or [s why]."
  [s id sub text]
  (cond
    (nil? (get-in s [:hosts id])) [s "robot"]
    (not (yours? s id sub)) [s "pilot"]
    :else (let [{:keys [name]} (pilot-of s id)
                t (let [t (str/trim (str/replace (str text) #"\s+" " "))]
                    (if (> (count t) max-said) (subs t 0 max-said) t))]
            [(-> s
                 (assoc-in [:hosts id :said] {:text t :by name :frame (:frame s 0)})
                 (assoc-in [:hosts id :pilot :at] (:frame s 0)))
             nil])))

(defn board
  "Robot `id`, which its pilot drove through a gate (or that was turned
  back at one), is here still driven by `pilot` ({:sub :name}), with `v`
  in the pilot's news at `k` (:arrived or :turned-back). Nothing happens
  if it isn't here or someone else has taken it."
  [s id pilot k v]
  (let [h (get-in s [:hosts id])]
    (if (or (nil? h) (and (:pilot h) (not= (:sub pilot) (get-in h [:pilot :sub]))))
      s
      (update-in s [:hosts id]
                 #(-> %
                      (assoc :pilot (assoc (select-keys pilot [:sub :name :news]) :at (:frame s 0)))
                      (news k (constantly v)))))))

(defn take-news
  "Robot `id`'s news for player `sub`, who drives it: [s' news], with the
  news cleared, or [s nil]."
  [s id sub]
  (if (yours? s id sub)
    [(update-in s [:hosts id :pilot] dissoc :news) (get-in s [:hosts id :pilot :news])]
    [s nil]))

(defn touch-pilot
  "Player `sub` looked through robot `id`: it still has a pilot."
  [s id sub]
  (if (yours? s id sub) (assoc-in s [:hosts id :pilot :at] (:frame s 0)) s))

(defn- quiet-pilots-leave
  "Robots whose pilots have said nothing for pilot-quiet-steps go back to
  their own ways (checked every 50 steps)."
  [s]
  (let [f (:frame s 0)]
    (if-not (zero? (mod f 50))
      s
      (reduce (fn [s [id h]]
                (if (and (:pilot h) (> (- f (get-in h [:pilot :at] 0)) pilot-quiet-steps))
                  (release s id (get-in h [:pilot :sub]))
                  s))
              s (:hosts s)))))

(defn clear-events [s] (dissoc s :events))

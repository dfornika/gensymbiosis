(ns gensymbiosis.battle
  "Where the robots of a world are, and the fighting. Each world
  (gensymbiosis.world) is also a battlefield: every robot has a place, a
  heading and hit points, and ten times a second (:move-ms) they move and
  fight. The genetics (eating, dividing, infection) keeps its own slower
  tick; this namespace only reads what the genome made.

  Factions: a robot belongs to the faction of the world it was born in
  (the world's :faction, its environment's id), or to its parent's, and
  keeps it when it goes through a gate to another world, where it's an
  invader. Robots of a faction flock: they keep a little apart, line up,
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

  A robot shot to nothing leaves a wreck and gives its killer some energy.
  Gates lead to the other worlds this one links to: a robot picked to
  leave (`send-off`) walks to the gate and goes through (:departures).

  Positions run from 0 to 1 across and down the world, which is
  `aspect` times as wide as it is high; distances are in heights of a
  planet. The station is `station/size` times bigger each way, so there
  the same distances and speeds cover less of it (`*size*`)."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]))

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

(defn size-of [s] (if (station? s) station/size 1.0))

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
  (mapv station/room-centre [:sequencing :archive :greenhouse :repair :dreams :bunks :hangar :reactor]))

(defn gate
  "Where the gate to world `to` is in this world."
  [s to]
  (let [spots (if (station? s) station-gates open-gates)
        spot  (get-in places/by-id [(str to) :gate])]
    (nth spots (or spot (mod (hash (str to)) 4)))))

(defn home-spot
  "Where robots of `faction` come into being here: the middle of the
  world for its own faction (central command on the station), the
  rebels' gate for the rebels, otherwise the gate from their world."
  [s faction]
  (let [own (:faction s "home")]
    (cond
      (= faction own) (if (station? s) (station/room-centre :command) [0.5 0.5])
      :else (gate s faction))))

(defn food-spot
  "Where the food is: the greenhouse on the station, the middle elsewhere."
  [s]
  (if (station? s) (station/room-centre :greenhouse) [0.5 0.5]))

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
                   (:entry host) (gate s (:entry host))
                   :else         (home-spot s (:faction host)))
          a      (* 2 Math/PI (rand))]
      (-> host
          (assoc :pos (standable s (jitter base 0.04) base)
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

(defn- clear-line?
  "On the station, no wall between a and b (a few points along the line)."
  [s a b]
  (or (not (station? s))
      (every? (fn [f] (let [[x1 y1] a [x2 y2] b]
                        (station/walkable? (+ x1 (* f (- x2 x1))) (+ y1 (* f (- y2 y1))))))
              [0.25 0.5 0.75])))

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
                    push (if (and (< d 0.03) (> d 1e-6)) (/ (* 2.0 (- 1.0 (/ d 0.03))) d) 0.0)]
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
    :hunt   go after the nearest enemies anywhere, eating only when starving"
  #{:hold :guard :swarm :hunt})

(defn- wants
  "Where `h` would like to go, as a vector: its flock, the enemy, the food,
  the gate, and the spot its side sent it to."
  [s h kit {:keys [mid heading apart enemy enemy-d]}]
  (let [{:keys [lasers arms range max-hp]} kit
        p       (:pos h)
        {mode :mode to :to} (when-not (:exit h) (:order h))
        d-to    (when to (dist p to))
        armed?  (and (pos? (+ lasers arms)) (> (:hp h) (* 0.35 max-hp)))
        hungry? (and (< (:energy h 0) 10)
                     (not= mode :hold)
                     (or (not= mode :hunt) (< (:energy h 0) 4)))
        engage? (and enemy (< enemy-d sense)
                     (not= mode :hold)
                     (or (not= mode :guard) (< d-to 0.3)))
        free?   (nil? mode)
        a       (* 2 Math/PI (rand))
        wander  (if (= mode :hold) 0.05 0.3)]
    (cond-> [(* wander (Math/cos a)) (* wander (Math/sin a))]
      (:exit h) (add (scale (towards p (gate s (:exit h))) 3.0))
      mid       (add (scale (towards p mid) (if (= mode :swarm) 1.2 0.4)))
      heading   (add (scale (unit heading) 0.5))
      true      (add apart)
      engage?
      (add (cond
             (not armed?)  (scale (towards (:pos enemy) p) 1.5)
             (pos? lasers) (scale (towards p (:pos enemy)) (if (> enemy-d (* 0.7 range)) 1.2 -0.6))
             :else         (scale (towards p (:pos enemy)) (if (= mode :hunt) 2.0 1.6))))
      hungry?   (add (scale (towards p (food-spot s)) 0.6))
      ;; Armed robots with nobody in sight go looking: toward the middle
      ;; of the nearest other faction here. Hunters always do.
      (and (or free? (= mode :hunt)) armed? (not (:exit h)) (or (nil? enemy) (>= enemy-d sense)))
      (add (if-let [front (nearest-front s h)] (scale (towards p front) (if free? 0.7 1.4)) [0.0 0.0]))
      ;; Invaders with nobody to fight push on toward the middle.
      (and free? (not= (:faction h) (:faction s "home")) (not (:exit h))
           (or (nil? enemy) (>= enemy-d sense)))
      (add (scale (towards p (home-spot s (:faction s "home"))) 0.4))
      ;; The spot it was sent to.
      (and to (not= mode :hunt))
      (add (scale (towards p to)
                  (case mode
                    :hold  (min 4.0 (/ d-to 0.015))
                    :guard (min 3.0 (/ d-to 0.08))
                    (if (> d-to 0.04) 1.6 0.3)))))))

(defn- move-free
  "`h` a step on, dt seconds, steering towards what it wants."
  [s h kit seen dt]
  (let [speed   (* (:speed kit) (if (= :I (:state h)) 0.7 1.0))
        desired (scale (unit (wants s h kit seen)) speed)
        vel     (add (scale (:vel h) 0.75) (scale desired 0.25))
        [x y]   (:pos h)
        [vx vy] vel
        nx      (+ x (/ (* vx dt) aspect *size*))
        ny      (+ y (/ (* vy dt) *size*))
        ok?     (fn [a b] (and (< 0.01 a 0.99) (< 0.01 b 0.99)
                               (or (not (station? s)) (station/walkable? a b))))]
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
  [s h kit {:keys [enemy enemy-d]}]
  (let [{:keys [lasers arms range]} kit
        shoot? (and enemy (pos? lasers) (<= (:cool h 0) 0) (<= enemy-d range)
                    (clear-line? s (:pos h) (:pos enemy)))
        claw?  (and enemy (pos? arms) (<= enemy-d reach))]
    {:hits   (cond-> []
               shoot? (conj [(:id enemy) (* 5.0 lasers) (:id h)])
               claw?  (conj [(:id enemy) (* 1.2 arms) (:id h)]))
     :shot   (when shoot? [(:pos h) (:pos enemy)])
     :spark  (when (and claw? (< (rand) 0.3)) (:pos enemy))
     :fired? (boolean shoot?)}))

(defn- wreck [h]
  (let [[x y] (:pos h)] [x y (long (:hue h 0)) (faction-index (:faction h))]))

;; ---------------------------------------------------------------------------
;; A step

(defn send-to-gate
  "Pick a robot to walk to the gate to world `to` (one not already
  leaving). Invaders are likelier to be picked: they go home."
  [s to]
  (let [own   (:faction s "home")
        cands (remove #(or (:exit %) (:order %)) (vals (:hosts s)))
        away  (filter #(and (not= own (:faction %)) (= to (:faction %))) cands)
        h     (if (and (seq away) (< (rand) 0.7)) (rand-nth (vec away)) (some-> (seq cands) vec rand-nth))]
    (if h (assoc-in s [:hosts (:id h) :exit] to) s)))

(declare step-sized)

(defn step
  "The robots of world `s` one step on: placed if new, moved, firing.
  Destroyed robots go (bury is world's `bury`, called with the state, the
  robot and why); robots at their gate go to :departures. Shots, sparks
  and wrecks are added to :events for the pages."
  [s bury]
  (sized s (step-sized s bury)))

(defn- step-sized [s bury]
  (let [p     (:params s)
        dt    (/ (:move-ms p 100) 1000.0)
        hosts (mapv #(place s %) (vals (:hosts s)))
        g     (grid hosts)
        s     (assoc s ::fronts (fronts hosts))
        kits  (mapv kit-of hosts)
        seen  (mapv (fn [h] (scan h (around g h))) hosts)
        acts  (mapv (fn [h kit sn] [(move s h kit sn dt) (attacks s h kit sn)]) hosts kits seen)
        moved (mapv first acts)
        dmg   (reduce (fn [m [_ {:keys [hits]}]]
                        (reduce (fn [m [id d by]]
                                  (-> m (update-in [id :d] (fnil + 0.0) d) (assoc-in [id :by] by)))
                                m hits))
                      {} acts)
        by-id (into {} (map (juxt :id identity)) moved)
        s     (reduce
               (fn [s [h {:keys [fired?]}]]
                 (let [{:keys [armour max-hp]} (kit-of h)
                       {:keys [d by]} (get dmg (:id h))
                       hp  (min max-hp (+ (- (:hp h max-hp) (* (or d 0.0) (- 1 armour))) 0.04))
                       h   (assoc h :hp hp :cool (if fired? (+ 8 (rand-int 5)) (dec (:cool h 0))))]
                   (cond
                     (<= hp 0)
                     (let [killer (get by-id by)]
                       (-> s
                           (update :hosts dissoc (:id h))
                           (bury h (str "destroyed by a " (or (:faction killer) "stranger") " robot"))
                           (update-in [:events :wrecks] (fnil conj []) (wreck h))
                           (cond-> (get-in s [:hosts by])
                             (update-in [:hosts by :energy] #(min (:max-energy p 40) (+ (or % 0) 6.0))))))

                     (and (:exit h) (< (dist (:pos h) (gate s (:exit h))) gate-radius))
                     (-> s
                         (update :hosts dissoc (:id h))
                         (update :departures (fnil conj []) h)
                         (bury h (str "left for " (:exit h))))

                     :else (assoc-in s [:hosts (:id h)] h))))
               s acts)
        ;; A robot that took its killer's last shot this step may have been
        ;; written back after the loot: the loot goes to the living only.
        shots  (keep (fn [[_ {:keys [shot]}]] shot) acts)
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
  bits 7-8, lasers working bit 9, under orders bit 10), and what happened since the events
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
                                       (if (:order h) 1024 0))]))
                          (filter :pos hs)))
     :looks  (mapv look robots)
     :shots  (mapv #(mapv q %) (get-in s [:events :shots]))
     :sparks (mapv #(mapv q %) (get-in s [:events :sparks]))
     :wrecks (mapv (fn [[x y hue f]] [(q x) (q y) hue f]) (get-in s [:events :wrecks]))
     :gates  (into {} (for [k (:gates s)] [k (mapv q (gate s k))]))}))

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
                 (some #(when (< (dist (:pos h) (gate s %)) (* 2 gate-radius)) %) (:gates s)))]
      (assoc-in s [:hosts id] (cond-> h gate (assoc :exit gate))))
    s))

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

(defn clear-events [s] (dissoc s :events))

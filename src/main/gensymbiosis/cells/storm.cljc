(ns gensymbiosis.cells.storm
  "Storm: a small ship among the cells, roughly Asteroids with living
  asteroids. The cells are the dish's (gensymbiosis.cells.sim), on a field
  that wraps round at its edges, with no food, births or hunger. They hurt
  the ship while they touch it.

  The ship's bolts are charge. A bolt is soaked up by the cells where it
  lands, shared among the nearest, and a cell can only hold so much: past
  that it goes critical. So a lone cell goes at one bolt and a dense clump
  takes several. A critical cell is `lit`: its attractions turn inside out,
  so it's thrown away from the others, it lights every charged cell it
  comes near, and a moment later it's gone. A well charged clump goes up
  all together, and pieces of it can set off the next.

  What makes it a storm is the weather: a run is a string of spells, each
  setting how the cells treat each other (boulders, swarms, a mist), and
  some doing more (a squall blows, hungry cells smell the ship). Each is
  forecast a few seconds ahead. `call-weather` is the one way weather gets
  in, so whoever calls it, a script today, can be someone else later.

  A game is a map with one mutable part, its :world. `advance` moves it on
  by one step of (:dt cfg) with the pilot's input:
    :turn   -1, 0 or 1, turning at the ship's own rate
    :aim    an angle to turn toward instead (a stick), or nil
    :thrust 0 to 1
    :move   an angle to thrust along, whichever way the ship points (a
            second stick), or nil to thrust the way it points
    :fire?  hold to keep firing
  All its chances come from the world's own random numbers, so a seed and
  the same input give the same game."
  (:require [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.sim :as sim]))

(def cfg
  (merge config/config
         {:sides 1 :wrap true
          :start-per-side 170 :side-cap 420
          ;; no hunger, food or births: only bolts remove cells
          :food-sources 0 :metabolism 0.0 :lonely-cost 0.0 :crowd-cost 0.0
          :divide-at 1.0e9 :cohesion 0.0
          ;; a change of weather takes hold in about a second
          :uptake 1.0
          ;; livelier than the dish
          :force-factor 8.0
          ;; cells smell the ship from this far and come this hard, times
          ;; the spell's own :smell
          :scent-sense 0.4 :scent-pull 4.0

          ;; the ship
          :health 100.0
          :turn-rate 4.6      ;; radians per second
          :thrust 0.75        ;; world units per second per second
          :glide 1.1          ;; seconds for its speed to halve, coasting
          :top-speed 0.42
          :hull 0.02          ;; a cell this close touches it
          :sting 9.0          ;; health per second for each touching cell
          :sting-max 45.0     ;; and the most a crowd can take
          :mire 0.6           ;; how much each touching cell slows it
          :heal-after 4.0     ;; seconds untouched before it mends
          :heal 2.0           ;; health per second
          :grace 2.0          ;; seconds unharmed at the start

          ;; bolts: each uses one charge, and charge comes back steadily, so
          ;; holding the trigger soon slows to a trickle
          :charge 16.0 :recharge 3.0
          :fire-every 0.17
          :bolt-speed 0.85
          :bolt-life 0.5
          :bolt-reach 0.016   ;; a cell this close stops it
          ;; charge: a bolt brings 1, shared by the nearest cells within
          ;; :soak, up to :soak-most of them, and primes all within :soak
          ;; with a little more, so a clump goes up whole
          :soak 0.08 :soak-most 14 :prime 0.06
          :holds 0.48         ;; a cell with this much goes critical
          :leak 7.0           ;; seconds for half a cell's charge to go
          ;; a lit cell
          :spark 0.05         ;; lights cells holding this much charge
          :spark-reach 0.034  ;; and this close
          :fuse 0.05          ;; after this many seconds
          :burn 0.6           ;; and is gone after this many
          :lit-stings 2       ;; as many times as another cell
          :flip -3.0          ;; how it's drawn to every other cell
          :blast-push 0.075   ;; as it's lit it shoves the cells this close
          :blast-force 0.35
          :chain-gap 0.7      ;; seconds without a cell lit that end a chain

          ;; the run
          :run-seconds 150.0
          :warning 4.0        ;; seconds of forecast before a spell
          :spell 15.0         ;; seconds between spells
          :clear 0.2          ;; no cell starts or arrives nearer the ship
          :wind 0.18 :wind-seconds 9.0
          :burst-seconds 1.2
          :cell-points 10 :chain-step 5 :chain-top 10 :finish-points 1000 :health-points 10}))

;; ---------------------------------------------------------------------------
;; Weather

(defn- genome
  "Every type treats its own kind by `own`, the next type round the cycle
  by `nxt` and the one before by `prv`."
  [own nxt prv]
  {:within [[own nxt prv] [prv own nxt] [nxt prv own]] :rival [0.0 0.0 0.0] :drive 0.0})

(def spells
  "Each kind of weather: what it's called, what to expect, how the cells
  treat each other in it, how many cells blow in with it, and anything more
  it does: :wind blows, :burst flings everything apart, and :smell is how
  keenly they come for the ship."
  {:mist    {:label "Mist"     :say "Cells drift apart"
             :genome (genome -0.1 -0.3 -0.3)  :cells 30 :smell 0.1}
   :boulders {:label "Boulders" :say "Cells clump together"
              :genome (genome 0.65 0.35 0.35)  :cells 60 :smell 0.2}
   :swarms  {:label "Swarms"   :say "Clumps start to swim"
             :genome (genome 0.6 0.75 -0.2)   :cells 60 :smell 0.3}
   :squall  {:label "Squall"   :say "Hold on"
             :genome (genome 0.3 0.1 0.1)     :cells 90 :smell 0.2 :wind true}
   :hungry  {:label "Hungry"   :say "They can smell you"
             :genome (genome 0.35 0.35 0.0)   :cells 60 :smell 1.0}
   :burst   {:label "Burst"    :say "Everything flies apart"
             :genome (genome 0.5 0.2 0.2)     :cells 45 :smell 0.3 :burst true}})

(def compass
  "Where wind can come from: name, and the way it blows (y points down)."
  (let [d (/ 1.0 (Math/sqrt 2.0))]
    {:n ["north" [0.0 1.0]]  :ne ["north-east" [(- d) d]]
     :e ["east" [-1.0 0.0]]  :se ["south-east" [(- d) (- d)]]
     :s ["south" [0.0 -1.0]] :sw ["south-west" [d (- d)]]
     :w ["west" [1.0 0.0]]   :nw ["north-west" [d d]]}))

(defn clock [g] (sim/clock (:world g)))

(defn- pick! [world xs] (nth xs (int (* (count xs) (sim/rand! world)))))

(defn call-weather
  "Forecast a spell of `kind`, blowing from `from` (a key of compass, or
  nil for anywhere), to arrive after the warning. It takes the place of
  any spell already forecast, and the script waits its turn after it. Nil if there's no such weather or the run
  isn't on."
  ([cfg g kind] (call-weather cfg g kind nil))
  ([cfg g kind from]
   (when (and (= :playing (:phase g)) (contains? spells kind)
              (or (nil? from) (contains? compass from)))
     (let [at (+ (clock g) (:warning cfg))]
       (assoc g
              :forecast {:kind kind
                         :from (or from (pick! (:world g) (vec (sort (keys compass)))))
                         :at   at}
              :spell-at (+ at (:spell cfg)))))))

(defn- script!
  "The weather a run gets by itself: gentle first, then a shuffle that
  never repeats a spell twice running."
  [world cfg]
  (let [n (int (Math/ceil (/ (:run-seconds cfg) (:spell cfg))))]
    (loop [out [:boulders :swarms :squall]]
      (if (< (count out) n)
        (recur (conj out (pick! world (vec (remove #{(peek out)} [:boulders :burst :hungry :squall :swarms])))))
        out))))

;; ---------------------------------------------------------------------------
;; Starting

(defn- distance
  "The short way round between two points."
  [x1 y1 x2 y2]
  (let [dx (sim/wrap-delta (- x1 x2)) dy (sim/wrap-delta (- y1 y2))]
    (Math/sqrt (+ (* dx dx) (* dy dy)))))

(defn- place!
  "Put cell `i` at the first spot `spot` gives (a fn of no arguments
  returning [x y]) that's clear of the ship, trying a few times and then
  going opposite it."
  [world cfg i sx sy spot]
  (let [{:keys [xs ys]} world
        [x y] (or (->> (repeatedly 12 spot)
                       (some (fn [[x y]] (when (> (distance x y sx sy) (:clear cfg)) [x y]))))
                  [(sim/wrap-pos (+ sx 0.5)) (sim/wrap-pos (+ sy 0.5))])]
    (aset ^doubles xs i (double x))
    (aset ^doubles ys i (double y))
    ;; its slot may have been another cell's
    (aset ^doubles (:charged world) i 0.0)
    (aset ^doubles (:lit world) i 0.0)))

(defn- charging
  "The world with room for what a storm keeps about each cell: the charge
  it holds, and when it was lit (0 if it hasn't been)."
  [world]
  (let [zeros   (fn [] #?(:clj (double-array (:cap world)) :cljs (js/Float64Array. (:cap world))))
        charged (zeros)
        lit     (zeros)]
    (assoc world :charged charged :lit lit :extra [charged lit])))

(defn- arrive!
  "Up to `m` new cells, shared among the types, along the edge the wind
  comes from."
  [world cfg gen m from {sx :x sy :y}]
  (let [[_ [wx wy]] (compass from)]
    (dotimes [t (:per-side cfg)]
      (let [added (sim/add-cells! world cfg [gen] t 0.5 0.5 (quot m (:per-side cfg)) 0.1)
            n     (sim/live-count world)]
        (doseq [i (range (- n added) n)]
          (place! world cfg i sx sy
                  (fn []
                    ;; a strip along the upwind edge (or both, from a corner)
                    (let [along (sim/rand! world)
                          depth (* 0.12 (sim/rand! world))
                          edge  (fn [w] (if (pos? w) depth (- 1.0 depth)))
                          side? (if (zero? wx) false (or (zero? wy) (< (sim/rand! world) 0.5)))]
                      (if side?
                        [(sim/wrap-pos (edge wx)) along]
                        [along (sim/wrap-pos (edge wy))])))))))))

(defn fresh
  "A new game, waiting to start. The same seed gives the same one."
  ([cfg] (fresh cfg (inc (rand-int 2000000000))))
  ([cfg seed]
   (let [gen   (get-in spells [:mist :genome])
         world (charging (sim/make-world cfg [gen] seed))]
     (dotimes [i (sim/live-count world)]
       (place! world cfg i 0.5 0.5 (fn [] [(sim/rand! world) (sim/rand! world)])))
     {:world     world
      :phase     :ready
      :ship      {:x 0.5 :y 0.5 :vx 0.0 :vy 0.0 :heading (* -0.5 Math/PI)}
      :health    (:health cfg)
      :touching  0
      :touched-at 0.0
      :ready-at  0.0
      :charge    (:charge cfg)
      :bolts     []
      :blasts    []
      :score     0
      :burst     0
      ;; cells lit one after another: how many so far, where the last was
      ;; and when
      :chain     {:n 0 :x 0.5 :y 0.5 :at 0.0}
      :best-chain 0
      :weather   {:kind :mist :from :n :since 0.0}
      :forecast  nil
      :script    (script! world cfg)
      :spell-at  6.0})))

(defn start [g] (if (= :ready (:phase g)) (assoc g :phase :playing) g))

;; ---------------------------------------------------------------------------
;; One step

(defn- turn-toward
  "Heading `h` turned toward angle `to` by at most `most`."
  [h to most]
  (let [d (- to h)
        d (- d (* 2.0 Math/PI (Math/floor (/ (+ d Math/PI) (* 2.0 Math/PI)))))]
    (+ h (max (- most) (min most d)))))

(defn- fly
  "The ship moved by the pilot's input. Cells touching it drag on it."
  [{:keys [dt turn-rate thrust glide top-speed mire]} {:keys [ship touching]} input]
  (let [{:keys [x y vx vy heading]} ship
        most    (* turn-rate dt)
        heading (if-let [aim (:aim input)]
                  ;; a stick points where it means, so it turns faster
                  (turn-toward heading aim (* 2.0 most))
                  (+ heading (* most (:turn input 0))))
        along   (or (:move input) heading)
        push    (* dt thrust (max 0.0 (min 1.0 (:thrust input 0.0))))
        keep    (* (Math/pow 0.5 (/ dt glide))
                   (Math/exp (- (* mire dt (min 8 touching)))))
        vx      (+ (* keep vx) (* push (Math/cos along)))
        vy      (+ (* keep vy) (* push (Math/sin along)))
        sp      (Math/sqrt (+ (* vx vx) (* vy vy)))
        k       (if (> sp top-speed) (/ top-speed sp) 1.0)
        vx      (* k vx) vy (* k vy)]
    {:x (sim/wrap-pos (+ x (* dt vx))) :y (sim/wrap-pos (+ y (* dt vy)))
     :vx vx :vy vy :heading heading}))

(defn- shoot [{:keys [fire-every bolt-speed bolt-life hull]} {:keys [ship ready-at charge] :as g} t fire?]
  (if (and fire? (>= t ready-at) (>= charge 1.0))
    (let [{:keys [x y vx vy heading]} ship
          c (Math/cos heading) s (Math/sin heading)]
      (-> g
          (assoc :ready-at (+ t fire-every) :charge (dec charge))
          (update :bolts conj {:x (sim/wrap-pos (+ x (* hull c))) :y (sim/wrap-pos (+ y (* hull s)))
                               :vx (+ (* bolt-speed c) vx) :vy (+ (* bolt-speed s) vy)
                               :until (+ t bolt-life)})))
    g))

(defn- alive? [world i] (pos? (aget ^doubles (:energy world) i)))

(defn- lit? [world i] (pos? (aget ^doubles (:lit world) i)))

(defn- near-cell?
  "Is any live cell that isn't lit within `r` of x, y?"
  [world x y r]
  (let [{:keys [xs ys]} world
        n (sim/live-count world)]
    (loop [i 0]
      (cond (>= i n) false
            (and (< (distance (aget ^doubles xs i) (aget ^doubles ys i) x y) r)
                 (alive? world i) (not (lit? world i))) true
            :else (recur (inc i))))))

(defn- soak!
  "Share a bolt's charge among the cells nearest x, y, and prime the ones
  around them."
  [world {:keys [soak soak-most prime]} x y]
  (let [{:keys [xs ys charged]} world
        near  (into []
                    (keep (fn [i]
                            (let [d (distance (aget ^doubles xs i) (aget ^doubles ys i) x y)]
                              (when (and (< d soak) (alive? world i) (not (lit? world i)))
                                [d i]))))
                    (range (sim/live-count world)))
        in    (take soak-most (sort near))
        add!  (fn [i q] (aset ^doubles charged i (+ (aget ^doubles charged i) (double q))))]
    (doseq [[_ i] near] (add! i prime))
    (doseq [[_ i] in] (add! i (/ 1.0 (count in))))))

(defn- shove!
  "Push the cells round x, y away from it."
  [world {:keys [blast-push blast-force]} x y]
  (let [{:keys [xs ys vxs vys]} world]
    (dotimes [i (sim/live-count world)]
      (let [dx (sim/wrap-delta (- (aget ^doubles xs i) x))
            dy (sim/wrap-delta (- (aget ^doubles ys i) y))
            d  (Math/sqrt (+ (* dx dx) (* dy dy)))]
        (when (< 1e-6 d blast-push)
          (let [p (/ (* blast-force (- 1.0 (/ d blast-push))) d)]
            (aset ^doubles vxs i (+ (aget ^doubles vxs i) (* p dx)))
            (aset ^doubles vys i (+ (aget ^doubles vys i) (* p dy)))))))))

(defn- light!
  "Cell `i` goes critical: every attraction it has turns to repulsion."
  [world {:keys [flip] :as cfg} i t]
  (let [{:keys [k xs ys genes lit]} world]
    (aset ^doubles lit i (double t))
    (dotimes [c k] (aset ^doubles genes (+ (* k i) c) (double flip)))
    (shove! world cfg (aget ^doubles xs i) (aget ^doubles ys i))))

(defn chain-worth
  "What the `n`th cell of a chain scores: more every few cells, up to a top."
  [{:keys [cell-points chain-step chain-top]} n]
  (* cell-points (min chain-top (inc (quot (dec n) chain-step)))))

(defn- burn
  "One step of the charge: it leaks, cells holding too much are lit, lit
  ones light the charged cells near them, and burnt ones are gone. (They're
  out of energy; the next step clears them away.)"
  [{:keys [dt leak holds spark spark-reach fuse burn chain-gap] :as cfg} {:keys [world] :as g} t]
  (let [{:keys [xs ys charged lit energy]} world
        n    (sim/live-count world)
        keep (Math/pow 0.5 (/ dt leak))
        ;; the lit cells that are ready to light others
        hot  (filterv #(and (lit? world %) (alive? world %) (>= (- t (aget ^doubles lit %)) fuse)) (range n))
        lights? (fn [i]
                  (let [q (aget ^doubles charged i)]
                    (or (>= q holds)
                        (and (>= q spark)
                             (let [x (aget ^doubles xs i) y (aget ^doubles ys i)]
                               (some #(< (distance (aget ^doubles xs %) (aget ^doubles ys %) x y) spark-reach)
                                     hot))))))]
    (doseq [i hot]
      (when (>= (- t (aget ^doubles lit i)) burn) (aset ^doubles energy i -1.0)))
    (loop [i 0 g g]
      (if (< i n)
        (cond
          (or (lit? world i) (not (alive? world i))) (recur (inc i) g)
          (lights? i)
          (let [{was :n at :at} (:chain g)
                m (if (and (pos? was) (< (- t at) chain-gap)) (inc was) 1)
                x (aget ^doubles xs i) y (aget ^doubles ys i)]
            (light! world cfg i t)
            (recur (inc i)
                   (-> g
                       (assoc :chain {:n m :x x :y y :at t})
                       (update :best-chain max m)
                       (update :burst inc)
                       (update :score + (chain-worth cfg m))
                       (update :blasts conj {:x x :y y :at t :kind :lit}))))
          :else (do (aset ^doubles charged i (* keep (aget ^doubles charged i)))
                    (recur (inc i) g)))
        g))))

(defn- move-bolts [{:keys [dt bolt-reach] :as cfg} {:keys [world bolts] :as g} t]
  (reduce
   (fn [g {:keys [x y vx vy until] :as b}]
     (let [x (sim/wrap-pos (+ x (* dt vx))) y (sim/wrap-pos (+ y (* dt vy)))]
       (cond
         (near-cell? world x y bolt-reach)
         (do (soak! world cfg x y)
             (update g :blasts conj {:x x :y y :at t :kind :soak}))
         (< t until) (update g :bolts conj (assoc b :x x :y y))
         :else       g)))
   (assoc g :bolts [])
   bolts))

(defn- count-touching
  "How many cells touch the ship, a lit one counting for more."
  [world {:keys [hull lit-stings]} {:keys [x y]}]
  (let [{:keys [xs ys]} world]
    (loop [i 0 c 0]
      (if (< i (sim/live-count world))
        (recur (inc i)
               (if (and (< (distance (aget ^doubles xs i) (aget ^doubles ys i) x y) hull)
                        (alive? world i))
                 (+ c (if (lit? world i) lit-stings 1)) c))
        c))))

(defn- suffer
  "Health lost to the cells touching the ship, or mended after a while
  without any."
  [{:keys [dt sting sting-max heal heal-after health grace] :as cfg} g t]
  (let [c (count-touching (:world g) cfg (:ship g))
        g (cond-> (assoc g :touching c) (pos? c) (assoc :touched-at t))]
    (cond
      (< t grace) g
      (pos? c)    (update g :health #(max 0.0 (- % (* dt (min sting-max (* c sting))))))
      (> (- t (:touched-at g)) heal-after) (update g :health #(min health (+ % (* dt heal))))
      :else       g)))

(defn- blow!
  "Wind on every cell, strongest in the middle of the squall."
  [world {:keys [dt wind wind-seconds friction-half-life]} {:keys [from since]} t]
  (let [age (- t since)]
    (when (< age wind-seconds)
      (let [[_ [wx wy]] (compass from)
            ;; enough push each step to hold the wind's speed against friction
            f (Math/pow 0.5 (/ dt friction-half-life))
            p (* wind (Math/sin (* Math/PI (/ age wind-seconds))) (/ (- 1.0 f) f))
            {:keys [vxs vys]} world]
        (dotimes [i (sim/live-count world)]
          (aset ^doubles vxs i (+ (aget ^doubles vxs i) (* p wx)))
          (aset ^doubles vys i (+ (aget ^doubles vys i) (* p wy))))))))

(defn- turn-weather
  "Call the script's next spell when it's due, and bring in the forecast
  one when its time comes."
  [cfg g t]
  (let [g (if (and (nil? (:forecast g)) (seq (:script g)) (>= t (- (:spell-at g) (:warning cfg))))
            (-> (call-weather cfg g (first (:script g)))
                (update :script rest))
            g)
        {:keys [kind from at]} (:forecast g)]
    (if (and at (>= t at))
      (let [{:keys [genome cells]} (spells kind)]
        (arrive! (:world g) cfg genome cells from (:ship g))
        (assoc g :weather {:kind kind :from from :since t} :forecast nil))
      g)))

(defn- finish [cfg g t]
  (cond
    (<= (:health g) 0.0)
    (assoc g :phase :over :won? false)
    (>= t (:run-seconds cfg))
    (-> g
        (assoc :phase :over :won? true)
        (update :score + (:finish-points cfg)
                (Math/round (* (:health-points cfg) (double (:health g))))))
    :else g))

(defn advance
  "The game one step on. Before the start and after the end the cells go on
  living, but nothing else moves."
  [cfg g input]
  (let [{:keys [world weather ship]} g
        {:keys [genome smell burst wind]} (spells (:kind weather))
        t0       (clock g)
        playing? (= :playing (:phase g))
        flung?   (and burst (< (- t0 (:since weather)) (:burst-seconds cfg)))]
    (when (and wind playing?) (blow! world cfg weather t0))
    (sim/step! world (cond-> cfg flung? (assoc :invert true)) [genome]
               (when playing? [[(:x ship) (:y ship) smell]]))
    ;; the clock only counts the run
    (if-not playing?
      (do (aset ^doubles (:clock world) 0 (double t0)) g)
      (let [t (clock g)
            g (assoc g :ship (fly cfg g input)
                     :blasts (filterv #(< (- t (:at %)) 0.5) (:blasts g)))
            g (update g :charge #(min (:charge cfg) (+ % (* (:dt cfg) (:recharge cfg)))))
            g (shoot cfg g t (:fire? input))
            g (move-bolts cfg g t)
            g (burn cfg g t)
            g (suffer cfg g t)
            g (turn-weather cfg g t)]
        (finish cfg g t)))))

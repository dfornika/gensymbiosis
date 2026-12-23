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
  comes near, and a moment later it's gone. Nothing thrown out by a blast
  hurts the ship. A well charged clump goes up
  all together, and pieces of it can set off the next.

  Now and then a dense clump wakes and becomes a hunter: one creature, made
  of its cells. It stalks the ship, gathering loose cells as it goes. Once
  near it coils, holding still, then lunges in a straight line, which a
  ship that saw it coil can step out of, and lies spent a moment. Setting it off is the way to be
  rid of it. `wake-hunter` is the way they get in.

  What makes it a storm is the weather: a run is a string of spells, each
  setting how the cells treat each other (boulders, swarms, a mist), and
  some doing more (a squall blows, hungry cells smell the ship). Each is
  forecast a few seconds ahead. `call-weather` is the one way weather gets
  in, whoever calls it: the run's own script, or someone steering the storm
  from outside.

  `command` is how they do that (gensymbiosis.cells.storm-link brings an
  agent's orders to the page): weather, waking a clump, a lure for loose
  cells, and what each hunter should do. The pilot's warnings hold whoever
  gives the orders: weather is forecast, and a hunter coils before it
  lunges. Left alone, the script and the hunters carry on by themselves.

  A game is a map with one mutable part, its :world. `advance` moves it on
  by one step of (:dt cfg) with the pilot's input:
    :turn   -1, 0 or 1, turning at the ship's own rate
    :aim    an angle to turn toward instead (a stick), or nil
    :thrust 0 to 1
    :move   an angle to thrust along, whichever way the ship points (a
            second stick), or nil to thrust the way it points
    :fire?  hold to keep firing
    :bolt   the kind of bolt to load, :amber or :blue (or, in a storm of
            four colours, either of the two carried), :match for whichever of
            the two suits the cell a bolt fired now would hit, or nil to keep
            to the one loaded. It only matters in stages.

  `in-stages` makes the other kind of game: three short stages, whose cells
  have amber or blue coats, each open to its own bolt, and breed from whatever the
  pilot leaves alive (gensymbiosis.cells.strains), with a power-up to choose
  between stages (`next-stage`).
  `in-colours` makes a third: stages again, but of creatures in four colours
  (gensymbiosis.cells.creatures). Before each the pilot picks two of the four
  bolts to carry (`load-up`) while the creatures grow.
  All its chances come from the world's own random numbers, so a seed and
  the same input give the same game."
  (:require [clojure.string :as str]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.creatures :as creatures]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.strains :as strains]))

(def cfg
  (merge config/config strains/cfg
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
          :sting-max 22.0     ;; and the most a crowd can take: time to fight out
          :mire 0.6           ;; how much each touching cell slows it
          :mire-most 3        ;; up to this many, so a crowd can't hold it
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
          :match-near 0.05    ;; a bolt that would miss matches a cell this near its way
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
          :flip -3.0          ;; how it's drawn to every other cell
          :blast-push 0.075   ;; as it's lit it shoves the cells this close
          :blast-force 0.35
          :dazed 1.5          ;; and can't sting for this long
          :chain-gap 0.7      ;; seconds without a cell lit that end a chain

          ;; hunters
          :hunter-first 15.0  ;; seconds before the first can wake
          :hunter-rest 5.0    ;; and between one waking or falling and the next
          :hunters-by [[0.0 1] [45.0 2] [90.0 3] [120.0 4]] ;; how many at once, from when
          :hunter-crowd 12    ;; neighbours a cell needs for its clump to wake
          :hunter-size 26     ;; most cells it wakes with
          :hunter-most 45     ;; and grows to
          :hunter-least 6     ;; fewer than this and it's no more
          :hunter-clear 0.28  ;; none wakes nearer the ship
          :hunter-reach 0.06  ;; it takes in loose cells this near its middle
          :hunter-stray 0.16  ;; and loses its own beyond this
          :hunter-hold 2.0    ;; how fast strays are drawn back, per second
          :wake 2.2           ;; seconds from its core lighting up to moving
          :stalk 0.12         ;; its speed
          :quicken 0.33       ;; and how much faster it is by the end of the run
          :stalk-least 1.3    ;; seconds between lunges, at least
          :lunge-from 0.3     ;; it coils once this near the ship
          :coil 0.85          ;; seconds
          :lunge 0.7 :lunge-speed 0.46 ;; just about reaching where it coiled from
          :spent 1.3          ;; seconds it lies still after a lunge
          :hunter-points 500
          :side-reach 0.28    ;; one of two sides takes the other colour from this near
          :side-least 6       ;; if there are this many
          ;; what one told to can do
          :sneak 0.16         ;; its speed flanking or falling back
          :flank 0.22         ;; it goes round to this far from the ship
          :flank-seconds 8.0  ;; and gives up trying after this long

          ;; orders from outside
          :called-first 8.0   ;; seconds before a clump can be woken
          :called-rest 4.0    ;; and between one and the next
          :called-extra 1     ;; hunters more than would come by themselves
          :called-near 0.2    ;; how near the asked spot a clump must be
          :weather-rest 5.0   ;; seconds a spell lasts before another's called
          ;; the echo: loose cells in the shape of the ship
          :echo-first 10.0    ;; seconds before there can be one
          :echo-rest 15.0     ;; and between one going and the next
          :echo-slots 36      ;; cells in it
          :echo-size 0.11
          :echo-off 0.42      ;; how far from the ship it keeps
          :echo-forms 2.5     ;; seconds it takes to form
          :echo-lasts 26.0
          :echo-still 0.07    ;; a ship slower than this is standing still
          :echo-creep 0.13    ;; and it comes this fast
          :echo-shy 0.12      ;; and goes back this fast once the ship moves
          :echo-holds 0.8     ;; seconds from reaching the ship to breaking up
          :echo-sting 1       ;; all its cells together sting like this many
          :echo-clear 0.22    ;; as it breaks up it throws clear all this near
          :echo-throw 2.4     ;; this hard
          :echo-dazes 2.5     ;; and they can't sting for this long
          :echo-least 14      ;; fewer cells than this and it falls apart
          :echo-points 1000
          :lure-seconds 8.0
          :lure-pull 1.5

          ;; the run
          :run-seconds 150.0
          :warning 4.0        ;; seconds of forecast before a spell
          :spell 15.0         ;; seconds between spells
          :swell 1.0          ;; a spell at the end brings this much more again
          ;; a storm in stages
          :stage-heal 40.0    ;; hull mended between stages
          :census-every 3.0   ;; seconds between counts of the strains
          :bank-least 6       ;; with fewer cells than this left, the ones before them breed
          :sparse 70          ;; with fewer cells than this about,
          :trickle 12         ;; so many more drift in
          :trickle-every 1.5  ;; this often, in seconds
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
  keenly they come for the ship. The creatures only come in a storm of
  four colours, and nothing else does there."
  (merge creatures/spells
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
                    :genome (genome 0.5 0.2 0.2)     :cells 45 :smell 0.3 :burst true}}))

(defn blows?
  "Whether game `g` can have weather of `kind`."
  [g kind]
  (and (contains? spells kind) (= (boolean (:hues? g)) (boolean (:hues? (spells kind))))))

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
   (when (and (= :playing (:phase g)) (blows? g kind)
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
    (aset ^doubles (:pack world) i 0.0)
    (aset ^doubles (:charged world) i 0.0)
    (aset ^doubles (:lit world) i 0.0)
    (aset ^doubles (:dazed world) i 0.0)
    (aset ^doubles (:coat world) i 0.0)
    (aset ^doubles (:strain world) i 0.0)
    (aset ^doubles (:born world) i (double (sim/clock world)))))

(defn- charging
  "The world with room for what a storm keeps about each cell: the charge
  it holds, when it was lit (0 if it hasn't been), the id of the hunter
  it's part of (0 if none), until when a blast has it dazed, and its coat
  and strain (gensymbiosis.cells.strains; both 0 but for a storm in
  stages), and when it arrived."
  [world]
  (let [zeros   (fn [] #?(:clj (double-array (:cap world)) :cljs (js/Float64Array. (:cap world))))
        charged (zeros)
        lit     (zeros)
        pack    (zeros)
        dazed   (zeros)
        coat    (zeros)
        strain  (zeros)
        born    (zeros)]
    (assoc world :charged charged :lit lit :pack pack :dazed dazed :coat coat :strain strain :born born
           :extra [charged lit pack dazed coat strain born])))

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
   (let [kind  (:starts cfg :mist)
         gen   (get-in spells [kind :genome])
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
      :loaded    :amber       ;; the kind of bolt that's fired
      :shots     {}           ;; how many of each kind have been
      :bolts     []
      :blasts    []
      :score     0
      :burst     0
      ;; cells lit one after another: how many so far, where the last was
      ;; and when
      :chain     {:n 0 :x 0.5 :y 0.5 :at 0.0}
      :best-chain 0
      ;; each {:id :x :y :n :mood :since :dir}, its middle, how many cells
      ;; it has, and :waking, :stalk, :coil, :lunge or :spent
      :hunters   []
      :hunter-id 0
      :hunter-at (:hunter-first cfg)
      :called-at nil          ;; when a clump was last woken by order
      :lure      nil          ;; {:x :y :until}, drawing loose cells
      ;; {:dx :dy} from the ship to its echo, with its :heading, how many
      ;; cells it has (:n), when it began (:since) and :caught the ship
      :echo      nil
      :echo-at   0.0          ;; when there may next be one
      :trickle-at 0.0         ;; when more cells may next drift in
      :downed    0
      :weather   {:kind kind :from :n :since 0.0}
      :forecast  nil
      :script    (script! world cfg)
      :spell-at  6.0})))

(defn start
  "Begin a waiting game: a storm of four colours by choosing bolts."
  [g]
  (if (= :ready (:phase g)) (assoc g :phase (if (:hues? g) :loading :playing)) g))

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
  [{:keys [dt turn-rate thrust glide top-speed mire mire-most]} {:keys [ship touching]} input]
  (let [{:keys [x y vx vy heading]} ship
        most    (* turn-rate dt)
        heading (if-let [aim (:aim input)]
                  ;; a stick points where it means, so it turns faster
                  (turn-toward heading aim (* 2.0 most))
                  (+ heading (* most (:turn input 0))))
        along   (or (:move input) heading)
        push    (* dt thrust (max 0.0 (min 1.0 (:thrust input 0.0))))
        keep    (* (Math/pow 0.5 (/ dt glide))
                   (Math/exp (- (* mire dt (min mire-most touching)))))
        vx      (+ (* keep vx) (* push (Math/cos along)))
        vy      (+ (* keep vy) (* push (Math/sin along)))
        sp      (Math/sqrt (+ (* vx vx) (* vy vy)))
        k       (if (> sp top-speed) (/ top-speed sp) 1.0)
        vx      (* k vx) vy (* k vy)]
    {:x (sim/wrap-pos (+ x (* dt vx))) :y (sim/wrap-pos (+ y (* dt vy)))
     :vx vx :vy vy :heading heading}))

(defn strength
  "How strong a bolt fired now would be: 1, unless the meter counts
  (:strength cfg)."
  [{:keys [charge] [least most] :strength} g]
  (if least
    (+ least (* (- most least) (/ (min charge (:charge g)) charge)))
    1.0))

(defn brewed
  "How far along a power shot is, 0 to 1. It starts once the meter has been
  full for a while, and any shot uses it up."
  [{:keys [brew brew-after]} {:keys [full-since] :as g}]
  (if (and brew full-since)
    (max 0.0 (min 1.0 (/ (- (clock g) full-since brew-after) brew)))
    0.0))

(defn- refill
  "The bolt meter a step on."
  [{:keys [dt recharge] most :charge} g t]
  (let [charge (min most (+ (:charge g) (* dt recharge)))]
    (assoc g :charge charge :full-since (when (>= charge most) (or (:full-since g) t)))))

(defn- shoot [{:keys [fire-every bolt-speed bolt-life hull power-shot power-speed power-life recoil] :as cfg} {:keys [ship ready-at charge] :as g} t fire?]
  (if (and fire? (>= t ready-at) (>= charge 1.0))
    (let [{:keys [x y vx vy heading]} ship
          power? (= 1.0 (brewed cfg g))
          c (Math/cos heading) s (Math/sin heading)
          speed (if power? power-speed bolt-speed)]
      (-> g
          (assoc :ready-at (+ t fire-every) :charge (dec charge) :full-since nil)
          (update-in [:shots (:loaded g)] (fnil inc 0))
          (cond-> power? (-> (update :power-shots (fnil inc 0))
                             (update-in [:ship :vx] - (* recoil c))
                             (update-in [:ship :vy] - (* recoil s))))
          (update :bolts conj {:kind (:loaded g) :power? power?
                               :strength (if power? power-shot (strength cfg g))
                               :x (sim/wrap-pos (+ x (* hull c))) :y (sim/wrap-pos (+ y (* hull s)))
                               :vx (+ (* speed c) vx) :vy (+ (* speed s) vy)
                               :until (+ t (if power? power-life bolt-life))})))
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
  "Share the charge of a bolt of `kind` among the cells nearest x, y, and
  prime the ones around them. A coat keeps some of it out: returns the
  share that got in. A stronger bolt brings more, and a power shot shares
  it among more cells."
  [world {:keys [soak soak-most prime power-soak power-most] :as cfg} x y {:keys [kind strength power?]}]
  (let [soak      (if power? power-soak soak)
        soak-most (if power? power-most soak-most)
        {:keys [xs ys charged coat types]} world
        near  (into []
                    (keep (fn [i]
                            (let [d (distance (aget ^doubles xs i) (aget ^doubles ys i) x y)]
                              (when (and (< d soak) (alive? world i) (not (lit? world i)))
                                [d i]))))
                    (range (sim/live-count world)))
        in    (take soak-most (sort near))
        ;; in four colours the cell that's hit speaks for the ones round it:
        ;; a splash always takes in a few parts, and the pilot aims at one
        hit   (when (and (:hues? cfg) (seq in))
                (creatures/lets-in cfg (aget ^ints types (peek (first in))) kind))
        lets  (if hit
                #(* (double hit) (double (creatures/takes cfg (aget ^ints types %) kind)))
                #(strains/lets-in cfg (aget ^doubles coat %) kind))
        add!  (fn [i q] (aset ^doubles charged i (+ (aget ^doubles charged i) (* (double q) (double strength) (double (lets i))))))]
    (doseq [[_ i] near] (add! i (if power? (/ prime strength) prime)))
    (doseq [[_ i] in] (add! i (/ 1.0 (count in))))
    (cond hit      hit
          (seq in) (/ (reduce + (map (comp lets peek) in)) (count in))
          :else    1.0)))

(defn- in-the-way
  "The cell a bolt fired now would hit, going by where the cells are heading,
  or else the one it would pass closest to, if that's near. Nil if there's
  nothing to shoot at that way."
  [{:keys [dt hull bolt-speed bolt-life bolt-reach power-speed power-life match-near] :as cfg} {:keys [world ship] :as g}]
  (let [{:keys [x y vx vy heading]} ship
        {:keys [xs ys vxs vys]} world
        power? (= 1.0 (brewed cfg g))
        speed  (if power? power-speed bolt-speed)
        c (Math/cos heading) s (Math/sin heading)
        bx (+ x (* hull c)) by (+ y (* hull s))
        ux (+ (* speed c) vx) uy (+ (* speed s) vy)
        parts  (if power? 2 1)
        part   (/ dt parts)
        steps  (int (/ (if power? power-life bolt-life) part))
        cells  (into [] (comp (filter #(and (alive? world %) (not (lit? world %))))
                              (map (fn [i] [i (aget ^doubles xs i) (aget ^doubles ys i) (aget ^doubles vxs i) (aget ^doubles vys i)])))
                     (range (sim/live-count world)))]
    (loop [k 1 best nil least match-near]
      (if (> k steps)
        best
        (let [t  (* k part)
              px (+ bx (* t ux)) py (+ by (* t uy))
              [i d] (reduce (fn [[_ d :as was] [i cx cy cvx cvy]]
                              (let [e (distance (+ cx (* t cvx)) (+ cy (* t cvy)) px py)]
                                (if (< e d) [i e] was)))
                            [best least] cells)]
          (if (< d bolt-reach) i (recur (inc k) i d)))))))

(defn- match-bolt
  "Load whichever of the two bolts carried lets more into the cell that's in
  the way, or, if it's neither's, into the cells round it. It stays as it
  was if there's nothing between them."
  [{:keys [soak] :as cfg} {:keys [world carry loaded] :as g}]
  (if-let [i (in-the-way cfg g)]
    (let [{:keys [xs ys types coat]} world
          x (aget ^doubles xs i) y (aget ^doubles ys i)
          lets (fn [i kind]
                 (if (:hues? g)
                   (creatures/lets-in cfg (aget ^ints types i) kind)
                   (strains/lets-in cfg (aget ^doubles coat i) kind)))
          round (delay (filterv #(and (alive? world %) (< (distance (aget ^doubles xs %) (aget ^doubles ys %) x y) soak))
                                (range (sim/live-count world))))
          [a b] (or carry [:amber :blue])
          pick  (fn [by] (let [p (double (by a)) q (double (by b))] (cond (> p q) a (> q p) b)))]
      (assoc g :loaded (or (pick #(lets i %))
                           (pick (fn [kind] (reduce + (map #(lets % kind) @round))))
                           loaded)))
    g))

(defn- load-bolt
  "The bolt asked for, loaded. One that's to match is chosen as each shot
  goes, and a few times a second between them, so the pilot can see it."
  [cfg {:keys [ready-at charge matched-at] :as g} t {:keys [bolt fire?]}]
  (cond
    (nil? bolt)       g
    (not= :match bolt) (assoc g :loaded bolt)
    (not (:stage g))  g
    (or (and fire? (>= t ready-at) (>= charge 1.0))
        (>= (- t (or matched-at -1.0)) 0.1))
    (assoc (match-bolt cfg g) :matched-at t)
    :else g))

(defn- shove!
  "Push the cells round x, y away from it, dazed: what a blast throws at
  the ship doesn't hurt it."
  [world {:keys [blast-push blast-force dazed]} x y t]
  (let [{:keys [xs ys vxs vys] until :dazed} world]
    (dotimes [i (sim/live-count world)]
      (let [dx (sim/wrap-delta (- (aget ^doubles xs i) x))
            dy (sim/wrap-delta (- (aget ^doubles ys i) y))
            d  (Math/sqrt (+ (* dx dx) (* dy dy)))]
        (when (< 1e-6 d blast-push)
          (aset ^doubles until i (double (+ t dazed)))
          (let [p (/ (* blast-force (- 1.0 (/ d blast-push))) d)]
            (aset ^doubles vxs i (+ (aget ^doubles vxs i) (* p dx)))
            (aset ^doubles vys i (+ (aget ^doubles vys i) (* p dy)))))))))

(defn- light!
  "Cell `i` goes critical: every attraction it has turns to repulsion."
  [world {:keys [flip] :as cfg} i t]
  (let [{:keys [k xs ys genes lit]} world]
    (aset ^doubles lit i (double t))
    (dotimes [c k] (aset ^doubles genes (+ (* k i) c) (double flip)))
    (shove! world cfg (aget ^doubles xs i) (aget ^doubles ys i) t)))

(defn chain-worth
  "What the `n`th cell of a chain scores: more every few cells, up to a top."
  [{:keys [cell-points chain-step chain-top]} n]
  (* cell-points (min chain-top (inc (quot (dec n) chain-step)))))

(defn- scorch!
  "Cell `i` burns out: the cells it has flown near take some charge from it,
  more the nearer. A few do nothing much, but a big blast can set off the
  next clump, and that one the next."
  [world {:keys [scorch scorch-reach]} i]
  (let [{:keys [xs ys charged]} world
        x (aget ^doubles xs i) y (aget ^doubles ys i)]
    (dotimes [j (sim/live-count world)]
      (when (and (alive? world j) (not (lit? world j)))
        (let [d (distance (aget ^doubles xs j) (aget ^doubles ys j) x y)]
          (when (< d scorch-reach)
            (aset ^doubles charged j (+ (aget ^doubles charged j) (* scorch (- 1.0 (/ d scorch-reach)))))))))))

(defn- burn
  "One step of the charge: it leaks, cells holding too much are lit, lit
  ones light the charged cells near them, and burnt ones are gone. (They're
  out of energy; the next step clears them away.)"
  [{:keys [dt leak holds spark spark-reach fuse burn chain-gap scorch] :as cfg} {:keys [world] :as g} t]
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
      (when (>= (- t (aget ^doubles lit i)) burn)
        (when scorch (scorch! world cfg i))
        (aset ^doubles energy i -1.0)))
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

(defn- hit
  "Bolt `b` reaches a cell at x, y. What a power shot sets off is its own
  doing until another bolt hits something."
  [cfg {:keys [world] :as g} {:keys [vx vy kind power?] :as b} x y t]
  (let [in (soak! world cfg x y b)]
    (-> g
        (assoc :sniped (when power? (:burst g)))
        (update :blasts conj {:x x :y y :at t :kind :soak :bolt kind :power? power? :in in :vx vx :vy vy}))))

(defn- settle-chain
  "Once a chain has died out (or the stage has ended), pay what it's worth
  beyond its cells, if it was a long one or a single power shot's."
  [{:keys [chain-gap chain-least chain-bonus shot-least shot-bonus run-seconds]} {:keys [chain sniped burst] :as g} t]
  (let [{:keys [n at x y paid?]} chain]
    (if (or (nil? chain-least) paid? (zero? n) (and (<= (- t at) chain-gap) (< t run-seconds)))
      g
      (let [;; all of its cells, and none lit before the shot
            shot?  (and sniped (>= n shot-least) (>= (- burst sniped) n))
            long?  (>= n chain-least)
            points (+ (if long? (* n chain-bonus) 0) (if shot? (* n shot-bonus) 0))]
        (cond-> (assoc-in g [:chain :paid?] true)
          shot? (update :one-shots (fnil inc 0))
          long? (update :reactions (fnil inc 0))
          (pos? points) (-> (update :score + points)
                            (assoc :bonus {:kind (if shot? :shot :chain) :cells n :points points :x x :y y :at t})))))))

(defn- move-bolts [{:keys [dt bolt-reach] :as cfg} {:keys [world bolts] :as g} t]
  (reduce
   (fn [g {:keys [x y vx vy until power?] :as b}]
     ;; a power shot is fast enough to jump over a cell in one step, so it
     ;; goes in short ones
     (let [parts (if power? (int (Math/ceil (/ (* dt (Math/sqrt (+ (* vx vx) (* vy vy)))) bolt-reach))) 1)
           part  (/ dt parts)]
       (loop [k 1]
         (let [x (sim/wrap-pos (+ x (* k part vx))) y (sim/wrap-pos (+ y (* k part vy)))]
           (cond
             (near-cell? world x y bolt-reach) (hit cfg g b x y t)
             (< k parts) (recur (inc k))
             (< t until) (update g :bolts conj (assoc b :x x :y y))
             :else       g)))))
   (assoc g :bolts [])
   bolts))

(defn- count-touching
  "How many cells touch the ship that can hurt it: not lit ones, nor any
  dazed by a blast, and the echo's only count for a few."
  [world {:keys [hull echo-sting]} {:keys [x y]} t]
  (let [{:keys [xs ys dazed pack]} world]
    (loop [i 0 c 0 e 0]
      (cond
        (>= i (sim/live-count world)) (+ c (min e echo-sting))
        (and (< (distance (aget ^doubles xs i) (aget ^doubles ys i) x y) hull)
             (alive? world i) (not (lit? world i)) (<= (aget ^doubles dazed i) t))
        (if (neg? (aget ^doubles pack i)) (recur (inc i) c (inc e)) (recur (inc i) (inc c) e))
        :else (recur (inc i) c e)))))

(defn- suffer
  "Health lost to the cells touching the ship, or mended after a while
  without any."
  [{:keys [dt sting sting-max heal heal-after health grace] :as cfg} g t]
  (let [c (count-touching (:world g) cfg (:ship g) t)
        g (cond-> (assoc g :touching c) (pos? c) (assoc :touched-at t))]
    (cond
      (< t grace) g
      (pos? c)    (update g :health #(max 0.0 (- % (* dt (min sting-max (* c sting))))))
      (> (- t (:touched-at g)) heal-after) (update g :health #(min health (+ % (* dt heal))))
      :else       g)))

;; ---------------------------------------------------------------------------
;; Hunters

(defn- loose? [world i]
  (and (alive? world i) (not (lit? world i)) (zero? (aget ^doubles (:pack world) i))))

(defn- other-half
  "For a hunter of two sides: up to `m` loose cells of the other colour from
  those in `in` (numbers of cells), the nearest to x, y. Nil if there are
  hardly any near, or these are mostly bare."
  [world {:keys [side-reach side-least]} in m x y]
  (let [{:keys [xs ys types]} world
        looks (frequencies (map #(aget ^ints types %) in))
        mine  (key (apply max-key val looks))]
    (when (not= 1 mine)
      (let [near (->> (range (sim/live-count world))
                      (keep (fn [i]
                              (let [d (distance (aget ^doubles xs i) (aget ^doubles ys i) x y)]
                                (when (and (< d side-reach) (loose? world i) (= (- 2 mine) (aget ^ints types i))) [d i]))))
                      sort (take m) (mapv peek))]
        (when (>= (count near) side-least) near)))))

(defn wake-hunter
  "The densest clump well away from the ship becomes a hunter, waking: the
  densest near [x y], if that's given. Nil if there's no clump dense
  enough or the run isn't on. In a storm in stages every other one is of
  two sides, amber and blue, if there are cells of the other colour near."
  ([cfg g] (wake-hunter cfg g nil))
  ([cfg {:keys [world ship] :as g} [near-x near-y]]
   (let [{:keys [xs ys nbrs pack]} world
         {:keys [hunter-crowd hunter-size hunter-clear r-max]} cfg
         seed (reduce (fn [best i]
                        (if (and (loose? world i)
                                 (>= (aget ^ints nbrs i) (if best (inc (aget ^ints nbrs best)) hunter-crowd))
                                 (> (distance (aget ^doubles xs i) (aget ^doubles ys i) (:x ship) (:y ship))
                                    hunter-clear)
                                 (or (nil? near-x)
                                     (< (distance (aget ^doubles xs i) (aget ^doubles ys i) near-x near-y)
                                        (:called-near cfg))))
                          i best))
                      nil (range (sim/live-count world)))]
     (when (and seed (= :playing (:phase g)))
       (let [x  (aget ^doubles xs seed) y (aget ^doubles ys seed)
             id (inc (:hunter-id g))
             in (->> (range (sim/live-count world))
                     (keep (fn [i] (let [d (distance (aget ^doubles xs i) (aget ^doubles ys i) x y)]
                                     (when (and (< d r-max) (loose? world i)) [d i]))))
                     sort
                     (mapv peek))
             half (quot hunter-size 2)
             other (when (and (:stage g) (not (:hues? g)) (even? id)) (other-half world cfg (take half in) half x y))
             in   (concat (take (if other half hunter-size) in) other)]
         (doseq [i in] (aset ^doubles pack i (double id)))
         (-> g
             (assoc :hunter-id id)
             (update :hunters conj {:id id :x x :y y :n (count in) :mood :waking
                                    :since (clock g) :dir [0.0 0.0]})))))))

(defn- toward
  "The unit vector the short way from x, y to the ship (or anything with an
  :x and :y), and how far it is."
  [{:keys [x y]} ship]
  (let [dx (sim/wrap-delta (- (:x ship) x)) dy (sim/wrap-delta (- (:y ship) y))
        d  (max 1e-6 (Math/sqrt (+ (* dx dx) (* dy dy))))]
    [[(/ dx d) (/ dy d)] d]))

(defn- drive!
  "Move each hunter's cells as one: along its way at the speed of its mood,
  and drawn in to its middle, hard while it coils."
  [world {:keys [dt friction-half-life stalk sneak quicken run-seconds lunge-speed hunter-hold]} hunters t]
  (let [{:keys [xs ys vxs vys pack]} world
        f    (Math/pow 0.5 (/ dt friction-half-life))
        ;; enough push each step to hold a speed against friction
        push (/ (- 1.0 f) f)
        pace (inc (* quicken (/ t run-seconds)))]
    (doseq [{:keys [id x y mood dir order]} hunters]
      (let [speed (case mood :stalk (* pace (if (#{:flank :retreat} (:how order)) sneak stalk)) :lunge lunge-speed 0.0)
            hold  (if (= :coil mood) (* 3.0 hunter-hold) hunter-hold)
            wx    (* speed (first dir)) wy (* speed (second dir))]
        (dotimes [i (sim/live-count world)]
          (when (and (== id (aget ^doubles pack i)) (not (lit? world i)))
            (let [dx (sim/wrap-delta (- x (aget ^doubles xs i)))
                  dy (sim/wrap-delta (- y (aget ^doubles ys i)))]
              (aset ^doubles vxs i (+ (aget ^doubles vxs i) (* push (+ wx (* hold dx)))))
              (aset ^doubles vys i (+ (aget ^doubles vys i) (* push (+ wy (* hold dy))))))))))))

(defn- gather!
  "Hunter `h` with its middle and size as its cells now are, having let go
  of strays and taken in loose cells it's passing over."
  [world {:keys [hunter-reach hunter-stray hunter-most side-reach]} {:keys [id x y n mood] :as h}]
  (let [{:keys [xs ys pack]} world
        ;; as it wakes its cells may still be on their way to it
        stray  (if (= :waking mood) (max hunter-stray (+ side-reach 0.04)) hunter-stray)
        ;; how many more it has room for: in a big clump there may be a
        ;; hundred in reach at once
        room   (if (= :waking mood) 0 (- hunter-most n))]
    (loop [i 0 m 0 sx 0.0 sy 0.0 room room]
      (if (< i (sim/live-count world))
        (let [own? (and (== id (aget ^doubles pack i)) (alive? world i) (not (lit? world i)))]
          (if (or own? (and (pos? room) (loose? world i)))
            (let [dx (sim/wrap-delta (- (aget ^doubles xs i) x))
                  dy (sim/wrap-delta (- (aget ^doubles ys i) y))
                  d  (Math/sqrt (+ (* dx dx) (* dy dy)))]
              (if (< d (if own? stray hunter-reach))
                (do (aset ^doubles pack i (double id))
                    (recur (inc i) (inc m) (+ sx dx) (+ sy dy) (if own? room (dec room))))
                (do (aset ^doubles pack i 0.0)
                    (recur (inc i) m sx sy room))))
            (recur (inc i) m sx sy room)))
        (if (zero? m)
          (assoc h :n 0)
          (assoc h :n m :x (sim/wrap-pos (+ x (/ sx m))) :y (sim/wrap-pos (+ y (/ sy m)))))))))

(def sides
  "The sides of the ship a hunter can come at, as angles from its heading."
  {:ahead 0.0 :right (* 0.5 Math/PI) :behind Math/PI :left (* -0.5 Math/PI)})

(defn- stalking
  "Where a stalking hunter heads under its :order, and whether it's where
  it wants to lunge from: [dir ready?]. A :dir shorter than 1 is slower."
  [{:keys [lunge-from flank flank-seconds]} {:keys [order] :as h} ship t]
  (let [[dir d] (toward h ship)
        near?   (< d lunge-from)
        ;; easing in to a spot rather than circling it
        go      (fn [x y] (let [[[dx dy] far] (toward h {:x x :y y})
                                k (min 1.0 (/ far 0.04))]
                            [[(* k dx) (* k dy)] far]))]
    (case (:how order)
      :strike  [dir true]
      :retreat [(mapv - dir) false]
      :guard   [(first (go (:x order) (:y order))) near?]
      :flank   (let [a (+ (:heading ship) (sides (:side order)))
                     [way far] (go (+ (:x ship) (* flank (Math/cos a))) (+ (:y ship) (* flank (Math/sin a))))]
                 (if (> (- t (:at order)) flank-seconds)
                   [dir near?]
                   [way (or (< far 0.05) (< d (* 0.5 flank)))]))
      [dir near?])))

(defn- aim
  "The way hunter `h` lunges: at the ship, or, told to lead it, at where
  it's going."
  [{:keys [lunge lunge-speed]} {:keys [order] :as h} ship]
  (let [[dir d] (toward h ship)
        soon    (min lunge (/ d lunge-speed))]
    (if (:lead? order)
      (first (toward h {:x (+ (:x ship) (* soon (:vx ship))) :y (+ (:y ship) (* soon (:vy ship)))}))
      dir)))

(defn- mind
  "What a hunter does next. It won't coil while another has its `turn?`."
  [{:keys [wake stalk-least coil lunge spent] :as cfg} {:keys [mood since order] :as h} ship t turn?]
  (let [[dir _] (toward h ship)
        age     (- t since)
        become  #(assoc h :mood % :since t :dir dir)]
    (case mood
      :waking (if (>= age wake) (become :stalk) h)
      :stalk  (let [[way ready?] (stalking cfg h ship t)]
                (if (and ready? turn? (>= age stalk-least)) (become :coil) (assoc h :dir way)))
      ;; it picks its line as it goes, and keeps to it
      :coil   (if (>= age coil) (assoc (become :lunge) :dir (aim cfg h ship)) h)
      ;; a strike is one lunge, then it hunts as it likes
      :lunge  (if (>= age lunge) (cond-> (become :spent) (= :strike (:how order)) (dissoc :order)) h)
      :spent  (if (>= age spent) (become :stalk) h))))

(defn- striking? [{:keys [mood]}] (contains? #{:coil :lunge} mood))

(defn- mind-all
  "What the hunters do next, together: only one coils or lunges at a time,
  and while the nearest comes straight on, those without orders go round
  behind the ship."
  [cfg hunters ship t]
  (let [nearest (when (next hunters) (:id (apply min-key #(second (toward % ship)) hunters)))]
    (loop [done [] [h & more] hunters]
      (if h
        (let [turn?  (not-any? striking? (concat done more))
              round? (and nearest (not= nearest (:id h)) (nil? (:order h)))
              h'     (mind cfg (cond-> h round? (assoc :order {:how :flank :side :behind :at (:since h)})) ship t turn?)]
          (recur (conj done (cond-> h' round? (dissoc :order))) more))
        done))))

(defn- disband! [world {:keys [id]}]
  (let [{:keys [pack]} world]
    (dotimes [i (sim/live-count world)]
      (when (== id (aget ^doubles pack i)) (aset ^doubles pack i 0.0)))))

;; ---------------------------------------------------------------------------
;; The echo

;; Loose cells take the shape of the ship, some way off. It flies as the
;; ship flies and turns as it turns, keeping its distance, but while the
;; ship stands still it turns to face it and comes closer, and the other
;; cells lose the ship's scent. If it gets there it closes on the ship a
;; moment and then bursts, throwing every loose cell near it clear. Its cells have their
;; place in it in :pack, as -1 less the number of the place, so hunters
;; leave them alone.

(defn- echo-places
  "Where each cell of the echo goes, round the outline of a ship heading
  along x, its middle at 0, 0."
  [{:keys [echo-slots echo-size]}]
  (let [corners [[1.1 0.0] [-0.8 0.75] [-0.45 0.0] [-0.8 -0.75] [1.1 0.0]]
        sides   (map (fn [[ax ay] [bx by]] [ax ay bx by (Math/sqrt (+ (* (- bx ax) (- bx ax)) (* (- by ay) (- by ay))))])
                     corners (rest corners))
        total   (reduce + (map peek sides))]
    (mapv (fn [j]
            (loop [along (/ (* total j) echo-slots) [[ax ay bx by len] & more] sides]
              (if (and (> along len) more)
                (recur (- along len) more)
                (let [k (/ along len)]
                  [(* echo-size (+ ax (* k (- bx ax)))) (* echo-size (+ ay (* k (- by ay))))]))))
          (range echo-slots))))

(defn- echo-spot
  "Where place [px py] of `echo` is on the field."
  [{:keys [dx dy heading]} ship [px py]]
  (let [c (Math/cos heading) s (Math/sin heading)]
    [(sim/wrap-pos (+ (:x ship) dx (- (* c px) (* s py))))
     (sim/wrap-pos (+ (:y ship) dy (+ (* s px) (* c py))))]))

(defn- echo-place
  "The number of cell `i`'s place in the echo, or nil if it's not in it."
  [world i]
  (let [p (aget ^doubles (:pack world) i)]
    (when (neg? p) (int (- (- p) 1.0)))))

(defn- called-echo [cfg {:keys [world ship echo echo-at] :as g}]
  (let [{:keys [xs ys pack]} world
        t     (clock g)
        far   (fn [i x y] (distance (aget ^doubles xs i) (aget ^doubles ys i) x y))
        free  (filterv #(and (loose? world %) (> (far % (:x ship) (:y ship)) (:clear cfg))) (range (sim/live-count world)))
        off   (:echo-off cfg)
        ;; where most of them are already
        way   (fn [a] [(* off (Math/cos a)) (* off (Math/sin a))])
        about (fn [a] (let [[dx dy] (way a) x (sim/wrap-pos (+ (:x ship) dx)) y (sim/wrap-pos (+ (:y ship) dy))]
                        (count (filter #(< (far % x y) 0.2) free))))]
    (cond
      echo {:error "there's one already"}
      (< t (max (:echo-first cfg) echo-at)) {:error "it's too soon"}
      (< (count free) (:echo-slots cfg)) {:error "not enough loose cells"}
      :else
      (let [[dx dy] (way (apply max-key about (map #(* 0.25 Math/PI %) (range 8))))
            echo    {:dx dx :dy dy :heading (:heading ship) :n (:echo-slots cfg) :since t}]
        (loop [free (set free) [[j place] & more] (map-indexed vector (echo-places cfg))]
          (when j
            (let [[x y] (echo-spot echo ship place)
                  i     (apply min-key #(far % x y) (sort free))]
              (aset ^doubles pack i (double (- (inc j))))
              (recur (disj free i) more))))
        {:game (assoc g :echo echo)}))))

(defn- drive-echo!
  "Move the echo's cells to their places, which move as the ship does."
  [world {:keys [dt friction-half-life] :as cfg} {:keys [caught] :as echo} {:keys [vx vy] :as ship}]
  (let [{:keys [xs ys vxs vys]} world
        f      (Math/pow 0.5 (/ dt friction-half-life))
        places (echo-places cfg)
        vx     (if caught 0.0 vx) vy (if caught 0.0 vy)]
    (dotimes [i (sim/live-count world)]
      (when-let [j (and (not (lit? world i)) (echo-place world i))]
        (let [[x y] (echo-spot echo ship (nth places j))
              dx (sim/wrap-delta (- x (aget ^doubles xs i)))
              dy (sim/wrap-delta (- y (aget ^doubles ys i)))
              d  (max 1e-6 (Math/sqrt (+ (* dx dx) (* dy dy))))
              ;; quicker the further it has to go, up to a top
              k  (/ (min 0.6 (* 9.0 d)) d)]
          (aset ^doubles vxs i (double (/ (+ vx (* k dx)) f)))
          (aset ^doubles vys i (double (/ (+ vy (* k dy)) f))))))))

(defn- end-echo
  "The echo lets go of its cells. If it `bursts?`, they and every other
  loose cell near it are thrown clear, dazed."
  [{:keys [echo-rest echo-clear echo-throw echo-dazes]} {:keys [world ship echo] :as g} t bursts?]
  (let [{:keys [xs ys vxs vys pack dazed]} world
        x (sim/wrap-pos (+ (:x ship) (:dx echo))) y (sim/wrap-pos (+ (:y ship) (:dy echo)))]
    (dotimes [i (sim/live-count world)]
      (when (echo-place world i) (aset ^doubles pack i 0.0))
      (when (and bursts? (loose? world i))
        (let [dx (sim/wrap-delta (- (aget ^doubles xs i) x)) dy (sim/wrap-delta (- (aget ^doubles ys i) y))
              d  (max 1e-3 (Math/sqrt (+ (* dx dx) (* dy dy))))]
          (when (< d echo-clear)
            (aset ^doubles dazed i (double (+ t echo-dazes)))
            (aset ^doubles vxs i (double (/ (* echo-throw dx) d)))
            (aset ^doubles vys i (double (/ (* echo-throw dy) d)))))))
    (assoc g :echo nil :echo-at (+ t echo-rest))))

(defn- echo
  "One step of the echo, if there is one."
  [{:keys [dt echo-forms echo-lasts echo-still echo-creep echo-shy echo-off echo-holds echo-least echo-points chain-gap] :as cfg}
   {:keys [world ship] :as g} t]
  (if-let [{:keys [dx dy heading since caught] :as e} (:echo g)]
    (let [n      (count (filter #(and (echo-place world %) (alive? world %) (not (lit? world %))) (range (sim/live-count world))))
          age    (- t since)
          d      (Math/sqrt (+ (* dx dx) (* dy dy)))
          still? (< (Math/sqrt (+ (* (:vx ship) (:vx ship)) (* (:vy ship) (:vy ship)))) echo-still)
          formed? (>= age echo-forms)
          d'     (cond (or caught (not formed?)) d
                       still? (max 0.0 (- d (* dt echo-creep)))
                       :else  (min echo-off (+ d (* dt echo-shy))))
          k      (if (pos? d) (/ d' d) 1.0)
          to     (if (and still? formed?) (Math/atan2 (- dy) (- dx)) (:heading ship))
          e'     (assoc e :n n :dx (* k dx) :dy (* k dy)
                        :heading (if caught heading (turn-toward heading to (* 3.0 dt)))
                        :caught (or caught (when (< d' 0.03) t))
                        :closing? (or (some? caught) (and still? formed?)))]
      (cond
        (< n echo-least)
        (let [shot? (< (- t (:at (:chain g))) chain-gap)]
          (cond-> (end-echo cfg (assoc g :echo e') t false)
            shot? (-> (update :score + echo-points)
                      (update :blasts conj {:x (sim/wrap-pos (+ (:x ship) (:dx e'))) :y (sim/wrap-pos (+ (:y ship) (:dy e')))
                                            :at t :kind :down}))))
        (and caught (> (- t caught) echo-holds)) (end-echo cfg (assoc g :echo e') t true)
        (and (not caught) (> age echo-lasts))    (end-echo cfg (assoc g :echo e') t true)
        :else (assoc g :echo e')))
    g))

(defn- hunters-due
  "How many hunters may be about at once, `t` seconds in."
  [{:keys [hunters-by]} t]
  (last (keep (fn [[from n]] (when (>= t from) n)) hunters-by)))

(defn- hunt
  "One step of the hunters: each looks to its cells and its prey, one with
  too few cells left falls, and another wakes when it's time."
  [{:keys [hunter-least hunter-rest hunter-points chain-gap] :as cfg}
   {:keys [world ship] :as g} t]
  (let [now   (mapv #(gather! world cfg %) (:hunters g))
        fell  (filter #(< (:n %) hunter-least) now)
        ;; one blown apart counts; one the weather scattered doesn't
        shot? (< (- t (:at (:chain g))) chain-gap)
        _     (doseq [h fell] (disband! world h))
        g     (-> g
                  (assoc :hunters (mind-all cfg (filterv #(>= (:n %) hunter-least) now) ship t))
                  (cond-> (seq fell) (assoc :hunter-at (max (:hunter-at g) (+ t hunter-rest))))
                  (cond-> (and shot? (seq fell))
                    (-> (update :downed + (count fell))
                        (update :score + (* hunter-points (count fell)))
                        (update :blasts into (map (fn [{:keys [x y]}] {:x x :y y :at t :kind :down})) fell))))
        most  (hunters-due cfg t)]
    (if (and (>= t (:hunter-at g)) (< (count (:hunters g)) most))
      ;; no clump will do just now: look again in a second
      (if-let [g' (wake-hunter cfg g)]
        (assoc g' :hunter-at (+ t hunter-rest))
        (assoc g :hunter-at (+ t 1.0)))
      g)))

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

(declare flown)

(defn- breeders
  "The cells that could have young: all that are alive and not burning, or
  those of them born by `by`. Each as its strain and coat, or in a storm of
  four colours its type."
  ([cfg world] (breeders cfg world ##Inf))
  ([cfg world by]
   ((if (:hues? cfg) creatures/breeders strains/breeders)
    world #(and (alive? world %) (not (lit? world %)) (<= (aget ^doubles (:born world) %) by)))))

(defn- brood
  "The breeders old enough to have young, or all of them if hardly any are."
  [cfg world]
  (let [old  (- (sim/clock world) (:grown cfg))
        grown (breeders cfg world old)]
    (if (< (count grown) (:bank-least cfg)) (breeders cfg world) grown)))

(defn- breed
  "`g` with `cells` of its world made the young of `parents`."
  [cfg {:keys [world stage] :as g} parents cells]
  (if (:hues? cfg)
    (do (creatures/breed! cfg world parents cells) g)
    (update g :strains #(strains/breed! cfg world % parents cells {:stage stage :at (flown cfg g)}))))

(defn- with-young
  "`g` after `arrive!` (a fn of no arguments) has brought in new cells. In a
  storm in stages they're the young of the ones that were there; if it was
  nearly empty, of the ones there when it last wasn't."
  [cfg {:keys [world stage bank] :as g} arrive!]
  (if-not stage
    (do (arrive!) g)
    (let [now     (brood cfg world)
          from    (if (< (count now) (:bank-least cfg)) bank now)
          before  (sim/live-count world)]
      (arrive!)
      (breed cfg (assoc g :bank from) from (range before (sim/live-count world))))))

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
      (let [{:keys [genome cells]} (spells kind)
            more (inc (* (:swell cfg) (/ t (:run-seconds cfg))))]
        (-> (with-young cfg g #(arrive! (:world g) cfg genome (int (* more cells)) from (:ship g)))
            (assoc :weather {:kind kind :from from :since t} :forecast nil)))
      g)))

(defn- restock
  "Let a few cells drift in while there are hardly any left."
  [{:keys [sparse trickle trickle-every] :as cfg} {:keys [world weather trickle-at] :as g} t]
  (if (and (>= t trickle-at) (< (sim/live-count world) sparse))
    (-> (with-young cfg g #(arrive! world cfg (:genome (spells (:kind weather))) trickle (:from weather) (:ship g)))
        (assoc :trickle-at (+ t trickle-every)))
    g))

;; ---------------------------------------------------------------------------
;; Orders from outside

(declare tuned)

(defn- spot
  "The [x y] of an order as a point of the field, or nil without one."
  [{:keys [x y]}]
  (when (and (number? x) (number? y) (<= 0 x 1) (<= 0 y 1))
    [(double x) (double y)]))

(defn- called-weather [cfg {:keys [forecast weather] :as g} {:keys [kind from]}]
  (cond
    (not (blows? g (keyword kind)))
    {:error (str "there's no such weather in this storm; there's " (str/join ", " (sort (map name (filter #(blows? g %) (keys spells))))))}
    (and from (not (contains? compass (keyword from)))) {:error "wind comes from n, ne, e, se, s, sw, w or nw"}
    (:called? forecast) {:error "you've already called the next spell"}
    (< (- (clock g) (:since weather)) (:weather-rest cfg)) {:error "this spell has only just begun"}
    :else {:game (assoc-in (call-weather cfg g (keyword kind) (keyword from)) [:forecast :called?] true)}))

(defn- laid-lure [cfg {:keys [ship] :as g} order]
  (if-let [[x y] (spot order)]
    (if (< (distance x y (:x ship) (:y ship)) (:clear cfg))
      {:error "too close to the ship"}
      {:game (assoc g :lure {:x x :y y :until (+ (clock g) (:lure-seconds cfg))})})
    {:error "a lure needs x and y, each 0 to 1"}))

(defn- told
  "Hunter :id of `order`, or all of them, given it as of time `t`."
  [g {:keys [id how side lead] :as order} t]
  (let [how (keyword how) side (keyword (or side "behind"))
        its? #(or (nil? id) (= id (:id %)))]
    (cond
      (not (#{:hunt :flank :guard :retreat :strike} how)) {:error "there's no such order"}
      (not (contains? sides side)) {:error "a side is ahead, behind, left or right"}
      (and (= :guard how) (nil? (spot order))) {:error "guarding needs x and y, each 0 to 1"}
      (not-any? its? (:hunters g)) {:error (if id (str "there's no hunter " id " now") "there are no hunters now")}
      :else
      (let [[x y] (spot order)
            order {:how how :side side :x x :y y :lead? (true? lead) :at t}]
        {:game (update g :hunters (partial mapv #(if (its? %) (assoc % :order order) %)))}))))

(defn- called-hunter [cfg {:keys [hunters called-at] :as g} order]
  (let [t (clock g)]
    (cond
      (< t (:called-first cfg)) {:error "it's too early in the run to wake one"}
      (and called-at (< (- t called-at) (:called-rest cfg))) {:error "you woke one a moment ago"}
      (>= (count hunters) (+ (hunters-due cfg t) (:called-extra cfg))) {:error "as many are hunting as may be for now"}
      :else (if-let [g' (wake-hunter cfg g (spot order))]
              (let [g' (assoc g' :called-at t :hunter-at (max (:hunter-at g) (+ t (:hunter-rest cfg))))
                    {:keys [id x y]} (peek (:hunters g'))]
                (if (:how order)
                  ;; its time to get into place starts once it's awake
                  (told g' (assoc order :id id :x x :y y) (+ t (:wake cfg)))
                  {:game g'}))
              {:error (if (spot order)
                        "no clump dense enough near there (or it's too close to the ship)"
                        "no clump dense enough far enough from the ship")}))))

(defn command
  "Do what someone steering the storm asks. An order is a map as it comes
  from JSON, its :do one of
    \"weather\" a spell of :kind (of spells), blowing :from (of compass)
    \"wake\"    wakes the densest clump, or the densest near :x :y, with
              orders for it if there's a :how (it guards where it woke)
    \"lure\"    draws loose cells to :x :y for a while
    \"hunter\"  tells hunter :id, or all of them, :how to act: \"hunt\",
              \"flank\" (to a :side of the ship), \"guard\" :x :y, \"retreat\"
              or \"strike\" (coil now, wherever it is). With :lead, its
              lunges go for where the ship is heading.
    \"echo\"    loose cells take the ship's shape and fly as it flies, but
              come for it while it stands still
  -> {:game g'}, or {:error why} for one that can't be done now."
  [cfg g order]
  (let [cfg (tuned cfg g)]
    (if (not= :playing (:phase g))
      {:error "nobody is flying"}
      (case (:do order)
        "weather" (called-weather cfg g order)
        "wake"    (called-hunter cfg g order)
        "lure"    (laid-lure cfg g order)
        "hunter"  (told g order (clock g))
        "echo"    (called-echo cfg g)
        {:error "there's no such order"}))))

(defn snapshot
  "The game as plain data, small enough to send a few times a second: what
  someone steering the storm sees. Cells are whole numbers, positions out
  of 1000 and the charge each holds as a percentage of what it can."
  [cfg {:keys [world ship hunters weather forecast lure echo] :as g} paused?]
  (let [n     (sim/live-count world)
        r3    #(/ (Math/round (* 1000.0 %)) 1000.0)
        whole (fn [a k] (mapv #(Math/round (* k (aget ^doubles a %))) (range n)))]
    {;; choosing bolts is still between, to who's steering
     :phase   (if (= :loading (:phase g)) "between" (name (:phase g)))
     :paused  (boolean paused?)
     :won     (boolean (:won? g))
     :stage   (:stage g)
     :seconds (:run-seconds (tuned cfg g))
     :time    (r3 (clock g))
     :hull    (r3 (:health g))
     :bolts   (r3 (:charge g))
     :score   (:score g)
     :touching (:touching g)
     :downed  (:downed g)
     :burst   (:burst g)
     :best_chain (:best-chain g)
     :ship    (update-vals (select-keys ship [:x :y :vx :vy :heading]) r3)
     :hunters (mapv (fn [{:keys [id x y n mood order]}]
                      {:id id :x (r3 x) :y (r3 y) :cells n :mood (name mood)
                       :order (name (:how order :hunt))})
                    hunters)
     :weather  {:kind (name (:kind weather)) :from (name (:from weather))}
     :forecast (when forecast {:kind (name (:kind forecast)) :from (name (:from forecast))
                               :in (r3 (- (:at forecast) (clock g)))})
     :lure    (when lure {:x (r3 (:x lure)) :y (r3 (:y lure))})
     :echo    (when echo {:cells (:n echo) :from_ship (r3 (Math/sqrt (+ (* (:dx echo) (:dx echo)) (* (:dy echo) (:dy echo)))))
                          :caught (boolean (:caught echo))})
     :xs      (whole (:xs world) 1000.0)
     :ys      (whole (:ys world) 1000.0)
     :types   (mapv #(aget ^ints (:types world) %) (range n))
     :charged (whole (:charged world) (/ 100.0 (:holds cfg)))}))

;; ---------------------------------------------------------------------------
;; Stages

;; A storm in stages is several short runs, each a game of its own with the
;; score, the hull and the strains carried over. The cells the next begins
;; with are the young of the ones left at the end of the last. Between two,
;; the pilot takes one of two power-ups, which are changes to cfg.

(def stages
  "What each stage changes in cfg, and its weather."
  [{:tune {:run-seconds 60.0 :hunter-first 20.0 :hunters-by [[0.0 1]]}
    :script [:boulders :swarms :squall :boulders]}
   {:tune {:run-seconds 60.0 :hunter-first 10.0 :hunters-by [[0.0 1] [25.0 2]]}
    :script [:boulders :hungry :swarms :burst]}
   {:tune {:run-seconds 60.0 :hunter-first 6.0 :hunters-by [[0.0 2] [30.0 3]]}
    :script [:swarms :hungry :boulders :squall]}])

(def powers
  "The power-ups: what each is called, what it does, and how it changes
  cfg."
  {:recharge {:label "Quick charge" :say "Bolts come back half as fast again"
              :change #(update % :recharge * 1.5)}
   :wide     {:label "Wide bolts" :say "A bolt charges more cells, further out"
              :change #(-> % (update :soak * 1.3) (update :prime * 1.7))}
   :hull     {:label "Thick hull" :say "Half as much hull again, and it's mended"
              :change #(update % :health * 1.5)}
   :acid     {:label "Acid bolts" :say "The wrong colour works far better"
              :change #(cond-> (-> % (update :coat-holds * 0.55) (update :coat-least * 1.8))
                         (:hues? %) (update :hue-wrong * 1.7))}
   :engine   {:label "Strong engine" :say "Faster, and harder to hold"
              :change #(-> % (update :thrust * 1.3) (update :top-speed * 1.25) (update :mire * 0.5))}})

(defn- stages-of [g] (if (:hues? g) creatures/stages stages))

(defn tuned
  "`cfg` as it is for game `g`: its stage's, with the power-ups taken."
  [cfg {:keys [stage taken hues?] :as g}]
  (if stage
    (reduce (fn [cfg k] ((:change (powers k)) cfg))
            (merge cfg (when hues? creatures/cfg) (:tune (nth (stages-of g) (dec stage))))
            taken)
    cfg))

(defn- flown
  "Seconds flown in all the stages so far."
  [cfg {:keys [stage] :as g}]
  (+ (min (clock g) (:run-seconds cfg)) (reduce + (map #(get-in % [:tune :run-seconds]) (take (dec stage) (stages-of g))))))

(defn- take-census
  "Note how many cells each strain has, every few seconds and when `now?`."
  [{:keys [census-every] :as cfg} {:keys [stage census world] :as g} now?]
  (if-not stage
    g
    (let [at (flown cfg g)]
      (if (or now? (empty? census) (>= (- at (:at (peek census))) (- census-every 1e-6)))
        (let [cells (breeders cfg world)]
          (update g :census conj
                  (merge {:at at :stage stage}
                         (if (:hues? cfg)
                           {:worn (creatures/tally cells)}
                           {:coat (strains/mean-coat cells) :worn (strains/worn cfg cells) :counts (strains/tally cells)}))))
        g))))

(defn in-stages
  "A new storm in stages, waiting to start."
  ([cfg] (in-stages cfg (inc (rand-int 2000000000))))
  ([cfg seed]
   (let [cfg (tuned cfg {:stage 1})
         g   (assoc (fresh cfg seed) :seed seed)
         founded (strains/found! cfg (:world g))]
     (take-census cfg
                  (assoc g :stage 1 :taken [] :strains founded :census [] :record []
                         :bank (breeders cfg (:world g)) :script (:script (first stages)))
                  true))))

(defn- due
  "`g` with its stage's weather to come after what it starts with."
  [cfg {:keys [stage hues?] :as g}]
  (cond-> (assoc g :script (:script (nth (stages-of g) (dec stage))))
    hues? (assoc :spell-at (:spell cfg))))

(defn in-colours
  "A new storm of four colours, waiting to start."
  ([cfg] (in-colours cfg (inc (rand-int 2000000000))))
  ([cfg seed]
   (let [cfg (tuned cfg {:stage 1 :hues? true})
         g   (fresh cfg seed)]
     (take-census cfg
                  (due cfg (assoc g :hues? true :seed seed :stage 1 :taken [] :carry nil :census [] :record []
                                  :bank (breeders cfg (:world g))))
                  true))))

(defn load-up
  "The stage that's waiting, begun with `carry` ([right left], two of
  creatures/hues) for bolts."
  [g [a b :as carry]]
  (if (and (= :loading (:phase g)) (= 2 (count carry)) (not= a b) (every? (set creatures/hues) carry))
    (assoc g :phase :playing :carry (vec carry) :loaded a)
    g))

(defn- offer
  "Two power-ups not yet taken."
  [{:keys [world taken]}]
  (let [left (vec (remove (set taken) (sort (keys powers))))
        a    (pick! world left)]
    [a (pick! world (vec (remove #{a} left)))]))

(defn- end-stage
  "What a stage came to, put on the record."
  [cfg {:keys [stage shots score health downed carry] :as g}]
  (let [before (peek (:record g))
        shots  (merge (zipmap (or carry [:amber :blue]) (repeat 0)) shots)
        g      (take-census cfg g true)]
    (update g :record conj {:stage stage :shots shots :score score :hull (max 0.0 health)
                            :downed (- downed (:downed-all before 0)) :downed-all downed
                            :left (count (breeders cfg (:world g)))})))

(defn next-stage
  "The next stage of `g`, begun (or, in a storm of four colours, waiting for
  its bolts), with `power` (one of its :offer) taken."
  [cfg {:keys [world stage taken phase] :as g} power]
  (if-not (and (= :between phase) (some #{power} (:offer g)))
    g
    (let [stage  (inc stage)
          taken  (conj taken power)
          cfg'   (tuned cfg (assoc g :stage stage :taken taken))
          now    (brood cfg' world)
          from   (if (< (count now) (:bank-least cfg)) (:bank g) now)
          new    (fresh cfg' (inc (int (* 2000000000 (sim/rand! world)))))
          g'     (merge new
                        (select-keys g [:score :burst :best-chain :downed :strains :census :record :seed :loaded :hues? :carry :power-shots :one-shots :reactions])
                        {:stage stage :taken taken :bank from :phase (if (:hues? g) :loading :playing)
                         :health (if (= :hull power)
                                   (:health cfg')
                                   (min (:health cfg') (+ (:health g) (:stage-heal cfg))))})
          g'     (due cfg' g')]
      (take-census cfg' (breed cfg' g' from (range (sim/live-count (:world g')))) true))))

(defn- finish [cfg {:keys [stage] :as g} t]
  (cond
    (<= (:health g) 0.0)
    (assoc (cond->> g stage (end-stage cfg)) :phase :over :won? false)
    (and stage (< stage (count (stages-of g))) (>= t (:run-seconds cfg)))
    (assoc (end-stage cfg g) :phase :between :offer (offer g) :bolts [])
    (>= t (:run-seconds cfg))
    (-> (cond->> g stage (end-stage cfg))
        (assoc :phase :over :won? true)
        (update :score + (:finish-points cfg)
                (Math/round (* (:health-points cfg) (double (:health g))))))
    :else g))

(defn advance
  "The game one step on. Before the start and after the end the cells go on
  living, but nothing else moves."
  [cfg g input]
  (let [cfg (tuned cfg g)
        {:keys [world weather ship lure]} g
        {:keys [genome smell burst wind]} (spells (:kind weather))
        genome   (if (and (:stage g) (not (:hues? g))) (strains/sorted cfg genome) genome)
        t0       (clock g)
        playing? (= :playing (:phase g))
        loading? (= :loading (:phase g))
        flung?   (and burst (< (- t0 (:since weather)) (:burst-seconds cfg)))]
    (when (and wind playing?) (blow! world cfg weather t0))
    (when playing? (drive! world cfg (:hunters g) t0))
    (when (and playing? (:echo g)) (drive-echo! world cfg (:echo g) ship))
    (dotimes [_ (if loading? (:form-steps cfg) 1)]
      (sim/step! world (cond-> cfg flung? (assoc :invert true)) [genome]
                 (cond
                   playing? (cond-> [[(:x ship) (:y ship) (if (:closing? (:echo g)) 0.0 smell)]]
                              lure (conj [(:x lure) (:y lure) (:lure-pull cfg)]))
                   ;; growing, they keep clear of where the ship will be
                   loading? [[(:x ship) (:y ship) (:shy cfg)]])))
    ;; the clock only counts the run
    (if-not playing?
      (do (aset ^doubles (:clock world) 0 (double t0)) g)
      (let [t (clock g)
            g (assoc g :ship (fly cfg g input)
                     :lure (when (and lure (< t (:until lure))) lure)
                     :blasts (filterv #(< (- t (:at %)) 0.7) (:blasts g)))
            g (refill cfg g t)
            g (load-bolt cfg g t input)
            g (shoot cfg g t (:fire? input))
            g (move-bolts cfg g t)
            g (burn cfg g t)
            g (settle-chain cfg g t)
            g (hunt cfg g t)
            g (echo cfg g t)
            g (suffer cfg g t)
            g (turn-weather cfg g t)
            g (restock cfg g t)
            g (take-census cfg g false)]
        (finish cfg g t)))))

(ns gensymbiosis.cells.config
  "Every number the cell dish runs on, in one place so it's easy to tune.

  The dish is a circle in a 1 by 1 world. Two consortia (sides) of three
  cell types each live in it. Each side's genome is a 3 by 3 attraction
  matrix between its own types, a row for how each type treats any rival
  cell, and a drive dial (0 stay together, 1 chase food).")

(def config
  {;; physics, as in async-life (see gensymbiosis.cells.sim)
   :r-max              0.075 ;; interaction radius, in world units
   :beta               0.45  ;; inner fraction of r-max where everything repels
   :friction-half-life 0.04  ;; seconds for velocity to halve
   :force-factor       5.0
   :dt                 0.02  ;; seconds of dish time per step
   :steps-per-frame    1

   ;; the dish
   :dish-radius        0.47
   :wall-width         0.03
   :wall-force         8.0

   ;; cells
   :sides              2
   :per-side           3     ;; cell types per side
   :start-per-side     140
   :side-cap           260   ;; most cells a side can have
   :start-energy       10.0
   :divide-at          20.0  ;; a cell this full splits in two
   :metabolism         0.3   ;; energy per second every cell burns
   :lonely-below       3     ;; fewer neighbours than this and a cell is alone
   :lonely-cost        0.9   ;; extra energy per second for a lone cell
   :crowd-above        32    ;; more neighbours than this and a cell is crowded
   :crowd-cost         0.03  ;; extra energy per second per neighbour over that
   :mutation           0.03  ;; a newborn's genes vary by up to this much
   ;; how fast a cell's genes follow its side's genome, per second:
   ;; about 1/uptake seconds for a new setting to take hold
   :uptake             0.25
   ;; a same-side pull added when the drive dial is at "stay together"
   :cohesion           0.2

   ;; food: a few sources that wander, rise and fall
   :food-sources       4
   :food-radius        0.07  ;; cells this close can eat
   :food-sense         0.3   ;; cells this close feel its pull (scaled by drive)
   :food-pull          1.2
   :bite               3.0   ;; energy per second one cell can take
   :food-stock         80.0  ;; most a source holds
   :food-regen         45.0  ;; per second, at full strength
   :food-period        90.0  ;; seconds for a source to rise and fall
   :food-speed         0.012 ;; how fast sources wander, world units per second

   ;; drift: an untended genome wanders away from what was set
   :drift-base         0.004 ;; per second, right after a nudge
   :drift-max          0.02  ;; per second, once left alone long enough
   :drift-ramp         120.0 ;; seconds untended to reach drift-max

   ;; the player's energy store for nudges
   :store-max          30.0
   :store-regen        0.25  ;; per second
   :nudge-cost         3.0
   :drive-cost         2.0

   ;; the rival side tunes itself back toward its own favourite genome
   :rival-every        20.0  ;; seconds between its nudges
   :rival-step         0.3}) ;; fraction of the way back it moves each time

(def colors
  "Cell colours: the first three are yours, the last three the rival's."
  ["#ffd23f" "#ff8c42" "#ff4f9a"
   "#3fe0ff" "#5f86ff" "#b07bff"])

(def food-color "#9dff7a")

(def your-start
  "Your side's starting genome: loose, so there's something to tune."
  {:within [[0.4 0.6 -0.2]
            [-0.3 0.3 0.5]
            [0.5 -0.4 0.2]]
   :rival  [-0.3 -0.2 0.1]
   :drive  0.5})

(def rival-ideal
  "The rival's favourite genome, which it keeps tuning back toward: a
  tight chase between its three types."
  {:within [[0.3 0.5 -0.2]
            [-0.2 0.3 0.5]
            [0.5 -0.2 0.3]]
   :rival  [-0.3 -0.3 -0.3]
   :drive  0.45})

(def bench
  "The learning bench: one consortium alone in the dish, a ladder of goals,
  coarse levers, scents, rewind and gauges (gensymbiosis.ui.bench)."
  (merge config
         {:sides 1 :start-per-side 300 :side-cap 420 :start-spread 0.36
          ;; gentler than a contest, so there's time to learn
          ;; die-off: a little slower than round 5 (0.15 and 0.9)
          ;; round 7: food grows back faster and cells burn a little less,
          ;; and no type can starve below type-floor cells (its last ones
          ;; rest, with nothing in reserve, until they find food)
          :metabolism 0.1 :lonely-cost 0.6
          ;; round 8: herded clumps starved of crowding; a cell feels the
          ;; crowd only past 48 neighbours here
          :crowd-above 48
          :food-regen 70.0 :type-floor 20
          :food-sources 3
          ;; the Reach the food goal plants one big patch near the cells:
          ;; it stays put, shrinks as they eat and grows back steadily
          :patch-radius 0.12 :patch-stock 600.0 :patch-regen 200.0 :patch-step 0.2
          ;; scents: tap the dish to drop one; cells within reach drift to it.
          ;; You hold scent-charges drops; each comes back scent-recharge
          ;; seconds after you use it
          :scent-sense 0.25 :scent-pull 0.8 :scent-life 8.0 :scents-max 3
          :scent-charges 3 :scent-recharge 2.0
          ;; add drops add-count cells of one colour where you tap; transmute
          ;; turns up to turn-count cells within turn-reach into one colour.
          ;; Each has so many uses per dish and costs energy
          :add-uses 5 :add-cost 15.0 :add-count 8 :add-reach 0.04
          :turn-uses 5 :turn-cost 10.0 :turn-count 8 :turn-reach 0.08
          ;; energy: small changes nearly free, big jumps cost more
          :store-max 100.0 :store-regen 1.0
          :cost-per-unit 6.0 :cost-power 1.5
          :refund-window 5.0 ;; undo within this many seconds for a refund
          ;; rewind: how far back, how often a frame is kept (in steps), and
          ;; how big a nudge "change the past" gives the resumed run
          :history-seconds 10.0 :snapshot-every 5 :replay-noise 0.005
          ;; the divergence gauge compares runs on a finer grid than the rest
          :divergence-bins 24
          ;; gauges
          :link 0.5 :colony-min 5 :bins 12
          ;; settling: order must move by more than the band after a
          ;; change, then hold within it for settle-hold seconds; if it
          ;; hasn't moved after settle-give-up seconds, the change made no
          ;; visible difference
          :settle-band 0.02 :settle-hold 2.0 :settle-give-up 12.0
          ;; a type with this few cells or fewer is about to die out
          :extinct-warn 12
          ;; how many seconds of per-type counts the dish's little graph shows
          :count-history 40
          ;; goals hold for their own :hold seconds times this
          :goal-hold-scale 1.0
          ;; the pad's two levers (the dev panel can change them)
          :pad-x [:chase] :pad-y [:cohesion]
          ;; goals
          :stick-order 0.3 :food-share 0.6
          ;; round 8: a clump stops growing at fifty or sixty cells (a cell
          ;; feels others only within r-max), so two of 30% each, or one of
          ;; 25%, needed long herding; tried over 16 dishes at a tapper's pace
          :split-share 0.25
          :spin-cells 15 :spin-min 0.35 :turn-speed 0.004
          ;; a colony with more than this share of its cells within rim-band
          ;; of the wall doesn't count as spinning
          :rim-band 0.07 :spin-rim-max 0.2
          :travel-share 0.2 :travel-speed 0.008
          ;; the four moves (see gensymbiosis.cells.bench): Gather sets
          ;; cohesion and spread to these; a kick lasts kick-seconds
          :gather {:cohesion 0.5 :spread -0.17}
          :kick-seconds 1.5 :kick-cost 15.0}))

(def bench-start
  "The bench's starting genome: barely sticky, so the cells start as a mist."
  {:within [[-0.1 -0.3 -0.35]
            [-0.35 -0.1 -0.3]
            [-0.3 -0.35 -0.1]]
   :rival  [0.0 0.0 0.0]
   :drive  0.0})

(ns gensymbiosis.cells.config
  "Every number the cell dish runs on, in one place so it's easy to tune.

  The dish is a circle in a 1 by 1 world. Two consortia (sides) of three
  cell types each live in it. Each side's genome is a 3 by 3 attraction
  matrix between its own types, a row for how each type treats any rival
  cell, and a drive dial (0 stay together, 1 chase food).")

(def config
  {;; physics, as in async-life (see gensymbiosis.cells.sim)
   :r-max              0.075 ;; interaction radius, in world units
   :beta               0.3   ;; inner fraction of r-max where everything repels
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
   :cohesion           0.35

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

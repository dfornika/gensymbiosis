(ns gensymbiosis.cells.bench
  "The learning bench's rules: one consortium alone in a dish, for learning
  how to steer cells. Shared by the page (gensymbiosis.ui.bench, which runs
  a bench in the browser) and the cells tools (gensymbiosis.cells.tools,
  which run one on the server for an agent).

  A ladder of goals (stick together, reach the food, split in two, spin a
  colony, travel as a group) each teaches one lever and unlocks the next.
  Levers are coarse readings of the matrix (gensymbiosis.cells.levers);
  four moves (Gather, Settle, Tilt, Kick) do one visible thing each;
  a scent dropped on the dish draws the cells near it; gauges show what
  each change did (gensymbiosis.cells.gauges). Every change costs energy
  from a store that refills slowly.

  The dish keeps its last ten seconds. Rewind pauses it so you can scrub
  back and forth, and resume from any moment. Because the dish draws all
  its random numbers from its own seeded generator and every change you
  made is replayed at the moment you made it, resuming repeats the old run
  exactly, unless noise is on, which nudges every cell a hair's breadth.
  The old run is kept as a ghost, and the divergence gauge shows how far
  the two drift apart.

  A bench is a map holding a mutable world (gensymbiosis.cells.sim). Every
  function here takes the settings `cfg` (config/bench, maybe with changes)
  and returns the bench as it is after, or nil when a move isn't allowed."
  (:require [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.levers :as levers]
            [gensymbiosis.cells.sim :as sim]))

(def start-unlocked #{:rows :cols :drive})

(defn fresh
  "A new bench, its dish made from `seed` (default: a random one)."
  ([cfg] (fresh cfg nil))
  ([cfg seed]
   (let [w (if seed
             (sim/make-world cfg [config/bench-start] seed)
             (sim/make-world cfg [config/bench-start]))]
     {:world    w
      :genome   config/bench-start
      :tuned-at 0.0
      :next-tick 1.0
      :scents   []          ;; [{:x :y :t}]
      :steps    0
      :frames   []          ;; the last ten seconds, oldest first
      :log      []          ;; your changes in that time: {:t :genome} or {:t :scent [x y]}
      :pending  []          ;; changes to replay after a resume
      :mode     :live       ;; or :scrub, or :lost once a type dies out
      :scrub    0
      :ghost    nil         ;; frames of the run you rewound, still to come
      :noise?   false
      :divergence nil
      :store    (:store-max cfg)
      :undo     nil         ;; {:t :prev :cost} of your last lever change
      :goal     0
      :held     0.0
      :unlocked start-unlocked
      :reading  nil
      :mark     nil         ;; {:t :reading} at your last change
      :settle   nil         ;; {:since :samples :done}
      :readings-at 0.0})))

(defn clock [b] (sim/clock (:world b)))

;; ---------------------------------------------------------------------------
;; The timeline

(defn live-scents
  "Scents still in the air at `t`, as [x y strength]."
  [cfg scents t]
  (keep (fn [{:keys [x y] st :t}]
          (let [s (- 1.0 (/ (- t st) (:scent-life cfg)))]
            (when (pos? s) [x y s])))
        scents))

(defn- frame
  "A moment of the timeline: the dish and everything that steers it."
  [b]
  (assoc (select-keys b [:genome :tuned-at :next-tick :scents :goal :held :unlocked :history :patch-at
                         :kick-until])
         :t (sim/clock (:world b))
         :snap (sim/snapshot (:world b))))

(defn- add-now [cfg b [x y ty]]
  (sim/add-cells! (:world b) cfg [(:genome b)] ty x y (:add-count cfg) (:add-reach cfg))
  b)

(defn- turn-now [cfg b [x y ty]]
  (sim/transmute! (:world b) cfg [(:genome b)] ty x y (:turn-count cfg) (:turn-reach cfg))
  b)

(defn- apply-input [cfg b {:keys [genome hurry scent add turn kick t]}]
  ;; a move's change reaches every cell at once, not over a few seconds
  (when (and genome hurry)
    (sim/shift-genes! (:world b) cfg [(:genome b)] [genome]))
  (let [b (cond-> b
            genome (assoc :genome genome :tuned-at t)
            kick   (assoc :kick-until (+ t (:kick-seconds cfg)))
            scent  (update :scents #(->> (conj % {:x (first scent) :y (second scent) :t t})
                                         (take-last (:scents-max cfg))
                                         vec)))]
    ;; add and transmute change the dish itself, so they replay too
    (when add (add-now cfg b add))
    (when turn (turn-now cfg b turn))
    b))

(defn- step-once
  "One step of the dish, with drift and replayed changes. Deterministic:
  everything random comes from the world's own generator."
  [cfg b]
  (let [w  (:world b)
        t  (sim/clock w)
        ;; replay changes from the old run that are due
        [due later] (split-with #(<= (:t %) (+ t 1e-9)) (:pending b))
        b  (reduce #(apply-input cfg %1 %2) (assoc b :pending (vec later)) due)
        g  (:genome b)
        ;; a kick turns every pull inside out for a moment
        cfg' (cond-> cfg (< t (or (:kick-until b) -1.0)) (assoc :invert true))]
    (sim/step! w cfg' [g] (live-scents cfg (:scents b) t))
    (let [t' (sim/clock w)
          b  (update b :steps inc)
          b  (if (>= t' (:next-tick b))
               (assoc b
                      :genome (sim/drift-genome g (sim/drift-rate cfg (- t' (:tuned-at b))) 1.0
                                                #(sim/rand! w))
                      :next-tick (+ (:next-tick b) 1.0)
                      :scents (filterv #(< (- t' (:t %)) (:scent-life cfg)) (:scents b)))
               b)]
      (if (zero? (mod (:steps b) (:snapshot-every cfg)))
        (let [keep-from (- t' (:history-seconds cfg))]
          (-> b
              (update :frames #(conj (filterv (fn [f] (>= (:t f) keep-from)) %) (frame b)))
              (update :log #(filterv (fn [e] (>= (:t e) keep-from)) %))))
        b))))

(defn- ghost-at
  "The old run's frame for now, dropping the ones already passed."
  [b]
  (let [t (clock b)
        g (drop-while #(< (:t %) (- t 1e-9)) (:ghost b))]
    (assoc b :ghost (when (seq g) (vec g)))))

(defn- goal-food
  "Reaching Stick together plants one big food patch near the cells for
  Reach the food; reaching that lets the patch go back to wandering."
  [cfg b g t]
  (case (:id g)
    :stick (let [w (:world b) [x y] (sim/patch-spot w cfg)]
             (sim/plant-patch! w cfg x y)
             (assoc b :patch-at t))
    :food  (do (sim/release-patch! (:world b) cfg) (dissoc b :patch-at))
    b))

(defn- read-now
  "Gauges, goals and settling, a few times a second of dish time."
  [cfg b]
  (let [w   (:world b)
        t   (sim/clock w)
        r   (gauges/read-dish w cfg)
        dt  (- t (:readings-at b))
        {:keys [goal held unlocked]} b
        g   (get gauges/goals goal)
        ok? (and g ((:test g) r cfg))
        held (if ok? (+ held dt) 0.0)
        done? (and g (>= held (* (:hold g) (:goal-hold-scale cfg))))
        ;; settling: after a change, wait for order to move away from where
        ;; it was, then to hold steady again
        st  (:settle b)
        st  (when st
              (if (or (:done st) (:none st))
                st
                (let [o       (:order r)
                      base    (or (:base st) o)
                      moved?  (or (:moved st) (> (Math/abs (double (- o base))) (:settle-band cfg)))
                      samples (if moved?
                                (conj (filterv #(>= (first %) (- t (:settle-hold cfg))) (:samples st)) [t o])
                                [])
                      os      (map second samples)
                      steady? (and moved? (seq samples)
                                   (>= (- t (ffirst samples)) (* 0.9 (:settle-hold cfg)))
                                   (<= (- (apply max os) (apply min os)) (* 2 (:settle-band cfg))))]
                  (cond-> (assoc st :base base :moved moved? :samples samples)
                    steady? (assoc :done (max 0.0 (- t (:settle-hold cfg) (:since st))))
                    (and (not moved?) (> (- t (:since st)) (:settle-give-up cfg))) (assoc :none true)))))
        ;; per-type counts, one sample a second, for the little graph
        hist (if (>= (- t (:history-at b 0.0)) 1.0)
               (vec (take-last (:count-history cfg) (conj (:history b []) (:per-type r))))
               (:history b []))]
    (cond-> (assoc b :reading r :readings-at t :held (if done? 0.0 held) :settle st
                   ;; a type that has died out ends the run: pause and offer a way back
                   :mode (if (and (= :live (:mode b)) (some zero? (:per-type r))) :lost (:mode b))
                   :history hist :history-at (if (identical? hist (:history b)) (:history-at b 0.0) t))
      done? (as-> b (-> (update b :goal inc)
                        (assoc :unlocked (into unlocked (:unlocks g)))
                        (assoc :just-done [(:name g) t]))
              (goal-food cfg b g t)))))

(defn- compare-ghost
  "When the old run has a frame for this very moment, measure how far the
  new run has drifted from it."
  [cfg b]
  (let [gh (first (:ghost b))
        w  (:world b)]
    (if (and gh (< (Math/abs (double (- (:t gh) (sim/clock w)))) 1e-9))
      (assoc b :divergence (gauges/divergence (gauges/occupancy (:snap gh) (:divergence-bins cfg))
                                              (gauges/occupancy w (:divergence-bins cfg))))
      b)))

(defn advance
  "Run the dish for one animation frame ((:steps-per-frame cfg) steps),
  unless it's paused."
  [cfg b]
  (if-not (= :live (:mode b))
    b
    (let [b (reduce (fn [b _] (step-once cfg b)) b (range (:steps-per-frame cfg)))
          b (compare-ghost cfg (ghost-at b))
          b (update b :store #(min (:store-max cfg) (+ % (* (:store-regen cfg) (:dt cfg) (:steps-per-frame cfg)))))]
      (if (>= (- (sim/clock (:world b)) (:readings-at b)) 0.25) (read-now cfg b) b))))

(defn- note-change
  "Remember a change you made: it's logged for replay, it ends any replay
  of the old run, and the gauges mark where they stood."
  [cfg b input]
  (let [t (sim/clock (:world b))
        input (assoc input :t t)]
    (-> (apply-input cfg b input)
        (update :log conj input)
        (assoc :pending [])
        (assoc :mark {:t t :reading (:reading b)})
        (assoc :settle {:since t :samples []}))))

;; ---------------------------------------------------------------------------
;; Moves

(defn read-any
  "A lever's value in genome `g`, the drive dial included."
  [g lever]
  (if (= lever [:drive]) (:drive g) (levers/read-lever g lever)))

(defn lever-open?
  "Whether `lever` can be moved with the goals reached so far (`unlocked`),
  as the page's controls allow: rows, columns, self and drive from the
  start, cohesion and spread with Stick together, chase with Reach the
  food, and single squares of the matrix with Split in two."
  [unlocked [kind]]
  (case kind
    (:row :col :self :drive) true
    (:cohesion :spread)      (contains? unlocked :cohesion)
    :chase                   (contains? unlocked :chase)
    :cell                    (contains? unlocked :cells)
    false))

(defn moved
  "Genome `g` with each lever in `moves` ({lever value}) set, and what that
  costs: each lever's change priced on its own."
  [cfg g moves]
  (reduce (fn [[g cost] [lever v]]
            [(if (= lever [:drive])
               (sim/clamp-genome (assoc g :drive v))
               (levers/set-lever g lever v))
             (+ cost (levers/cost cfg (- v (read-any g lever))))])
          [g 0.0] moves))

(defn pull-levers
  "Move several levers at once ({lever value}), paying for each change.
  Nil if the dish is paused or the store can't pay."
  [cfg b moves]
  (let [g         (:genome b)
        [g' cost] (moved cfg g moves)]
    (when (and (= :live (:mode b)) (>= (:store b) cost))
      (-> (note-change cfg b {:genome g'})
          (update :store - cost)
          (assoc :undo {:t (clock b) :prev g :cost cost})))))

(defn undo
  "Take back the last lever change, with a refund, if it was made in the
  last (:refund-window cfg) seconds. Nil if not."
  [cfg b]
  (let [{:keys [prev cost t]} (:undo b)]
    (when (and prev (<= (- (clock b) t) (:refund-window cfg)))
      (-> (note-change cfg b {:genome prev})
          (update :store #(min (:store-max cfg) (+ % cost)))
          (assoc :undo nil)))))

;; ---------------------------------------------------------------------------
;; The four moves: fewer controls, each with one job you can see.
;; - Gather: each colour keeps to its own kind and the pulls between
;;   colours are about zero (cohesion and spread from (:gather cfg)), so
;;   the mist forms clumps.
;; - Settle: every pull made mutual (the matrix made symmetric). Mutual
;;   pulls can't keep anything moving, so whatever has formed comes to rest.
;; - Tilt: the lopsided part, round the cycle 1→2→3 (the chase lever).
;;   Clumps spin and swim; tilted the other way, they turn the other way.
;; - Kick: every pull inside out for a moment, which scatters the clumps;
;;   they re-form, mixed differently.
;; Gather, Settle and Tilt reach every cell at once (sim/shift-genes!)
;; instead of over the few seconds a lever takes. (Heat, every cell
;; jostled at random, was tried too: clumps shrugged it off.)

(defn settled
  "Genome `g` with every pull between its own types made mutual: each pair
  meets halfway."
  [g]
  (let [m (:within g)]
    (sim/clamp-genome
     (assoc g :within (mapv (fn [i] (mapv (fn [j] (* 0.5 (+ (get-in m [i j]) (get-in m [j i]))))
                                          (range 3)))
                            (range 3))))))

(defn gathered
  "Genome `g` with cohesion and spread set to (:gather cfg)."
  [cfg g]
  (let [{:keys [cohesion spread]} (:gather cfg)]
    (-> g (levers/set-lever [:cohesion] cohesion) (levers/set-lever [:spread] spread))))

(defn- moved-genome [cfg g [kind v]]
  (case kind
    :gather (gathered cfg g)
    :settle (settled g)
    :tilt   (levers/set-lever g [:chase] v)
    nil))

(defn move-cost
  "What `move` ([:gather], [:settle], [:tilt v] or [:kick]) costs on bench
  `b`: the first three are priced like levers, by how far they move the
  matrix; Kick costs a fixed amount."
  [cfg b move]
  (let [g (:genome b)]
    (if-let [g' (moved-genome cfg g move)]
      (levers/cost cfg (* 3.0 (sim/genome-distance g g')))
      (:kick-cost cfg))))

(defn make-move
  "Make `move` ([:gather], [:settle], [:tilt v] or [:kick]). Nil if the
  dish is paused or the store can't pay."
  [cfg b move]
  (let [cost (move-cost cfg b move)
        g'   (moved-genome cfg (:genome b) move)]
    (when (and (= :live (:mode b)) (>= (:store b) cost))
      (-> (note-change cfg b (if g' {:genome g' :hurry true} {:kick true}))
          (update :store - cost)
          (assoc :undo nil)))))

(defn kicking
  "Seconds left of a kick on bench `b`, or nil."
  [b]
  (let [left (- (or (:kick-until b) -1.0) (clock b))]
    (when (pos? left) left)))

(defn scents-ready
  "How many scent drops you can make right now: (:scent-charges cfg), less
  each one dropped in the last (:scent-recharge cfg) seconds of dish time."
  [cfg b]
  (let [now (clock b)]
    (max 0 (- (:scent-charges cfg)
              (count (filter #(and (> % (- now (:scent-recharge cfg))) (<= % now)) (:scent-uses b)))))))

(defn scent
  "Drop a scent at [x y]. Nil if paused or no drop is ready."
  [cfg b [x y]]
  (when (and (= :live (:mode b)) (pos? (scents-ready cfg b)))
    (let [now (clock b)]
      (-> (note-change cfg b {:scent [x y]})
          (update :scent-uses #(conj (filterv (fn [u] (> u (- now 30))) (or % [])) now))))))

(defn tool-left
  "How many uses of :add or :turn this dish has left."
  [cfg b tool]
  (- (get cfg (if (= tool :add) :add-uses :turn-uses)) (get-in b [:tools-used tool] 0)))

(defn tool-cost [cfg tool] (get cfg (if (= tool :add) :add-cost :turn-cost)))

(defn use-tool
  "Use the armed tool ((:tool b), [:add t] or [:turn t]) at [x y]: pay, use
  one up, and go back to scent. Nil if paused, used up or unaffordable."
  [cfg b [x y]]
  (let [[tool ty] (:tool b)
        cost (tool-cost cfg tool)]
    (when (and tool (= :live (:mode b)) (pos? (tool-left cfg b tool)) (>= (:store b) cost))
      (-> (note-change cfg b {tool [x y ty]})
          (update :store - cost)
          (update-in [:tools-used tool] (fnil inc 0))
          (assoc :tool nil)))))

(defn herd
  "One relay drop of a herd: the biggest colony not yet near the nearest of
  `targets` ([[x y] ...]) gets a scent just ahead of it, on the side toward
  that target, so it drifts there. Called every half second or so, with
  the same scent drops a tap uses, it gathers clumps that never feel each
  other (a cell feels others only within (:r-max cfg), so clumps stop
  growing at fifty or sixty cells unless something brings them together).
  The bench unchanged when every colony is there or no drop is ready."
  [cfg b targets]
  (if (empty? targets)
    b
    (let [near 0.05 lead 0.12
          aim  (fn [{:keys [cx cy]}]
                 (let [[tx ty] (apply min-key (fn [[x y]] (Math/hypot (- x cx) (- y cy))) targets)
                       dx (- tx cx) dy (- ty cy) d (Math/hypot dx dy)]
                   (when (> d near)
                     (let [s (/ (min lead d) d)] [(+ cx (* s dx)) (+ cy (* s dy))]))))
          spot (some aim (sim/colonies (:world b) cfg))]
      (or (and spot (scent cfg b spot)) b))))

(defn rewind
  "Pause and start scrubbing, at the latest frame (or, with `:oldest`, the
  oldest one kept)."
  [b which]
  (if (seq (:frames b))
    (assoc b :mode :scrub :scrub (if (= which :oldest) 0 (dec (count (:frames b)))))
    b))

(defn kill-type!
  "Remove every cell of type `t`, to try losing."
  [b t]
  (let [w (:world b)
        {:keys [types energy]} w]
    (dotimes [i (sim/live-count w)]
      (when (== t (aget types i)) (aset energy i -1.0)))
    b))

(defn resume
  "Carry on from the frame being scrubbed. The changes made after it are
  replayed at the same moments; with :noise? every cell first moves a
  hair's breadth. The old future becomes the ghost."
  [cfg b]
  (let [i  (:scrub b)
        fs (:frames b)
        f  (nth fs i)
        w  (:world b)]
    (sim/restore! w (:snap f))
    (when (:noise? b)
      (let [xs (:xs w) ys (:ys w) e (:replay-noise cfg)]
        (dotimes [c (sim/live-count w)]
          (aset xs c (+ (aget xs c) (* e (- (* 2 (rand)) 1))))
          (aset ys c (+ (aget ys c) (* e (- (* 2 (rand)) 1)))))))
    (-> b
        ;; goals and the count graph go back in time too
        (merge {:kick-until nil}
               (select-keys f [:genome :tuned-at :next-tick :scents :goal :held :unlocked :history :patch-at
                               :kick-until]))
        (assoc :mode :live
               :frames (subvec fs 0 (inc i))
               :ghost (vec (subvec fs (inc i)))
               ;; a change logged at the frame's own moment came after it
               :pending (vec (filter #(>= (:t %) (:t f)) (sort-by :t (:log b))))
               :log (filterv #(< (:t %) (:t f)) (:log b))
               :divergence 0.0
               :settle nil
               :history-at (:t f)
               :mark nil
               :just-done nil
               :readings-at (:t f)
               :steps (* (:snapshot-every cfg) (Math/round (double (/ (:t f) (* (:dt cfg) (:snapshot-every cfg))))))))))

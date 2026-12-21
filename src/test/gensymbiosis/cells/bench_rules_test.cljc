(ns gensymbiosis.cells.bench-rules-test
  "The bench's rules (gensymbiosis.cells.bench), shared by the page and the
  server: energy, locked levers, scents, goals and rewind."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.bench :as rules]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.sim :as sim]))

(def cfg config/bench)

(defn- run [b secs]
  (reduce (fn [b _] (rules/advance cfg b)) b (range (Math/round (/ secs (:dt cfg))))))

(deftest levers-cost-energy
  (let [b  (rules/fresh cfg 3)
        b' (rules/pull-levers cfg b {[:row 0] 0.5})]
    (is (< (:store b') (:store b)) "a change is paid for")
    (is (< (Math/abs (- 0.5 (rules/read-any (:genome b') [:row 0]))) 1e-9))
    (testing "a change the store can't pay for is refused"
      (is (nil? (rules/pull-levers cfg (assoc b :store 0.1) {[:row 0] 1.0}))))
    (testing "and so is any change while paused"
      (is (nil? (rules/pull-levers cfg (assoc b :mode :scrub) {[:row 0] 0.1}))))
    (testing "undo takes it back, with a refund, only soon after"
      (let [u (rules/undo cfg b')]
        (is (= (:genome b) (:genome u)))
        (is (< (Math/abs (- (:store b) (:store u))) 1e-9)))
      (is (nil? (rules/undo cfg (run b' 6)))))))

(deftest levers-unlock-with-goals
  (let [open? #(rules/lever-open? %1 %2)]
    (is (every? #(open? rules/start-unlocked %) [[:row 0] [:col 2] [:self 1] [:drive]]))
    (is (not-any? #(open? rules/start-unlocked %) [[:cohesion] [:spread] [:chase] [:cell 0 1]]))
    (is (open? (conj rules/start-unlocked :cohesion) [:spread]))
    (is (open? (conj rules/start-unlocked :chase) [:chase]))))

(deftest scent-drops-come-back
  (let [b (rules/fresh cfg 3)
        b (reduce #(rules/scent cfg %1 %2) b (repeat 3 [0.5 0.5]))]
    (is (= 3 (count (:scents b))))
    (is (zero? (rules/scents-ready cfg b)))
    (is (nil? (rules/scent cfg b [0.5 0.5])) "a fourth drop waits")
    (is (pos? (rules/scents-ready cfg (run b 2.5))) "until one comes back")))

(deftest sticking-together-plants-the-food
  (let [b (-> (rules/fresh cfg 5)
              (#(rules/pull-levers cfg % {[:row 0] 0.3 [:row 1] 0.3 [:row 2] 0.3}))
              (run 25))]
    (is (= 1 (:goal b)) "Stick together is done")
    (is (contains? (:unlocked b) :cohesion))
    (is (some #(sim/patch? (:world b) cfg %) (range (:food-sources cfg))) "the food patch is planted")))

(deftest a-rewind-replays-exactly
  (let [b0    (run (rules/fresh cfg 8) 2)
        b1    (run (rules/pull-levers cfg b0 {[:col 1] 0.4}) 4)
        after (sim/snapshot (:world b1))
        t     (rules/clock b1)
        ;; back to a frame from before the change, and on again
        i     (last (keep-indexed (fn [i f] (when (< (:t f) 1.5) i)) (:frames b1)))
        b2    (rules/resume cfg (assoc b1 :mode :scrub :scrub i))]
    (is (< (rules/clock b2) 1.5))
    (let [b3 (run b2 (- t (rules/clock b2)))]
      (is (< (Math/abs (- t (rules/clock b3))) 1e-6))
      (is (sim/same-state? (:world b3) after) "the change is replayed at its moment, so the rerun lands in the same place")
      (is (= (:genome b1) (:genome b3))))))

(deftest no-type-starves-below-the-floor
  (let [hungry (assoc cfg :metabolism 40.0)
        b      (reduce (fn [b _] (rules/advance hungry b)) (rules/fresh hungry 5) (range 100))
        counts (gauges/type-counts (:world b) hungry)]
    (is (= [20 20 20] counts) "every type keeps its last cells, resting")
    (is (= :live (:mode b)) "so the run goes on")
    (testing "without a floor they all starve"
      (let [b (reduce (fn [b _] (rules/advance (dissoc hungry :type-floor) b))
                      (rules/fresh (dissoc hungry :type-floor) 5) (range 100))]
        (is (zero? (sim/live-count (:world b))))))))

(deftest goals-say-what-they-still-need
  (let [b (run (rules/fresh cfg 4) 1)
        r (:reading b)]
    (testing "a goal not yet met says why, in words"
      (doseq [g gauges/goals]
        (let [n (gauges/not-yet g r cfg)]
          (when-not ((:test g) r cfg)
            (is (string? n) (str (:name g) " has a hint"))
            (is (< 20 (count n) 200))))))
    (testing "a met goal says nothing"
      (is (nil? (gauges/not-yet (first gauges/goals) (assoc r :order 0.9) cfg))))
    (testing "a whirl too small to count is named as such"
      (let [r' (assoc r :cols [{:n 9 :spin 0.8 :turn 0.01 :rim 0.0 :speed 0.0}
                               {:n 120 :spin 0.1 :turn 0.001 :rim 0.0 :speed 0.0}])]
        (is (re-find #"9-cell colony is whirling" (gauges/not-yet (nth gauges/goals 3) r' cfg)))))))

(deftest herding-gathers-clumps
  (let [g  {:within [[0.5 0.2 0.2] [0.2 0.5 0.2] [0.2 0.2 0.5]] :rival [0.0 0.0 0.0] :drive 0.0}
        ;; a fresh dish each time: a bench's world is changed in place
        b0 #(assoc (rules/fresh cfg 1) :genome g)
        ;; the biggest colony's best share of the cells, from 10 to 30 seconds in
        share (fn [herd?]
                (loop [b (run (b0) 10) i 0 best 0.0]
                  (if (= i 40)
                    best
                    (let [b (run (if herd? (rules/herd cfg b [[0.5 0.5]]) b) 0.5)
                          w (:world b)]
                      (recur b (inc i) (max best (/ (:n (first (sim/colonies w cfg))) (sim/live-count w))))))))]
    (testing "no targets, no change"
      (let [b (b0)] (is (= b (rules/herd cfg b [])))))
    (testing "a drop lands between a colony and its target"
      (let [b (run (b0) 5)
            h (rules/herd cfg b [[0.5 0.5]])
            {:keys [x y]} (last (:scents h))]
        (is (= (inc (count (:scents b))) (count (:scents h))))
        (is (< (Math/hypot (- x 0.5) (- y 0.5)) 0.47))))
    (testing "clumps left alone stay small; herded, one holds a big share of the cells"
      (let [alone (share false) herded (share true)]
        (is (< alone 0.3))
        (is (> herded 0.35))
        (is (> herded (* 1.5 alone)))))))

(deftest the-four-moves-do-what-they-say
  (let [rich  #(assoc % :store 1000.0)
        mv    (fn [b m] (rules/make-move cfg (rich b) m))
        speed #(:speed (:reading %))
        b     (run (mv (rules/fresh cfg 4) [:gather]) 3)]
    (is (< 0.9 (:clumping (:reading b))) "Gather: the mist forms clumps within seconds")
    ;; and let them come to rest before tilting
    (let [b (run b 7)]
      (let [tilted (run (mv b [:tilt 0.5]) 3)]
        (is (< 0.5 (rules/read-any (:genome tilted) [:chase])))
        (is (< (* 4 (speed b)) (speed tilted)) "Tilt: the clumps start moving within seconds")
        (let [settled (run (mv tilted [:settle]) 3)]
        ;; (the genome drifts a little every second after)
          (is (< (Math/abs (double (rules/read-any (:genome settled) [:chase]))) 0.02)
              "Settle: every pull mutual")
          (is (< (* 4 (speed settled)) (speed tilted)) "and they come to rest"))))
    (testing "a move reaches every cell at once"
      (let [w      (:world b)
            gene   #(aget ^doubles (:genes (:world %)) 1)
            before (gene b)
            b'     (mv b [:tilt 0.8])]
        (is (< 0.3 (Math/abs (- (gene b') before))))
        (is (identical? w (:world b')))))
    (testing "a kick turns every pull inside out for a moment"
      (let [k (mv b [:kick])]
        (is (rules/kicking k))
        (is (< (:store k) 1000.0) "and costs energy")
        (is (nil? (rules/kicking (run k 2))))))
    (testing "refused while paused or unaffordable"
      (is (nil? (rules/make-move cfg (assoc b :mode :scrub :store 1000.0) [:kick])))
      (is (nil? (rules/make-move cfg (assoc b :store 0.0) [:kick]))))))

(deftest moves-replay-after-a-rewind
  (let [b0    (run (rules/fresh cfg 8) 2)
        b1    (-> (rules/make-move cfg (assoc b0 :store 1000.0) [:gather])
                  (run 1)
                  (as-> b (rules/make-move cfg b [:kick]))
                  (run 1)
                  (as-> b (rules/make-move cfg b [:tilt 0.6]))
                  (run 2))
        after (sim/snapshot (:world b1))
        t     (rules/clock b1)
        i     (last (keep-indexed (fn [i f] (when (< (:t f) 1.5) i)) (:frames b1)))
        b3    (let [b2 (rules/resume cfg (assoc b1 :mode :scrub :scrub i))]
                (run b2 (- t (rules/clock b2))))]
    (is (sim/same-state? (:world b3) after) "gather, kick and tilt replay at their moments")
    (is (= (:genome b1) (:genome b3)))))

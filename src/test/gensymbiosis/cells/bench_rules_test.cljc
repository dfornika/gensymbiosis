(ns gensymbiosis.cells.bench-rules-test
  "The bench's rules (gensymbiosis.cells.bench), shared by the page and the
  server: energy, locked levers, scents, goals and rewind."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.bench :as rules]
            [gensymbiosis.cells.config :as config]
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

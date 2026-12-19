(ns gensymbiosis.cells.bench-test
  "The bench's pieces: repeatable runs, levers and gauges."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.levers :as levers]
            [gensymbiosis.cells.sim :as sim]))

(def cfg config/bench)
(def g [config/bench-start])
(def scent [[0.3 0.4 1.0]])

(defn- close? [a b] (< (Math/abs (double (- a b))) 1e-9))

(deftest the-same-seed-makes-the-same-dish
  (let [a (sim/make-world cfg g 11)
        b (sim/make-world cfg g 11)
        c (sim/make-world cfg g 12)]
    (dotimes [_ 100] (sim/step! a cfg g scent) (sim/step! b cfg g scent) (sim/step! c cfg g scent))
    (is (sim/same-state? a b))
    (is (not (sim/same-state? a c)))))

(deftest a-restored-snapshot-replays-exactly
  (let [w (sim/make-world cfg g 3)]
    (dotimes [_ 50] (sim/step! w cfg g scent))
    (let [snap (sim/snapshot w)]
      (dotimes [_ 200] (sim/step! w cfg g scent))
      (let [after (sim/snapshot w)]
        (is (not (sim/same-state? after snap)) "the run moved on")
        (sim/restore! w snap)
        (is (sim/same-state? w snap) "restoring brings it back")
        (dotimes [_ 200] (sim/step! w cfg g scent))
        (is (sim/same-state? w after) "and the rerun lands in the same place, bit for bit")
        (testing "a hair's breadth changes the rerun"
          (sim/restore! w snap)
          (aset ^doubles (:xs w) 0 (+ 1e-6 (aget ^doubles (:xs w) 0)))
          (dotimes [_ 200] (sim/step! w cfg g scent))
          (is (not (sim/same-state? w after))))))))

(deftest the-random-numbers-are-in-range
  (let [w (sim/make-world cfg g 5)
        xs (repeatedly 2000 #(sim/rand! w))]
    (is (every? #(and (<= 0.0 %) (< % 1.0)) xs))
    (is (< 0.45 (/ (reduce + xs) 2000) 0.55))))

(deftest levers-read-and-set
  (let [g0 config/bench-start]
    (doseq [lever [[:row 0] [:row 2] [:col 1] [:self 1] [:cohesion] [:spread] [:chase] [:cell 1 2]]]
      (let [g1 (levers/set-lever g0 lever 0.3)]
        (is (close? 0.3 (levers/read-lever g1 lever)) (str lever))))
    (testing "cohesion keeps the overall pull"
      (let [g1 (levers/set-lever g0 [:cohesion] 0.4)]
        (is (close? (levers/read-lever g0 [:spread]) (levers/read-lever g1 [:spread])))))
    (testing "a row lever leaves the other rows alone"
      (let [g1 (levers/set-lever g0 [:row 0] 0.5)]
        (is (= (rest (:within g0)) (rest (:within g1))))))
    (testing "self moves only its own square of the diagonal"
      (let [g1 (levers/set-lever g0 [:self 1] 0.9)]
        (is (= 0.9 (get-in g1 [:within 1 1])))
        (is (= (assoc-in (:within g0) [1 1] 0.9) (:within g1)))))
    (testing "chase makes the matrix lopsided"
      (let [m (:within (levers/set-lever g0 [:chase] 0.4))]
        (is (> (get-in m [0 1]) (get-in m [1 0])))))
    (testing "values stay in range"
      (is (every? #(<= -1.0 % 1.0) (flatten (:within (levers/set-lever g0 [:spread] -5)))))))
  (testing "small changes are nearly free, big ones cost more than their size"
    (is (< (levers/cost cfg 0.05) 0.1))
    (is (> (levers/cost cfg 1.0) (* 2 (levers/cost cfg 0.5))))))

(deftest gauges-read-a-dish
  (let [w (sim/make-world cfg g 9)]
    (dotimes [_ 300] (sim/step! w cfg g))
    (let [r (gauges/read-dish w cfg)]
      (is (= (sim/live-count w) (:n r) (reduce + (:occ r))))
      (is (<= 0.0 (:order r) 1.0))
      (is (<= 0.0 (:clumping r) 1.0))
      (is (<= 0 (:colonies r)))))
  (testing "order: an even spread is 0, one spot is 1"
    (is (close? 0.0 (gauges/order [5 5 5 5])))
    (is (close? 1.0 (gauges/order [20 0 0 0]))))
  (testing "divergence: same is 0, apart is 1"
    (is (close? 0.0 (gauges/divergence [1 2 3] [2 4 6])))
    (is (close? 1.0 (gauges/divergence [4 0] [0 4])))))

(deftest counts-per-type
  (let [w (sim/make-world cfg g 4)
        r (gauges/read-dish w cfg)]
    (is (= 3 (count (:per-type r))))
    (is (= (sim/live-count w) (reduce + (:per-type r))))))

(deftest colonies-find-groups
  (let [w (sim/make-world (assoc cfg :start-per-side 12) g 1)]
    ;; two tight groups of six far apart
    (dotimes [i 12]
      (aset ^doubles (:xs w) i (+ (if (< i 6) 0.3 0.7) (* 0.005 (mod i 6))))
      (aset ^doubles (:ys w) i 0.5))
    (let [cs (sim/colonies w cfg)]
      (is (= [6 6] (mapv :n cs))))))

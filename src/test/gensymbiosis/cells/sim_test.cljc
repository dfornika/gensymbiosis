(ns gensymbiosis.cells.sim-test
  "The cell dish's simulation, on the JVM and in Node."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.sim :as sim]))

(def cfg config/config)
(def sides [config/your-start config/rival-ideal])

(defn- finite? [x] (and (number? x) (== x x) (< (Math/abs (double x)) 1e9)))

(deftest the-force-law
  (testing "everything repels up close, the bump follows the attraction, nothing past r-max"
    (is (< (sim/force-kernel 0.1 1.0 0.3) 0.0))
    (is (< (sim/force-kernel 0.1 -1.0 0.3) 0.0))
    (is (> (sim/force-kernel 0.65 0.8 0.3) 0.0))
    (is (< (sim/force-kernel 0.65 -0.8 0.3) 0.0))
    (is (zero? (sim/force-kernel 1.2 1.0 0.3)))))

(deftest genomes-build-the-full-matrix
  (let [m (sim/target-matrix cfg sides)
        at (fn [i j] (aget ^doubles m (+ (* 6 i) j)))]
    (is (== (at 0 1) (get-in config/your-start [:within 0 1])))
    (is (== (at 4 5) (get-in config/rival-ideal [:within 1 2])))
    (testing "every rival type gets the side's rival row"
      (is (== (at 2 3) (at 2 5) (get-in config/your-start [:rival 2])))
      (is (== (at 3 0) (get-in config/rival-ideal [:rival 0]))))))

(deftest drift-and-retuning
  (let [g  config/your-start
        d  (sim/drift-genome g 0.5 1.0)
        vs (concat (flatten (:within d)) (:rival d))]
    (is (pos? (sim/genome-distance g d)) "drift moves the genome")
    (is (every? #(<= -1.0 % 1.0) vs) "and keeps it in range")
    (is (= (:drive g) (:drive d)) "the drive dial doesn't drift")
    (is (< (sim/genome-distance (sim/tune-toward d g 0.5) g) (sim/genome-distance d g))
        "tuning moves it back")
    (is (< (sim/drift-rate cfg 0) (sim/drift-rate cfg 60) (sim/drift-rate cfg 600))
        "the longer it's left alone, the faster it drifts")
    (is (== (sim/drift-rate cfg 600) (:drift-max cfg)))))

(deftest a-dish-runs
  (let [w (sim/make-world cfg sides)]
    (is (= [(:start-per-side cfg) (:start-per-side cfg)] (sim/side-counts w cfg)))
    (dotimes [_ 500] (sim/step! w cfg sides))
    (let [n (sim/live-count w)
          {:keys [xs ys]} w]
      (is (< 0 n (:cap w)) "cells live, below the cap")
      (is (every? #(<= % (:side-cap cfg)) (sim/side-counts w cfg)))
      (is (every? (fn [i]
                    (let [x (aget ^doubles xs i) y (aget ^doubles ys i)
                          dx (- x 0.5) dy (- y 0.5)]
                      (and (finite? x) (finite? y)
                           (<= (Math/sqrt (+ (* dx dx) (* dy dy))) (+ 1e-9 (:dish-radius cfg))))))
                  (range n))
          "every cell is somewhere real, inside the dish")
      (is (pos? (reduce + (:eaten (sim/tally w)))) "cells found food")
      (is (== 100 (Math/round (* 10 (sim/clock w))))))))

(deftest without-food-everyone-starves
  (let [cfg (assoc cfg :food-regen 0.0 :start-energy 1.0)
        w   (sim/make-world cfg sides)]
    (dotimes [f (:food-sources cfg)] (aset ^doubles (get-in w [:food :stock]) f 0.0))
    (dotimes [_ 500] (sim/step! w cfg sides))
    (is (zero? (sim/live-count w)))
    (let [{:keys [starved lonely born]} (sim/tally w)]
      (is (== (* 2 (:start-per-side cfg)) (+ (reduce + starved) (reduce + lonely))))
      (is (zero? (reduce + born))))))

(deftest full-cells-divide-up-to-the-cap
  (let [cfg (assoc cfg :start-energy 30.0 :side-cap 150 :metabolism 0.0
                   :lonely-cost 0.0 :crowd-cost 0.0)
        w   (sim/make-world cfg sides)]
    (sim/step! w cfg sides)
    (is (= [150 150] (sim/side-counts w cfg)))
    (is (pos? (first (:born (sim/tally w)))))))

(deftest genes-follow-the-genome
  (let [w      (sim/make-world cfg sides)
        pulled (assoc-in config/your-start [:within 0 0] -1.0)
        sides' [pulled config/rival-ideal]
        gene0  #(aget ^doubles (:genes w) 0)]
    (is (== (gene0) (get-in config/your-start [:within 0 0])) "cell 0 is your type 0")
    (sim/step! w cfg sides')
    (is (> (gene0) -0.9) "not at once")
    (dotimes [_ 1000] (sim/step! w cfg sides'))
    (is (or (zero? (sim/live-count w))
            (not= 0 (aget ^ints (:types w) 0))
            (< (gene0) -0.9))
        "but after a while")))

(ns gensymbiosis.life.bloom-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.life.bloom :as bloom]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(deftest a-bloom-grows-and-can-be-grazed
  (let [f (bloom/seed)]
    (is (= (* bloom/size bloom/size) (count f)))
    (is (< 50 (bloom/mass f) 400) "three patches of noise")
    ;; Now and then a random seed dies out, as patterns like this can, so
    ;; take the first of a few seeds that lives; nearly every one does.
    (let [grown (->> (cons f (repeatedly bloom/seed))
                     (take 8)
                     (map #(nth (iterate bloom/step %) 300))
                     (filter #(pos? (bloom/mass %)))
                     first)]
      (is (some? grown) "a bloom survives")
      (is (every? #(<= 0.0 % 1.0) grown))
      (is (< 100 (bloom/mass grown) 400) "it settles at about a fifth of the field")
      (is (< (Math/abs (- (bloom/mass (bloom/graze grown 50)) (- (bloom/mass grown) 50))) 1e-6))
      (is (zero? (bloom/mass (bloom/graze grown 1e9))) "it can't go below empty")
      (is (re-matches #"[0-9a-f]{1024}" (bloom/picture grown))))))

(deftest a-world-can-grow-its-food-in-a-bloom
  (let [w (world/create)]
    (world/tick! w)
    (is (nil? (:field (world/state w))) "no bloom unless asked")
    (world/set-params! w {:bloom 1.4 :graze 0.03})
    (dotimes [_ 5] (world/tick! w))
    (let [s (world/state w)
          c (world/census w)]
      (is (= (* bloom/size bloom/size) (count (:field s))))
      (is (number? (:bloom c)))
      (is (pos? (:eaten s)))
      (testing "the food is made from the bloom, not the nutrients setting"
        (world/set-params! w {:nutrients 0})
        (world/tick! w)
        (is (pos? (:eaten (world/state w))))))
    (world/set-params! w {:bloom 0})
    (world/tick! w)
    (is (nil? (:field (world/state w))) "and it goes when switched off")))

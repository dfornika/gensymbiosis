(ns gensymbiosis.life.rng-test
  "Seeded luck, on the JVM and in the browser."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.rng :as rng]))

(defn- draws [seed]
  (rng/with-seed seed
    #(vec (concat (repeatedly 5 rng/rand)
                  (repeatedly 5 (fn [] (rng/rand-int 1000)))
                  [(rng/rand-nth [:a :b :c :d :e :f])]
                  (rng/shuffle (range 10))))))

(deftest the-same-seed-gives-the-same-luck
  (is (= (draws 42) (draws 42)))
  (is (not= (draws 42) (draws 43))))

(deftest draws-stay-in-range
  (rng/with-seed 7
    (fn []
      (let [xs (repeatedly 500 rng/rand)
            ks (repeatedly 500 #(rng/rand-int 6))]
        (is (every? #(and (<= 0 %) (< % 1)) xs))
        (is (= #{0 1 2 3 4 5} (set ks)) "every face comes up")
        (is (every? #(< % 10) (repeatedly 50 #(rng/rand 10))))))))

(deftest shuffle-keeps-every-item
  (rng/with-seed 1
    (fn []
      (let [s (rng/shuffle (range 20))]
        (is (vector? s))
        (is (= (range 20) (sort s)))
        (is (not= (range 20) s))
        (is (= [] (rng/shuffle [])))
        (is (= [:x] (rng/shuffle [:x])))))))

(deftest unseeded-is-ordinary-luck
  (testing "with nothing bound, the draws still behave"
    (is (nil? rng/*rng*))
    (is (< (rng/rand 5) 5))
    (is (#{:a :b} (rng/rand-nth [:a :b])))
    (is (= #{1 2 3} (set (rng/shuffle [1 2 3]))))))

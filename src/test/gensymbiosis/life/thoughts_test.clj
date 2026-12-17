(ns gensymbiosis.life.thoughts-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.thoughts :as thoughts]))

(deftest thoughts-come-from-what-is-true
  (let [hungry {:id 7 :energy 1 :age 100 :parent 3}
        sick   {:id 8 :energy 10 :age 100 :parent 3 :infection {:virus 9}}]
    (testing "hungry robots think about food, and well ones don't"
      (is (some #(str/includes? % "#food#") (thoughts/candidates hungry [])))
      (is (not-any? #(str/includes? % "Hungry") (thoughts/candidates {:id 1 :energy 15} []))))
    (testing "an infection is noticed"
      (is (some #(str/includes? % "virus") (thoughts/candidates sick []))))
    (testing "traits add lines"
      (is (some #(str/includes? % "strangers") (thoughts/candidates {:id 1} ["wary"]))))
    (testing "every line is filled in, and the same turn says the same thing"
      (doseq [n (range 40)]
        (let [t (thoughts/thought hungry ["a big eater"] n)]
          (is (string? t))
          (is (not (str/includes? t "#")))
          (is (= t (thoughts/thought hungry ["a big eater"] n))))))
    (testing "turns move on to other thoughts"
      (is (< 1 (count (set (map #(thoughts/thought sick ["wary"] %) (range 20)))))))))

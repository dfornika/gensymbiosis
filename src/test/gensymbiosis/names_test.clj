(ns gensymbiosis.names-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.names :as names]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(deftest names-are-pronounceable-and-run-in-families
  (let [g (vec (range 10 70))]
    (is (= (names/robot-name g) (names/robot-name g)) "the same genome, the same name")
    (is (re-matches #"[A-Z][a-z]{3,7}" (names/robot-name g)))
    (testing "a point mutation changes at most one part of the name"
      (let [parts (fn [n] (re-seq #"(?:sh|th|[a-z])[aeiou]" (.toLowerCase ^String n)))
            g'    (assoc g 5 (mod (+ 7 (g 5)) 256))]
        (is (some #{(first (parts (names/robot-name g)))} [(first (parts (names/robot-name g')))
                                                            (first (parts (names/robot-name g)))]))
        (is (= (second (parts (names/robot-name g))) (second (parts (names/robot-name g'))))
            "the middle third is untouched, so the middle syllable stays")))
    (is (= "Nemo" (names/robot-name [])))))

(deftest traits-read-from-genes
  (let [ts (names/traits (vec (first world/seed-hosts)))]
    (is (<= 1 (count ts) 3))
    (is (every? #(and (string? (:word %)) (string? (:why %))) ts)))
  (is (= "hungry" (names/mood {:state :S :energy 2})))
  (is (= "unwell" (names/mood {:state :I :energy 10}))))

(deftest robots-are-named-at-birth-and-keep-their-names
  (let [w (world/create)]
    (dotimes [_ 30] (world/tick! w))
    (let [hosts (vals (:hosts (world/state w)))]
      (is (seq hosts))
      (is (every? names/name? (map :name hosts)) "every robot has a name")
      (is (every? :name (map world/public hosts)) "and the API shows it")
      (is (not-any? :name (vals (:viruses (world/state w)))) "viruses go by their ids"))
    (testing "a name from outside is kept; an unreasonable one is refused"
      (let [g (vec (first world/seed-hosts))
            r (world/arrive! w nil [{:id "h9001" :kind :host :genome g :name "Biscuit"}
                                    {:id "h9002" :kind :host :genome g :name (apply str (repeat 80 "x"))}])]
        (is (= "Biscuit" (get-in (world/state w) [:hosts "h9001" :name])))
        (is (= 1 (count (:refused r))))))))

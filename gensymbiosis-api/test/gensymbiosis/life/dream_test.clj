(ns gensymbiosis.life.dream-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.dream :as dream]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.world :as world]))

(def ms dna/default-macros)

(deftest a-word-is-learnt-and-means-the-same
  (let [gs   (mapv #(dna/mutate % 0.5) (take 12 (cycle (vals modules/host-genomes))))
        best (dream/best gs ms)]
    (is (some? best) "the starters share runs worth a word")
    (is (pos? (:gain best)))
    (is (>= (:genomes best) 3))
    (let [m   {:name 'dream-test :bytes (:bytes best)}
          ms' (assoc ms 5 m)]
      (doseq [g gs]
        (let [c (dream/compress g ms 5 (:bytes best))]
          (is (<= (count c) (count g)))
          (is (= (dna/proteins g ms) (dna/proteins c ms')) "it makes the same proteins")
          ;; A mutant may already carry the new word's byte (unknown until
          ;; now); writing the word out would spell that one out too.
          (when (zero? (dream/uses g ms' 5))
            (is (= (vec g) (dream/inline c ms' 5)) "and written out it's the genome it was")))))))

(deftest a-word-can-have-a-hole
  (let [gs   (for [n [22 30 18 25]] (dna/assemble [(list 'program '(ld energy) (list 'cmpi n) '(blt 2) '(ldi 1) '(st divide))]))
        best (dream/best gs ms {:min-genomes 3 :min-gain 1})]
    (is (= 1 (dream/holes (:bytes best))) "the operand that differs is left open")
    (let [ms' (assoc ms 6 {:name 'dream-hole :bytes (:bytes best)})]
      (doseq [g gs]
        (is (= (dna/proteins g ms) (dna/proteins (dream/compress g ms 6 (:bytes best)) ms')))))))

(deftest worlds-dream-at-nightfall
  (let [w (world/create)]
    (dotimes [_ 191] (world/tick! w))
    (is (not (world/night? (world/state w))))
    (let [before (world/state w)]
      (world/tick! w)
      (let [s (world/state w)]
        (is (world/night? s))
        (is (= 1 (count (:dreams s))) "it dreamt once")
        (when-let [nm (:learnt (first (:dreams s)))]
          (is (= nm (:name (val (first (world/words s))))))
          (is (re-find #"^dream" (name nm)) "with a gensym'd name"))))
    (testing "a dream changes no one"
      (let [s  (world/state w)
            s' (world/dream s)]
        (doseq [[id h] (:hosts s')]
          (is (= (:proteins (get-in s [:hosts id])) (:proteins h)))
          (is (<= (count (:genome h)) (count (get-in s [:hosts id :genome])))))))))

(deftest forgetting-and-leaving-write-words-out
  (let [w (world/create)]
    (dotimes [_ 200] (world/tick! w))
    (let [s     (world/state w)
          slots (keys (world/words s))]
      (when (seq slots)
        (let [said? (fn [s g] (some #(and (= 'macro (:op %)) ((set slots) (:id %))) (dna/decode g (world/macros s))))
              h     (first (filter #(said? s (:genome %)) (vals (:hosts s))))]
          (when h
            (is (not (said? s (:genome (world/plain-spoken s h)))) "a robot leaving says its words in full")
            (is (= (:proteins h) (:proteins (world/read-organism s (world/plain-spoken s h))))))
          (let [s' (reduce world/forget s slots)]
            (is (empty? (world/words s')))
            (doseq [[id h] (:hosts s')]
              (is (= (:proteins (get-in s [:hosts id])) (:proteins h)) "forgetting changes no one"))))))))

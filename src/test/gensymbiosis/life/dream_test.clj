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

(deftest a-word-copied-means-the-same-until-it-drifts
  (let [w (world/create)]
    (dotimes [_ 200] (world/tick! w))
    (let [s     (world/state w)
          [slot m] (first (world/words s))]
      (when slot
        (let [[s' note] (world/copy-word s slot 1)
              copy (:slot note)
              ms' (world/macros s')]
          (is (= (str (:name m)) (:copied note)))
          (is (= (:name m) (get-in ms' [copy :copy-of])))
          (is (= (:bytes m) (get-in ms' [copy :bytes])) "the copy means the same")
          (doseq [[id h] (:hosts s')]
            (is (= (:proteins (get-in s [:hosts id])) (:proteins h)) "so nobody changes"))
          (is (= (:moved note) (count (filter #(pos? (dream/uses (:genome %) ms' copy)) (vals (:hosts s'))))))
          (is (nil? (second (world/drift-word s' slot))) "the original never drifts")
          (let [[s'' d] (world/drift-word s' copy)
                ms''    (world/macros s'')]
            (is (= (:as note) (:drifted d)))
            (is (= (:bytes m) (get-in ms'' [slot :bytes])) "the original is as it was")
            (is (= (:to d) (nth (get-in ms'' [copy :bytes]) (:at d))))
            (is (< (:to d) dna/macro-base))
            (doseq [[id h] (:hosts s'')
                    :when (zero? (dream/uses (:genome h) ms'' copy))]
              (is (= (:proteins (get-in s' [:hosts id])) (:proteins h)) "only the copy's speakers can change"))))))))

(deftest paralogs-happen-at-their-rates
  (let [w (world/create)]
    (world/set-params! w {:paralogs 1 :word-drift 1})
    (dotimes [_ 600] (world/tick! w))
    (let [s (world/state w)]
      (when (seq (world/words s))
        (is (some :copied (:dreams s)) "a word was copied")
        (is (some :drifted (:dreams s)) "and a copy drifted")))))

(deftest fantasies-are-tried-and-the-best-may-walk-out
  (let [s (world/state (world/create))
        g (:genome (first (vals (:hosts s))))]
    (is (vector? (world/fantasy s g)))
    (is (= s (world/dream-world s)) "off by default")
    (let [s' (world/dream-world (assoc-in s [:params :fantasies] 4))
          d  (last (:dreams s'))]
      (is (= 4 (:fantasies d)))
      (is (number? (:best d)))
      (is (= (some? (:walked-out d)) (boolean (:out d))))
      (is (= (:viruses s) (:viruses s')) "the dream world leaves the real one's viruses alone")
      (if (:out d)
        (do (is (= (inc (count (:hosts s))) (count (:hosts s'))))
            (is (= 1 (:dreamt (world/census-of s'))))
            (is (some? (:dreamt (world/public (get-in s' [:hosts (:walked-out d)]))))))
        (is (= (:hosts s) (:hosts s')) "nobody new")))))

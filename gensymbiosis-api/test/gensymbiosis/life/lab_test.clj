(ns gensymbiosis.life.lab-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.life.modules :as modules]))

(def tinker (:tinker modules/host-genomes))

(deftest annotation-finds-the-genes
  (let [fs (lab/annotate tinker)]
    (is (seq fs))
    (is (every? #(< (:from %) (:to %)) fs))
    (is (some #(re-find #"reproduction" (:function %)) fs))
    (is (some #(re-find #"movement|body|receptor" (:function %)) fs))))

(deftest sketches-tell-near-from-far
  (let [s  (lab/sketch tinker)
        m  (lab/sketch (update (vec tinker) 10 bit-xor 1))
        far (lab/sketch (:worm modules/virus-genomes))]
    (is (= 0.0 (lab/distance s s)))
    (is (< (lab/distance s m) (lab/distance s far)))
    (is (<= 0.0 (lab/distance s far) 1.0))))

(deftest alignment-lines-up-a-genome-with-itself
  (let [al (lab/align tinker tinker)]
    (is (= (* 3 (count tinker)) (:score al)))
    (is (= 1.0 (:identity al)))
    (is (= [0 (count tinker)] (:a al))))
  (testing "a synonym scores almost as well as the same byte"
    (let [b (first (filter #(and (not= % 16) (= (dna/opcode %) (dna/opcode 16))) (range 256)))]
      (when b (is (= 2 (lab/score 16 b))))))
  (testing "the text has three lines"
    (is (= 3 (count (clojure.string/split-lines
                     (lab/alignment-text tinker tinker (lab/align tinker tinker))))))))

(deftest search-ranks-the-closest-first
  (let [db (concat [{:id "same" :genome tinker}
                    {:id "mutant" :genome (dna/mutate tinker 3)}]
                   (for [[k g] modules/host-genomes :when (not= k :tinker)] {:id (name k) :genome g}))
        hits (lab/search tinker db)]
    (is (= "same" (:id (first hits))))
    (is (some #(= "mutant" (:id %)) hits))
    (is (apply >= (map :score hits)))))

(deftest parasites-cant-copy-themselves
  (let [mods gensymbiosis.life.modules/virus-genomes
        macros (merge dna/default-macros (gensymbiosis.life.modules/virus-macros :phage))]
    (is (lab/replicator? (dna/proteins (:worm mods))))
    (is (lab/replicator? (dna/proteins (:rootkit mods))))
    (is (lab/replicator? (dna/proteins (:phage mods) macros)) "the phage's macro makes virions")
    (is (not (lab/replicator? (dna/proteins (:satellite mods)))) "the satellite is only a coat")))

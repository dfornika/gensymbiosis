(ns gensymbiosis.ui.dream-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.dream :as dream]
            [gensymbiosis.life.modules :as modules]))

(deftest the-page-reads-learnt-words-the-same
  (let [ms   dna/default-macros
        gs   (vec (take 9 (cycle (vals modules/host-genomes))))
        best (dream/best gs ms)
        ms'  (assoc ms 4 {:name 'dream-ui :bytes (:bytes best)})]
    (is (some? best))
    (doseq [g gs]
      (let [c (dream/compress g ms 4 (:bytes best))]
        (is (= (dna/proteins g ms) (dna/proteins c ms')))
        (is (= (vec g) (dream/inline c ms' 4)))))))

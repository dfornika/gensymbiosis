(ns gensymbiosis.ui.genome-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.ui.genome :as genome]
            [gensymbiosis.ui.lab]))

(deftest picking-a-byte-finds-its-gene
  (let [genes [{:from 2 :to 5} {:from 8 :to 10}]]
    (is (nil? (genome/gene-at genes 0)))
    (is (= 0 (genome/gene-at genes 2)))
    (is (= 0 (genome/gene-at genes 4)))
    (is (nil? (genome/gene-at genes 5)))
    (is (= 1 (genome/gene-at genes 9)))))

(deftest every-class-has-a-colour-and-a-label
  (doseq [[k] lab/gene-classes]
    (is (string? (genome/colours k)))
    (is (string? (genome/class-label k)))))

(deftest the-ribosome-builds-proteins-as-it-reads
  (let [bytes (dna/assemble '[nop start (coat 3) (map (+ 2)) stop])
        genes (:genes (lab/genome-map bytes))
        at    #(genome/built-so-far bytes genes dna/default-macros %1 %2)]
    (is (= {:gene nil :proteins []} (at 0 1)) "outside a gene, nothing")
    (is (= [] (:proteins (at 1 1))) "the start opens the gene")
    (is (= '[(coat 3)] (:proteins (at 2 2))))
    (is (= '[(coat 3) (map (+ 2))] (:proteins (at 4 2))))
    (is (= 0 (:gene (at 4 2))))))

(deftest every-note-of-the-tune-knows-its-bytes
  (let [g (dna/assemble '[start (coat 3) stop])
        notes (gensymbiosis.ui.lab/score g dna/default-macros)]
    (is (= [[0 1] [1 2] [3 1]] (map (juxt :at :n) notes)))))

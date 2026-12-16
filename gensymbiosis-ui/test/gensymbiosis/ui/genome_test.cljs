(ns gensymbiosis.ui.genome-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.ui.genome :as genome]))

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

(ns gensymbiosis.ui.lab-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as life-lab]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.ui.lab :as lab]))

(deftest firmware-text-goes-both-ways
  (doseq [[_ g] (concat modules/host-genomes modules/virus-genomes)]
    (let [back (lab/read-text (lab/genome-text g dna/default-macros) dna/default-macros)]
      (is (= (dna/proteins g) (dna/proteins back))))))

(deftest bad-firmware-says-so
  (is (:error (lab/read-text "[(oops" dna/default-macros)))
  (is (= [4 12] (lab/read-text "04 0c" dna/default-macros))))

(deftest the-bench-library-runs-in-the-browser-too
  (let [g (:tinker modules/host-genomes)]
    (is (= (* 3 (count g)) (:score (life-lab/align g g))))
    (is (seq (life-lab/annotate g)))))

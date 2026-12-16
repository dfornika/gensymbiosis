(ns gensymbiosis.ui.lab-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as life-lab]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.ui.binding]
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

(deftest the-bench-reads-in-the-worlds-code
  (let [ochre (dna/reassignments 1)
        g     [4 148 3 12]]
    (is (= "[start\n (coat 3)\n stop]" (lab/genome-text g dna/default-macros ochre)))
    (is (= g (lab/read-text "[start (coat 3) stop]" dna/default-macros ochre))
        "and assembles a coat with a byte the world reads as one")
    (is (= [4 144 3 12] (lab/read-text "[start (coat 3) stop]" dna/default-macros)))))

(deftest firmware-as-music
  (let [g  (dna/assemble '[nop start (map inc) (coat 3) stop nop])
        sc (lab/score g dna/default-macros)]
    (is (= (count (dna/decode g dna/default-macros)) (count sc)) "one note per instruction")
    (is (= ["A2" "E2"] (map :note (filter #(#{"A2" "E2"} (:note %)) sc))) "start and stop are the bass")
    (is (apply < (map :t sc)) "in order")
    (is (= 0.25 (:vel (first sc))) "outside a gene it's quiet")
    (is (= ["16n" "8n" "16n"] (map :dur (lab/score (dna/assemble '[start (coat 3) stop]) dna/default-macros)))
        "an instruction with an operand lasts longer")
    (is (= "G5" (:note (second (lab/score [4 144 3 12] dna/default-macros)))) "the upper half of a family goes up")))

(deftest a-tournament-says-who-beats-whom
  (let [g (fn [a b w] {:a a :b b :a-score 1 :b-score 0 :winner w})]
    (is (= "imp beats dwarf, dwarf beats worm and worm beats imp: rock, paper, scissors."
           (lab/tournament-verdict ["imp" "dwarf" "worm"] [(g "imp" "dwarf" "imp") (g "dwarf" "worm" "dwarf") (g "imp" "worm" "worm")])))
    (is (= "worm beats every other here."
           (lab/tournament-verdict ["imp" "dwarf" "worm"] [(g "imp" "dwarf" nil) (g "dwarf" "worm" "worm") (g "imp" "worm" "worm")])))
    (is (= "dwarf won the most games here (2 of 3)."
           (lab/tournament-verdict ["imp" "dwarf" "gemini" "worm"]
                                   [(g "imp" "dwarf" "dwarf") (g "dwarf" "gemini" "dwarf") (g "imp" "gemini" nil)
                                    (g "dwarf" "worm" nil) (g "imp" "worm" nil) (g "gemini" "worm" nil)])))
    (is (re-find #"draw" (lab/tournament-verdict ["imp" "worm"] [(g "imp" "worm" nil)])))))

(deftest sites-print-as-four-bits
  (is (= "0101" (gensymbiosis.ui.binding/bits4 5)))
  (is (= "1111" (gensymbiosis.ui.binding/bits4 31))))

(ns gensymbiosis.life.genes-test
  "Genes: transducers kept as data, expressed in order, within a budget."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.life.schema :as schema]))

(use-fixtures :each (partial rng/with-seed 42))

(deftest a-genome-is-its-genes-in-order
  (is (= [6 7 :divide] (:out (genes/express '[(map inc) (tag (> 6) :divide)] [5 6]))))
  (testing "reordering changes what it does"
    (is (= [11 13] (:out (genes/express '[(map (* 2)) (map inc)] [5 6]))))
    (is (= [12 14] (:out (genes/express '[(map inc) (map (* 2))] [5 6])))))
  (testing "numbers stay within the limit, tokens pass number genes by"
    (is (= [genes/limit] (:out (genes/express '[(map (* 100)) (map (* 100)) (map (* 100))] [5]))))
    (is (= [4 :virion] (:out (genes/express '[(tag odd? :virion) (map inc)] [3])))
        "tag adds its token after the number, and map leaves the token be")))

(deftest a-gene-that-isnt-viable-does-nothing
  (doseq [g '[(eval 1) (map launch-missiles) (take 1000) (map (+ 101)) (tag odd? :explode) [map inc] 42]]
    (is (genes/dud? g) (pr-str g))
    (is (not (schema/gene? g)) (pr-str g)))
  (is (= [6] (:out (genes/express '[(eval (System/exit 0)) (map inc)] [5]))) "a dud is skipped"))

(deftest the-budget-stops-a-runaway
  (let [{:keys [spent? out]} (genes/express '[(map inc) (map inc) (map inc)] (range 16) {:budget 10})]
    (is spent?)
    (is (< (count out) 16)))
  (is (<= (count (:out (genes/express '[(repeat 3) (repeat 3) (repeat 3)] (range 16)))) genes/max-out)
      "and output is capped"))

(deftest random-and-mutated-genes-are-viable
  (is (every? schema/gene? (repeatedly 500 genes/random-gene)))
  (let [genome (nth (iterate #(genes/mutate % 0.9) '[(map inc)]) 2000)]
    (is (schema/genome? genome))
    (is (<= 1 (count genome) genes/max-genes))))

(deftest viruses-splice-and-are-cut-out
  (let [host  '[(map (+ 5)) (tag (> 12) :divide)]
        virus '[(tag odd? :virion)]
        sick  (genes/splice host virus 1)]
    (is (= '[(map (+ 5)) (tag odd? :virion) (tag (> 12) :divide)] sick))
    (is (= 1 (genes/find-segment sick virus)))
    (is (= host (genes/excise sick virus)))
    (testing "crossover and inversion keep genomes viable"
      (is (schema/genome? (genes/crossover host sick)))
      (is (schema/genome? (genes/invert sick))))))

(deftest organisms-are-checked
  (is (schema/organism? {:id "h1" :kind :host :genome '[(map inc)]}))
  (is (not (schema/organism? {:id "x1" :kind :host :genome '[(map inc)]})))
  (is (not (schema/organism? {:id "v1" :kind :virus :genome []})))
  (is (string? (schema/explain {:id "v1" :kind :virus :genome '[(eval 1)]}))))

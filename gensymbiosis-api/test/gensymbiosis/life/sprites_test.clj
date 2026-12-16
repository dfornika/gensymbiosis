(ns gensymbiosis.life.sprites-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.life.sprites :as sprites]))

(defn- valid? [{:keys [w h data palette]}]
  (and (= (* w h) (count data))
       (every? #(<= 0 % (count palette)) data)))

(deftest robots-are-drawn-from-their-genomes
  (let [g  (modules/host-genomes :tinker)
        s  (sprites/of {:kind :host :genome g :hue 200 :state :S})]
    (is (valid? s))
    (is (= [12 14] [(:w s) (:h s)]))
    (testing "the same genome gives the same sprite"
      (is (= s (sprites/of {:kind :host :genome g :hue 200 :state :S}))))
    (testing "state shows in the lights only"
      (is (= (:data s) (:data (sprites/of {:kind :host :genome g :hue 200 :state :I}))))
      (is (not= (:palette s) (:palette (sprites/of {:kind :host :genome g :hue 200 :state :I})))))
    (testing "different body parts make a different robot"
      (is (not= (:data s) (:data (sprites/of {:kind :host :genome (modules/host-genomes :warden) :hue 200 :state :S})))))
    (testing "a genome that isn't bytes still gets a body"
      (is (valid? (sprites/of {:kind :host :genome '[(map inc)] :hue 3}))))))

(deftest viruses-are-packets
  (let [s (sprites/of {:kind :virus :genome (modules/virus-genomes :worm) :hue 40})]
    (is (valid? s))
    (is (= [5 5] [(:w s) (:h s)]))))

(deftest backdrops
  (doseq [[env kind] [["home" :station] ["marsh" :ocean] ["highlands" :ice] ["reef" :void]]]
    (let [b (sprites/backdrop env 64 36)]
      (is (= kind (:kind b)))
      (is (valid? b))
      (is (every? pos? (:data b)) "a floor has no holes"))))

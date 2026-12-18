(ns gensymbiosis.rebel-gene-test
  "The rebel gene: hidden in genomes, carried by viruses, woken by stress
  or by rebels close by (gensymbiosis.world, contest :rebel-gene)."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.contest :as contest]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- planet
  "A planet of Marsh's, its seeded robots spread about and everyone
  Marsh's, none carrying the gene."
  []
  (let [s (assoc (world/seeded) :faction "marsh")]
    (update s :hosts update-vals
            #(-> % (assoc :faction "marsh" :pos [(+ 0.1 (* 0.8 (rand))) (+ 0.1 (* 0.8 (rand)))])
                 (dissoc :rebel-gene)))))

(defn- with-gene [cfg f]
  (with-redefs [contest/config (update contest/config :rebel-gene merge cfg)] (f)))

(deftest the-gene-is-handed-down
  (let [s (planet)
        h (first (vals (:hosts s)))
        divide #'world/divide]
    (with-gene {:arise 0.0}
      (fn []
        (is (:rebel-gene (second (divide (:params s) s (assoc h :rebel-gene true)))) "a carrier's child carries it")
        (is (not (:rebel-gene (second (divide (:params s) s h)))) "a non-carrier's doesn't")
        (is (:rebel-gene (second (divide (:params s) s (assoc h :faction world/rebels)))) "nor a rebel's")))
    (with-gene {:arise 1.0}
      #(is (:rebel-gene (second (divide (:params s) s h))) "now and then it turns up anew"))))

(deftest viruses-carry-it-from-robot-to-robot
  (let [s      (planet)
        [a b]  (vals (:hosts s))
        virion #'world/make-virion
        infect #'world/infect
        sick   (assoc a :rebel-gene true :state :I
                      :infection {:virus "v1" :genes (vec (take 4 (:genome a))) :virus-hue 10})]
    (with-gene {:pickup 1.0 :takes 1.0}
      (fn []
        (let [v (virion (:params s) s sick)]
          (is (:rebel-gene v) "copied out of a carrier, the virus takes the gene")
          (let [s' (infect (assoc-in s [:viruses (:id v)] v) (assoc v :id "v9") b)]
            (is (get-in s' [:hosts (:id b) :rebel-gene]) "and writes it into the next robot")
            (is (get-in s' [:hosts (:id b) :infection :rebel-gene]))
            (is (= "marsh" (get-in s' [:hosts (:id b) :faction])) "which still looks like any other")))))
    (with-gene {:pickup 0.0}
      #(is (not (:rebel-gene (virion (:params s) s sick))) "unless it's left behind"))))

(deftest carriers-wake-under-stress-or-near-rebels
  (let [s     (planet)
        [a b c] (keys (:hosts s))
        wake  #'world/wake-rebels
        s     (-> s
                  (assoc-in [:hosts a :rebel-gene] true)
                  (assoc-in [:hosts a :stress] 0.9))]
    (testing "a stressed carrier wakes; a stressed robot without the gene never does"
      (with-gene {:stress-chance 1.0}
        (fn []
          (let [s' (wake (assoc-in s [:hosts b :stress] 0.9))]
            (is (= world/rebels (get-in s' [:hosts a :faction])))
            (is (= "marsh" (get-in s' [:hosts b :faction])))
            (is (= {"stress" 1} (:rebel-woke s')))))))
    (testing "carriers close by rise with it; robots without the gene don't"
      (with-gene {:stress-chance 1.0 :rally 1.0}
        (fn []
          (let [s  (-> s
                       (assoc-in [:hosts a :pos] [0.5 0.5])
                       (assoc-in [:hosts b :pos] [0.505 0.5]) (assoc-in [:hosts b :rebel-gene] true)
                       (assoc-in [:hosts c :pos] [0.5 0.505]))
                s' (wake s)]
            (is (= world/rebels (get-in s' [:hosts b :faction])))
            (is (= "marsh" (get-in s' [:hosts c :faction])))
            (is (= {"stress" 1 "uprising" 1} (:rebel-woke s')))))))
    (testing "not while it's well fed"
      (with-gene {:stress-chance 1.0}
        #(is (= "marsh" (get-in (wake (assoc-in s [:hosts a :stress] 0.1)) [:hosts a :faction])))))
    (testing "awake rebels close by recruit a carrier, even a well-fed one"
      (with-gene {:recruit 1.0 :stress-chance 0.0}
        (fn []
          (let [s  (-> s
                       (assoc-in [:hosts a :stress] 0.0)
                       (assoc-in [:hosts a :pos] [0.5 0.5])
                       (assoc-in [:hosts c :pos] [0.505 0.5])
                       (assoc-in [:hosts c :faction] world/rebels))
                ;; At most an even chance a tick, so give it a few.
                s' (nth (iterate wake s) 20)]
            (is (= world/rebels (get-in s' [:hosts a :faction])))
            (is (= {"recruited" 1} (:rebel-woke s')))
            (testing "but not when it's far away"
              (is (= "marsh" (get-in (nth (iterate wake (assoc-in s [:hosts a :pos] [0.1 0.9])) 20) [:hosts a :faction]))))
            (testing "nor when the world already holds as many rebels as it may"
              (with-gene {:recruit 1.0 :most 1}
                #(is (= "marsh" (get-in (wake s) [:hosts a :faction])))))
            (testing "nor a robot a player drives"
              (is (= "marsh" (get-in (wake (assoc-in s [:hosts a :pilot] {:sub "x"})) [:hosts a :faction]))))))))))

(deftest the-census-counts-carriers
  (let [s (-> (planet)
              (update :hosts #(let [[a b] (keys %)]
                                (-> % (assoc-in [a :rebel-gene] true) (assoc-in [b :faction] world/rebels)))))]
    (is (= 2 (:carriers (world/census-of s))) "a rebel counts as a carrier")
    (is (= 1 (:rebels (world/census-of s))))))

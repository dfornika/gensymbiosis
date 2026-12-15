(ns gensymbiosis.starters-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.walk :as walk]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.starters :as starters]))

(defn- json-ish
  "Roughly what a value looks like after a JSON round trip, without a JSON
  library: keyword values become strings, sets and seqs become vectors."
  [x]
  (walk/postwalk (fn [v]
                   (cond
                     (map-entry? v) v
                     (keyword? v) (name v)
                     (map? v) (update-keys v keyword)
                     (or (set? v) (seq? v)) (vec v)
                     :else v))
                 x))

(defn- equiv [expected actual]
  (= (json-ish expected) (json-ish actual)))

(deftest every-starter-loads
  (doseq [{starter-name :name :keys [defines habitat]} (starters/catalog)]
    (testing starter-name
      (let [genome (evolve/create {})
            hab (habitat/start! (habitat/create genome))]
        (try
          (let [r (starters/load! genome hab starter-name {:equiv equiv})]
            (is (not (:error r)) (pr-str r))
            (is (= defines (mapv :name (:defined r))))
            (when habitat
              (let [s (habitat/await-snapshot hab #(and (vector? (:view %)) (= {:step true :view true} (:genes %))) 3000)]
                (is (nil? (:error s)) (:error s))
                (is (vector? (:view s)) "the view renders")
                (habitat/send! hab {:type "tick"})
                (let [s2 (habitat/await-snapshot hab #(> (:version %) (:version s)) 3000)]
                  (is (nil? (:error s2)) (:error s2))))))
          (finally (habitat/stop! hab)))))))

(deftest unknown-starters
  (is (nil? (starters/starter "../config")))
  (is (= "no such starter: nope"
         (:error (starters/load! (evolve/create {}) nil "nope" {})))))

(deftest life-plays
  (let [genome (evolve/create {})
        hab (habitat/start! (habitat/create genome))]
    (try
      (starters/load! genome hab "life" {:equiv equiv})
      (habitat/await-snapshot hab #(= {:step true :view true} (:genes %)) 3000)
      (habitat/send! hab {:type "clear"})
      (doseq [[x y] [[0 1] [1 1] [2 1]]] (habitat/send! hab {:type "toggle" :x x :y y}))
      (habitat/send! hab {:type "play"})
      (let [s (habitat/await-snapshot hab #(pos? (get-in % [:world :generation] 0)) 3000)]
        (testing "a blinker stays three cells"
          (is (pos? (get-in s [:world :generation])))
          (is (= 3 (count (get-in s [:world :cells]))))))
      (finally (habitat/stop! hab)))))

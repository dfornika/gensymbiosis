(ns gensymbiosis.ui.eva-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.ui.eva :as eva]
            [gensymbiosis.ui.lab :as lab]))

(def m dna/default-macros)

(def robot
  "Two genes: a dish, then an antenna."
  (dna/assemble '[start (receptor 3) (part :dish) stop start (part :antenna) stop]))

(def virus (dna/assemble '[(coat 3)]))

(defn infected [at]
  {:genome (into (into (subvec robot 0 at) virus) (subvec robot at))
   :infection {:at at :len (count virus)}})

(deftest the-insert-is-where-the-virus-wrote-itself
  (is (= [1 (inc (count virus))] (eva/insert-span (infected 1))))
  (is (nil? (eva/insert-span {:genome robot})) "no infection, nothing to show")
  (is (nil? (eva/insert-span {:genome robot :infection {:at 3}})) "an old server sends no length")
  (is (nil? (eva/insert-span {:genome [1 2] :infection {:at 1 :len 9}})) "past the end")
  (let [o (infected 1)]
    (is (= [1 (inc (count virus))] (eva/insert-span (assoc-in o [:infection :genes] virus))))
    (is (= [1 (inc (count virus))] (eva/insert-span (assoc o :infection {:at 5 :len 2 :genes virus})))
        "a child's bytes moved: found where they are")))

(deftest a-virus-inside-a-gene-knocks-it-out
  (let [{:keys [genome] :as o} (infected 1)
        ko (eva/knockout genome m (eva/insert-span o))]
    (is (= 0 (first (:gene ko))))
    (is (:weapon? ko) "the dish was a weapon"))
  (let [between (second (first (dna/orfs robot m)))
        o (infected between)]
    (is (nil? (eva/knockout (:genome o) m (eva/insert-span o))) "between genes breaks nothing")))

(deftest the-scope-falls-out-of-step-in-the-virus
  (let [{:keys [genome] :as o} (infected 1)
        span  (eva/insert-span o)
        genes (dna/orfs genome m)
        notes (lab/score genome m)
        reads (map #(eva/reading % genes span) notes)]
    (is (every? :op notes) "each note names its instruction")
    (is (some #(= :virus (:where %)) reads))
    (is (every? #(> (abs (:phase %)) 22) (filter #(= :virus (:where %)) reads)) "past the tolerance")
    (is (every? #(<= (abs (:phase %)) 22) (remove #(= :virus (:where %)) reads)) "in step otherwise")))

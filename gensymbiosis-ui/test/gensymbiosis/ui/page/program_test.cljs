(ns gensymbiosis.ui.page.program-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.page.program :as program]))

(deftest parses-and-prints-cells
  (let [text "ignored\n;; == a ==\n(def x 1)\n\n;; == b-2 ==\n(def y (inc x))\n"
        cells (program/parse text)]
    (is (= [{:id "a" :source "(def x 1)"} {:id "b-2" :source "(def y (inc x))"}] cells))
    (is (= cells (program/parse (program/unparse cells))))))

(deftest the-known-good-program-is-whole
  (let [{:keys [values owners errors]} (program/evaluate program/known-good)]
    (is (= {} errors))
    (is (= #{:schema :controls :background :setup :step :draw :tap :emerge} (set (keys values))))
    (is (= "portals" (:emerge owners)))
    (is (= "step" (:step owners)))
    (is (= "draw" (:draw owners)))
    (is (every? :id (:controls values)))))

(deftest a-broken-cell-keeps-the-rest
  (let [{:keys [values owners errors]}
        (program/evaluate [{:id "ok" :source "(defn step [db f] [])"}
                           {:id "bad" :source "(defn draw [db f] (oops"}
                           {:id "later" :source "(defn tap [db f] [])"}])]
    (is (contains? errors "bad"))
    (is (fn? (:step values)))
    (is (nil? (:draw values)))
    (is (= "later" (:tap owners)))))

(deftest the-program-sees-math-datascript-and-hsl
  (let [{:keys [values errors]}
        (program/evaluate [{:id "c" :source "(def background [(Math/floor 2.5) (hsl 0 1 0.5) (count (d/q '[:find ?e :where [?e :a 1]] (d/db-with (d/empty-db) [{:a 1}])))])"}])]
    (is (= {} errors))
    (is (= [2 0xff0000 1] (:background values)))))

(deftest hsl-makes-colours
  (is (= 0xff0000 (program/hsl 0 1 0.5)))
  (is (= 0x00ff00 (program/hsl 120 1 0.5)))
  (is (= 0xffffff (program/hsl 0 0 1))))

(ns gensymbiosis.ui.galaxy-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.galaxy :as galaxy]))

(deftest worlds-sit-round-the-station
  (let [at (galaxy/spots ["home" "dunes" "highlands" "marsh"])]
    (is (= [100 60] (at "home")) "the station in the middle")
    (is (= 4 (count at)))
    (is (every? (fn [[x y]] (and (< 8 x (- galaxy/map-w 8)) (< 8 y (- galaxy/map-h 8)))) (vals at)) "every world on the map")
    (is (= 4 (count (set (vals at)))) "no two in one place")))

(deftest a-pixel-line-joins-its-ends
  (is (= [[0 0] [1 1] [2 2]] (galaxy/line-pixels [0 0] [2 2])))
  (is (= [[3 1] [2 1] [1 1]] (galaxy/line-pixels [3 1] [1 1])))
  (let [ps (galaxy/line-pixels [0 0] [9 4])]
    (is (= [9 4] (peek ps)))
    (is (= 10 (count ps)) "one pixel a column")))

(def envs
  [{:id "home" :gates [["g-marsh" "home" "marsh" 80 100 true] ["f-marsh" "marsh" "marsh" nil 100 true]]}
   {:id "marsh" :gates [["g-home" "marsh" "home" 0 100 false]]}])

(deftest the-gates-a-side-charges
  (is (= [{:from "home" :to "marsh" :side "home" :charge 80 :open true :half true}
          {:from "marsh" :to "home" :side "marsh" :charge 0 :open false :half true}]
         (galaxy/gate-lines envs))
      "near ends only: a far end has no charge; a pair each draws its half")
  (is (= [{:from "marsh" :to "canyon" :side "marsh" :charge 50 :open true :half false}]
         (galaxy/gate-lines [{:id "marsh" :gates [["g-canyon" "marsh" "canyon" 50 100 true]]}
                             {:id "canyon" :gates [["f-marsh" "marsh" "marsh" nil 100 true]]}]))
      "a gate with none back runs the whole way")
  (let [[a b] (galaxy/gate-columns envs)]
    (is (= 80 (:value a)))
    (is (= 0 (:value b)))
    (is (= "grey" (:tone b)) "a shut gate greys out")))

(def g
  {:every-s 10
   :points [{:worlds {"marsh" {"marsh" 5}} :energy {"marsh" 3} :infected {"marsh" 0.1}}
            {:worlds {"marsh" {"marsh" 4 "home" 2}} :energy {"marsh" 4 "home" 9} :infected {"marsh" 0.25 "home" 0}}]})

(deftest the-charts-read-the-samples
  (is (= "now" (galaxy/ago 1 2 10)))
  (is (= "-10s" (galaxy/ago 0 2 10)))
  (is (= "-3:00" (galaxy/ago 0 19 10)))
  (is (= "-2:30" (galaxy/ago 0 16 10)))
  (testing "robots on a world by side, zero where a side had none"
    (let [{:keys [sides rows]} (galaxy/robots-rows g "marsh")]
      (is (= #{"home" "marsh"} sides))
      (is (= [{"t" "-10s" "home" 0 "marsh" 5} {"t" "now" "home" 2 "marsh" 4}] rows))))
  (is (= [{"side" "Home" "energy" 9} {"side" "Marsh" "energy" 4}] (sort-by #(get % "side") (galaxy/energy-rows g))))
  (let [{:keys [ids rows]} (galaxy/infection-rows g)]
    (is (= #{"home" "marsh"} ids))
    (is (= 0.25 (get (peek rows) "marsh")))))

(deftest each-side-battery-over-time
  (let [{:keys [sides rows]} (galaxy/battery-rows {:every-s 10 :points [{:battery {"marsh" 5}} {:battery {"marsh" 9 "dunes" 2}}]})]
    (is (= #{"marsh" "dunes"} (set sides)))
    (is (= [{"t" "-10s" "marsh" 5 "dunes" 0} {"t" "now" "marsh" 9 "dunes" 2}] rows))))

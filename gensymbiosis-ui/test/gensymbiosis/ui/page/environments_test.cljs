(ns gensymbiosis.ui.page.environments-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.ui.page.environments :as envs]))

(deftest the-map-layout
  (let [at (envs/layout ["home" "highlands" "marsh" "reef"])]
    (is (= 4 (count at)))
    (is (= 4 (count (set (vals at)))) "no two in the same place")
    (is (every? (fn [[_ [x y]]] (and (<= 0 x envs/width) (<= 0 y envs/height))) at) "all on the map")
    (is (< (first (at "home")) (first (at "marsh"))) "home on the left"))
  (is (= 1 (count (envs/layout ["home"])))))

(deftest colours-and-curves
  (is (= 130 (envs/infected-hue {:hosts 10 :I 0})))
  (is (= 0 (envs/infected-hue {:hosts 10 :I 10})))
  (is (= 130 (envs/infected-hue {:hosts 0 :I 0})))
  (is (re-matches #"M[-\d.]+,[-\d.]+ Q[-\d.]+,[-\d.]+ [-\d.]+,[-\d.]+"
                  (envs/edge-path [0 0] [100 0] 10 10))))

(deftest futures-get-a-verdict
  (is (re-find #"agree" (envs/verdict 0.01)))
  (is (re-find #"differ" (envs/verdict 0.05)))
  (is (re-find #"chaos" (envs/verdict 0.2))))

(deftest a-sweep-says-where-it-tips
  (is (= "Futures scatter most at contact 0.25, spread 17% (close to chaos)"
         (envs/sweep-summary {:param "contact" :wildest 0.25
                             :points [{:value 0.01 :spread 0.02} {:value 0.25 :spread 0.17}]})))
  (is (nil? (envs/sweep-summary {:param "contact" :points []}))))

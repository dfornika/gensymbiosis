(ns gensymbiosis.ui.page.strip-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.ui.page.strip :as strip]))

(deftest the-station-goes-in-the-middle
  (is (= ["marsh" "canyon" "home" "highlands" "dunes"]
         (strip/strip-order ["home" "marsh" "highlands" "dunes" "canyon"]))
      "each planet on the side its gate opens on in the station, top first")
  (is (= ["marsh" "home" "dunes" "zed"] (strip/strip-order ["zed" "dunes" "home" "marsh"]))
      "worlds it doesn't know go at the end"))

(deftest your-energy-on-a-world
  (let [env {:id "marsh" :battery 40 :sides {"marsh" {:n 9 :energy 120} "dunes" {:n 3 :energy 15}}}]
    (is (= 160 (strip/spendable env "marsh")) "on your own world, the battery too")
    (is (= 15 (strip/spendable env "dunes")))
    (is (= 0 (strip/spendable env "canyon")))
    (is (nil? (strip/spendable env nil)) "nothing when you haven't picked a side")))

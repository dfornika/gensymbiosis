(ns gensymbiosis.ui.page.strip-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.ui.page.strip :as strip]))

(deftest the-station-goes-in-the-middle
  (is (= ["marsh" "canyon" "home" "highlands" "dunes"]
         (strip/strip-order ["home" "marsh" "highlands" "dunes" "canyon"]))
      "each planet on the side its gate opens on in the station, top first")
  (is (= ["marsh" "home" "dunes" "zed"] (strip/strip-order ["zed" "dunes" "home" "marsh"]))
      "worlds it doesn't know go at the end"))

(deftest your-store
  (let [envs [{:id "home" :battery 0 :sides {"marsh" {:n 9 :energy 120}}}
              {:id "marsh" :battery 40 :sides {"marsh" {:n 9 :energy 120}}}
              {:id "dunes" :battery 70}]]
    (is (= 40 (strip/store envs "marsh")) "your store is on your own world; your robots' energy isn't in it")
    (is (= 70 (strip/store envs "dunes")))
    (is (= 0 (strip/store envs "canyon")) "no world, no store")
    (is (nil? (strip/store envs nil)) "nothing when you haven't picked a side")
    (is (= "180/250" (strip/store-text 180.4 250)))
    (is (= "180" (strip/store-text 180 nil)))))

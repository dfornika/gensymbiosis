(ns gensymbiosis.ui.page.cues-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.ui.page.cues :as cues]))

(defn- view [env] {:canvas "home" :envs [(merge {:id "home" :census {:I 2 :hosts 60}} env)]})

(deftest the-world-makes-sounds
  (is (empty? (cues/cues (view {}) (view {}))) "nothing new, nothing played")
  (is (= ["E4" "C4" "A3"] (cues/cues (view {}) (view {:night true}))) "nightfall")
  (is (= ["A3" "C4" "E4" "A4"] (cues/cues (view {:night true}) (view {}))) "dawn")
  (is (= ["C5" "E5" "G5" "C6"]
         (cues/cues (view {:dream {:night 1 :learnt "dream1"}}) (view {:dream {:night 2 :learnt "dream7"}})))
      "a word learnt")
  (is (empty? (cues/cues (view {:dream {:night 2 :learnt "dream7"}}) (view {:dream {:night 2 :learnt "dream7"}}))))
  (is (= ["C2"] (cues/cues (view {}) (view {:census {:I 12 :hosts 60}}))) "an outbreak")
  (is (empty? (cues/cues (view {}) (assoc (view {:night true}) :canvas "marsh"))) "switching worlds is quiet")
  (is (empty? (cues/cues nil (view {:night true})))))

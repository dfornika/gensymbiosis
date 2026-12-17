(ns gensymbiosis.ui.page.sound-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.page.sound :as sound]))

(deftest effects-keep-to-their-budgets
  (testing "zaps: up to five a second"
    (is (sound/allowed? {} :zap 1000))
    (is (sound/allowed? {:zap [100 200 300 400]} :zap 1000))
    (is (not (sound/allowed? {:zap [100 200 300 400 500]} :zap 1000)))
    (is (sound/allowed? {:zap [100 200 300 400 500]} :zap 1600) "a second later there's room again"))
  (testing "coughs: one every four seconds"
    (is (not (sound/allowed? {:cough [1000]} :cough 4000)))
    (is (sound/allowed? {:cough [1000]} :cough 5100))))

(deftest nothing-plays-with-sound-off
  (is (not (sound/sfx! :zap)))
  (is (nil? (sound/battle-sounds! {:shots 4 :wrecks 1 :robots 30 :sick 3}))))

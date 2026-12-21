(ns gensymbiosis.ui.storm-test
  "Reading a gamepad for Storm (gensymbiosis.ui.storm)."
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.storm :as storm]))

(deftest a-gamepad-flies-and-aims-apart
  (is (nil? (storm/pad-input [0.05 -0.1 0.0 0.1] #{})) "at rest it leaves the keys alone")
  (is (nil? (storm/pad-input [] #{})) "and so does one with no sticks")
  (let [{:keys [move thrust aim fire?]} (storm/pad-input [1.0 0.0 0.0 -1.0] #{})]
    (is (= 0 move))
    (is (= 1 thrust))
    (is (= (/ js/Math.PI -2) aim))
    (is (true? fire?)))
  (testing "with the right stick at rest it points where it flies, and a button fires"
    (let [i (storm/pad-input [0.0 1.0 0.0 0.0] #{})]
      (is (= (:move i) (:aim i)))
      (is (false? (:fire? i))))
    (is (true? (:fire? (storm/pad-input [0 0 0 0] #{7})))))
  (testing "a gentle push is a gentle thrust"
    (is (< 0 (:thrust (storm/pad-input [0.4 0 0 0] #{})) 0.5))))

(deftest the-mouse-points-the-ship
  (let [ship {:x 0.5 :y 0.5}
        i (storm/mouse-input {:x 0.9 :y 0.5 :fire? true} ship)]
    (is (= [0 0 true] [(:aim i) (:thrust i) (:fire? i)]))
    (is (= 1 (:thrust (storm/mouse-input {:x 0.5 :y 0.1 :thrust? true} ship))))
    (is (nil? (:aim (storm/mouse-input {:x 0.505 :y 0.5} ship))) "a cursor on the ship turns it nowhere")))

(deftest two-thumbs-fly-and-aim-apart
  (let [right {:id 1 :x0 0 :y0 0 :x 60 :y 0}
        up    {:id 2 :x0 200 :y0 0 :x 200 :y -30}
        both  (storm/thumbs-input {:fly right :aim up})]
    (is (= [0 1 true] [(:move both) (:thrust both) (:fire? both)]))
    (is (= (/ js/Math.PI -2) (:aim both)))
    (let [fly (storm/thumbs-input {:fly right})]
      (is (= [0 false] [(:aim fly) (:fire? fly)]) "one thumb flies without firing"))
    (is (false? (:fire? (storm/thumbs-input {:aim (assoc up :y 0)}))) "a resting thumb doesn't fire")))

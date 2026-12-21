(ns gensymbiosis.ui.storm-test
  "Reading a gamepad for Storm (gensymbiosis.ui.storm)."
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.storm :as storm]))

(defn- aim-way
  ([axes held] (aim-way axes held false))
  ([axes held hold?] (storm/pad-input :aim axes held 0 hold?)))

(deftest a-gamepad-flies-and-aims-apart
  (doseq [way [:aim :strafe]]
    (is (nil? (storm/pad-input way [0.05 -0.1 0.0 0.1] #{} 0 false)) "at rest it leaves the keys alone")
    (is (nil? (storm/pad-input way [] #{} 0 false)) "and so does one with no sticks")
    (is (true? (:fire? (storm/pad-input way [0 0 0 0] #{7} 0 false))) "a trigger fires"))
  (let [{:keys [move thrust aim fire?]} (aim-way [1.0 0.0 0.0 -1.0] #{})]
    (is (= 0 move))
    (is (= 1 thrust))
    (is (= (/ js/Math.PI -2) aim))
    (is (false? fire?) "aiming alone doesn't fire"))
  (testing "with the right stick at rest it points where it flies, unless it's holding"
    (let [i (aim-way [0.0 1.0 0.0 0.0] #{})]
      (is (= (:move i) (:aim i))))
    (is (nil? (:aim (aim-way [0.0 1.0 0.0 0.0] #{} true)))))
  (testing "a gentle push is a gentle thrust"
    (is (< 0 (:thrust (aim-way [0.4 0 0 0] #{})) 0.5))))

(deftest it-stays-pointed-until-both-sticks-are-let-go
  (is (true? (storm/holding? false [1 0 0 -1])))
  (is (true? (storm/holding? true [1 0 0 0])) "the right stick let go, still flying")
  (is (false? (storm/holding? true [0 0 0 0])))
  (is (false? (storm/holding? false [1 0 0 0])) "and flying off again, it points where it flies"))

(deftest strafing-goes-by-where-the-ship-points
  (let [near?  (fn [a b] (< (abs (- a b)) 1e-9))
        ;; which way it goes, as [x y], pointing right
        going  (fn [axes] (let [m (:move (storm/pad-input :strafe axes #{} 0 false))]
                            [(js/Math.cos m) (js/Math.sin m)]))
        same?  (fn [a b] (every? true? (map near? a b)))]
    (is (same? [1 0] (going [0 -1 0 0])) "stick up is ahead")
    (is (same? [0 1] (going [1 0 0 0])) "stick right is to its right")
    (is (same? [-1 0] (going [0 1 0 0])) "stick down is backing away"))
  (let [turn #(:turn (storm/pad-input :strafe [0 0 % 0] #{} 0 false))]
    (is (= 1 (turn 1)))
    (is (= -1 (turn -1)))
    (is (< 0 (turn 0.5) 0.375) "and it turns finely near the middle"))
  (is (nil? (:aim (storm/pad-input :strafe [1 0 1 0] #{} 0 false)))))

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

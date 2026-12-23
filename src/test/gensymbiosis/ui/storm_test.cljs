(ns gensymbiosis.ui.storm-test
  "Reading a gamepad for Storm (gensymbiosis.ui.storm)."
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.cells.storm :as rules]
            [gensymbiosis.ui.storm :as storm]
            [gensymbiosis.ui.storm-stages :as stages]))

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
        down  {:id 2 :x0 200 :y0 0 :x 200 :y 0}
        near  (storm/drag-to down 200 -25 0)
        both  (storm/thumbs-input {:fly right :aim near})]
    (is (= [0 1 false] [(:move both) (:thrust both) (:fire? both)]) "a short drag aims without firing")
    (is (= (/ js/Math.PI -2) (:aim both)))
    (is (true? (:fire? (storm/thumbs-input {:aim (storm/drag-to down 200 -40 0)}))) "a longer one fires")
    (let [fly (storm/thumbs-input {:fly (storm/drag-to right 90 0 0)})]
      (is (= [0 false] [(:aim fly) (:fire? fly)]) "one thumb flies without firing"))
    (is (false? (:fire? (storm/thumbs-input {:aim down}))) "a resting thumb doesn't fire")))

(deftest easing-off-keeps-the-aim
  ;; dragged to 200, the middle has followed to 145
  (let [down {:id 2 :x0 0 :y0 0 :x 0 :y 0}
        far  (storm/drag-to down 200 0 0)
        fire (fn [thumb] (:fire? (storm/thumbs-input {:aim thumb})))]
    (is (true? (fire far)))
    (is (true? (fire (storm/drag-to far 172 0 10))) "a wobble doesn't stop it")
    (let [eased (storm/drag-to far 160 0 10)]
      (is (false? (fire eased)) "however far it was dragged, it's a short way back")
      (is (= 0 (:aim (storm/thumbs-input {:aim eased}))) "still aiming the same way")
      (is (false? (fire (storm/drag-to eased 172 0 20))) "and it takes a push to start again")
      (is (true? (fire (storm/drag-to eased 185 0 20)))))))

(deftest easing-off-and-pushing-again-swaps-bolts
  (let [down  {:id 2 :x0 0 :y0 0 :x 0 :y 0}
        far   (storm/drag-to down 55 0 0)
        eased (storm/drag-to far 15 0 1000)
        pumps (fn [x y now] (:pumps (storm/drag-to eased x y now)))]
    (is (= 0 (:pumps far)) "the first push only fires")
    (is (= 0 (:pumps eased)))
    (is (= 1 (pumps 50 0 1200)) "straight out again")
    (is (= 0 (pumps 50 0 1500)) "held back a while, it's the same bolt")
    (is (= 0 (pumps -50 0 1100)) "swinging round to aim the other way isn't a swap")
    (is (= 1 (:pumps (-> eased (storm/drag-to 5 0 1050) (storm/drag-to 50 0 1200)))) "by way of the middle")
    (is (= 2 (:pumps (-> eased (storm/drag-to 50 0 1100) (storm/drag-to 15 0 1200) (storm/drag-to 50 0 1300)))) "and back")))

(deftest each-side-of-the-pad-has-its-bolt
  (is (= [:amber :amber :amber] (map #(storm/pad-bolt #{%}) [0 5 7])))
  (is (= [:blue :blue] (map #(storm/pad-bolt #{%}) [4 6])))
  (is (nil? (storm/pad-bolt #{})))
  (is (nil? (storm/pad-bolt #{6 7})) "both: whichever was loaded")
  (is (= [:pink :green] (map #(storm/pad-bolt #{%} [:pink :green]) [7 6])) "of the two that were picked"))

(deftest two-of-four-bolts-are-picked
  (is (= [:pink :blue] (reduce storm/picked [] [:pink :blue])))
  (is (= [:blue] (reduce storm/picked [] [:pink :blue :pink])) "picking one again puts it back")
  (is (= [:pink :green] (reduce storm/picked [] [:pink :blue :green])) "a third takes the second's place"))

(deftest a-storm-of-four-colours-is-kept-and-drawn
  (let [g (rules/in-colours rules/cfg 4)
        r (stages/run-record g "2026-12-22T00:00:00Z")]
    (is (= "colours" (:mode r)))
    (is (= {:amber 25 :blue 25 :pink 25 :green 25} (stages/shares (first (:census r)))))
    (let [b (stages/bands [{:at 0 :worn {:amber 1 :blue 1 :pink 1 :green 1}} {:at 3 :worn {:amber 0 :blue 2 :pink 0 :green 2}}])]
      (is (= [[0 0 0.25] [3 0 0]] (:amber b)))
      (is (= [[0 0.75 1] [3 0.5 1]] (:green b)) "the bands fill the whole height"))))

(deftest a-finished-run-is-kept-as-plain-data
  (let [g (rules/in-stages rules/cfg 4)
        r (stages/run-record (assoc g :won? true) "2026-12-22T00:00:00Z")]
    (is (= [2 4 true] ((juxt :v :seed :won) r)))
    (is (= (count (:strains r)) (.-length (.-strains (js/JSON.parse (js/JSON.stringify (clj->js r)))))))
    (is (nil? (:world r)))))

(deftest a-tree-is-cut-down-to-fit
  (let [strains (into [{:id 0 :parent nil :at 0 :coat 0}] (map (fn [i] {:id i :parent 0 :at 1 :coat 0.3})) (range 1 40))
        census  [{:at 0 :counts {0 100}} {:at 3 :counts (into {0 400} (map (fn [i] [i (* i 3)])) (range 1 40))}]]
    (is (<= 1 (count (stages/rows strains census)) stages/tree-rows))))

(deftest coats-are-named-by-colour-and-thickness
  (is (= ["bare" "thin amber" "amber" "thick blue"] (map stages/coat-words [0.05 0.2 0.5 -0.8]))))

(deftest hits-are-shown-by-how-much-got-in
  (is (= [:glance :plain :sink] (map storm/hit-look [0.4 1.0 1.4]))))

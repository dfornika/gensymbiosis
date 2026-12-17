(ns gensymbiosis.sight-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.sight :as sight]))

(defn- world [frame & robots]
  {:faction "marsh" :frame frame
   :hosts (into {} (for [[id f x y] robots] [id {:id id :faction f :pos [x y]}]))})

(defn- at [v x y]
  (- (int (.charAt ^String v (+ (* sight/cols (long (* y sight/rows))) (long (* x sight/cols))))) 48))

(deftest a-side-sees-around-its-robots-and-the-view-fades
  (let [s   (world 100 ["h1" "home" 0.1 0.1] ["h2" "marsh" 0.9 0.9])
        fog (sight/observe {} s ["home" "marsh" "dunes"])
        v   #(sight/view fog %1 %2)]
    (is (= (* sight/cols sight/rows) (count (v "home" 100))))
    (is (zero? (at (v "home" 100) 0.1 0.1)) "around its robot")
    (is (= sight/dark (at (v "home" 100) 0.9 0.9)) "far away")
    (is (zero? (at (v "marsh" 100) 0.5 0.5)) "a side always sees the middle of its own world")
    (is (= sight/dark (at (v "home" 100) 0.5 0.5)) "but not of someone else's")
    (is (every? #{\4} (v "dunes" 100)) "no robots here, nothing seen")
    (testing "once the robots have gone it fades, then goes dark"
      (is (<= 1 (at (v "home" 110) 0.1 0.1) 3))
      (is (= sight/dark (at (v "home" (+ 100 sight/fade-steps)) 0.1 0.1))))))

(deftest the-station-is-seen-in-fewer-cells
  ;; A dunes robot visiting the station, and one visiting the marsh.
  (let [cells #(count (filter #{\0} (sight/view (sight/observe {} % ["dunes"]) "dunes" 1)))]
    (is (< (cells {:faction "home" :frame 1 :hosts {"h1" {:id "h1" :faction "dunes" :pos [0.1 0.9]}}})
           (cells {:faction "marsh" :frame 1 :hosts {"h1" {:id "h1" :faction "dunes" :pos [0.1 0.9]}}})))))

(deftest a-player-sees-enemies-only-in-sight
  (let [s    (world 50 ["h1" "home" 0.1 0.1] ["h2" "marsh" 0.12 0.12] ["h3" "marsh" 0.9 0.2])
        fog  (sight/observe {} s ["home" "marsh"])
        snap (assoc (battle/snapshot s []) :shots [[100 100 900 200]] :sparks [[900 200]] :wrecks [[110 110 0 1]])
        home (sight/for-side snap (battle/faction-index "home") (sight/view fog "home" 50))
        ids  #(set (map first (partition 4 (:robots %))))]
    (is (= #{1 2} (ids home)) "its own robot and the enemy next to it, not the far one")
    (is (= 1 (count (:shots home))) "a shot with one end in sight shows")
    (is (empty? (:sparks home)))
    (is (= 1 (count (:wrecks home))))
    (is (string? (:fog home)))
    (is (= #{1 2 3} (ids (sight/for-side snap (battle/faction-index "marsh") (sight/view fog "marsh" 50))))
        "marsh sees its own, and the home robot right by its own robot")
    (testing "pilots' names only go with robots in sight"
      (let [snap (assoc snap :pilots [2 "Ann" 3 "Bo"])]
        (is (= [2 "Ann"] (:pilots (sight/for-side snap (battle/faction-index "home") (sight/view fog "home" 50)))))))))

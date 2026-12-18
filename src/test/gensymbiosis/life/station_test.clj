(ns gensymbiosis.life.station-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]))

(deftest every-room-reaches-every-other
  (doseq [a station/rooms b station/rooms
          :let [from (station/centre [(+ (:x a) 2) (+ (:y a) 2)])
                to   (station/centre [(+ (:x b) 3) (+ (:y b) 3)])
                route (station/path from to)]]
    (is (seq route) (str (:name a) " to " (:name b)))
    (is (every? (fn [[x y]] (station/walkable? x y)) route) "and the way stays on the floor")
    (is (= to (last route)))))

(deftest the-corner-rooms-are-on-the-floor
  (testing "spots in each corner room are in rooms"
    (doseq [[x y] [[0.22 0.3] [0.78 0.3] [0.78 0.72] [0.22 0.72]]]
      (is (station/room-at x y) (str [x y]))))
  (is (station/room-at 0.5 0.5) "and the middle is central command"))

(deftest from-a-wall-it-finds-the-floor
  (is (not (station/walkable? 0.01 0.01)))
  (is (seq (station/path [0.01 0.01] (station/room-centre :command)))))

(deftest random-spots-are-in-rooms
  (dotimes [_ 50]
    (let [[x y] (station/random-spot)]
      (is (station/room-at x y)))))

(deftest the-way-round-follows-the-corridors
  (testing "in sight: straight there"
    (let [a (station/room-centre :command)
          b (station/centre [33 20])]
      (is (= b (station/next-spot a b)))))
  (testing "from the sequencing lab to the bunks, round the walls"
    (let [from (station/room-centre :sequencing)
          to   (station/room-centre :bunks)
          step (station/next-spot from to)]
      (is (not (station/clear? from to)))
      (is (apply station/walkable? step))
      (is (station/clear? from step))))
  (testing "a robot walking the steps gets there without crossing a wall"
    (let [to (station/room-centre :repair)
          walk (loop [p (station/room-centre :sequencing) n 0 ok true]
                 (let [q (station/next-spot p to)
                       ok (and ok (station/clear? p q))]
                   (if (or (= q to) (>= n 80)) [ok n] (recur q (inc n) ok))))]
      (is (first walk))
      (is (< (second walk) 80) "it gets there"))))

(deftest each-planet-gate-opens-on-a-side-of-the-station
  (is (= {"marsh" :left "canyon" :left "highlands" :right "dunes" :right}
         (into {} (for [id ["marsh" "canyon" "highlands" "dunes"]]
                    [id (station/gate-side (places/by-id id))])))))

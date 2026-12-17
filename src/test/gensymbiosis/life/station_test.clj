(ns gensymbiosis.life.station-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.station :as station]))

(deftest every-room-reaches-every-other
  (doseq [a station/rooms b station/rooms
          :let [from (station/centre [(+ (:x a) 2) (+ (:y a) 2)])
                to   (station/centre [(+ (:x b) 3) (+ (:y b) 3)])
                route (station/path from to)]]
    (is (seq route) (str (:name a) " to " (:name b)))
    (is (every? (fn [[x y]] (station/walkable? x y)) route) "and the way stays on the floor")
    (is (= to (last route)))))

(deftest portals-start-on-the-floor
  (testing "the known-good portals' mouths and far sides are in rooms"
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

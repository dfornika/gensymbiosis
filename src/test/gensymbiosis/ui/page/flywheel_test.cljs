(ns gensymbiosis.ui.page.flywheel-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.page.flywheel :as fw]))

(deftest the-wheel-makes-more-the-faster-it-turns
  (is (= 0 (fw/rate 0)))
  (is (< (fw/rate 2) (fw/rate 10) (fw/rate 20)))
  (is (= fw/top-rate (fw/rate fw/full-speed) (fw/rate (* 2 fw/full-speed)) (fw/rate (- fw/full-speed)))
      "never more than the server takes, either way round"))

(deftest a-flicked-wheel-coasts-and-slows-to-a-stop
  (let [w0    {:angle 0 :omega 20 :made 0}
        later (nth (iterate #(fw/coast % 0.05) w0) 20)
        end   (nth (iterate #(fw/coast % 0.05) w0) 400)]
    (testing "a second later it's slower, further round, and has made energy"
      (is (< 0 (:omega later) 20))
      (is (> (:angle later) 10))
      (is (< (* 0.5 fw/top-rate) (:made later) fw/top-rate)))
    (testing "in the end it stops, having made only a couple of seconds' worth"
      (is (zero? (:omega end)))
      (is (< 1 (/ (:made end) fw/top-rate) 3)))))

(deftest turns-are-measured-the-short-way-round
  (is (< (js/Math.abs (- (fw/turned 3.1 -3.1) 0.0832)) 0.001))
  (is (< (js/Math.abs (+ (fw/turned -3.1 3.1) 0.0832)) 0.001))
  (is (= 0.5 (fw/turned 1 1.5))))

(deftest the-battery-chart-shows-your-side-over-time
  (let [g {:every-s 10 :points [{:battery {"marsh" 5 "dunes" 1}} {:battery {"marsh" 9}} {:battery {}}]}]
    (is (= [{"t" "-20s" "battery" 5} {"t" "-10s" "battery" 9} {"t" "now" "battery" 0}]
           (fw/battery-rows g "marsh" 18)))
    (is (= 2 (count (fw/battery-rows g "marsh" 2))))))

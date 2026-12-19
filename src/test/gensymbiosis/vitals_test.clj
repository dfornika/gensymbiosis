(ns gensymbiosis.vitals-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.telemetry :as t]
            [gensymbiosis.vitals :as vitals]
            [gensymbiosis.world :as world]
            [jsonista.core :as json]
            [taoensso.telemere :as tel]))

(deftest a-world-notes-its-ticks-and-battle-steps
  (let [w (world/create)]
    (dotimes [_ 3] (world/tick! w))
    (dotimes [_ 2] (world/move! w))
    (let [stats (world/take-stats! w)]
      (is (= 3 (get-in stats [:tick :n])))
      (is (= 2 (get-in stats [:move :n])))
      (is (zero? (get-in stats [:tick :retries])))
      (is (<= 0.0 (get-in stats [:tick :longest])))
      (is (<= (get-in stats [:tick :longest]) (get-in stats [:tick :total]))))
    (testing "taking the stats starts them afresh"
      (is (= {} (world/take-stats! w))))))

(deftest a-step-run-again-counts-as-a-retry
  ;; Another thread changes the world while the first try of the tick runs,
  ;; so swap! throws that try away and runs the step again.
  (let [w     (world/create)
        step  world/step
        once? (atom true)]
    (with-redefs [world/step (fn [s]
                               (when (compare-and-set! once? true false)
                                 @(future (swap! (:state w) assoc :poked true)))
                               (step s))]
      (world/tick! w))
    (is (= 1 (get-in (world/take-stats! w) [:tick :retries])))
    (is (:poked (world/state w)) "the other thread's change is kept")))

(deftest a-change-made-with-alter-waits-for-the-step
  ;; The same change, made the way the rest of the server makes them
  ;; (world/alter!), waits for the slow step to finish, and the step isn't
  ;; thrown away.
  (let [w      (world/create)
        step   world/step
        inside (promise)]
    (with-redefs [world/step (fn [s] (deliver inside true) (Thread/sleep 300) (step s))]
      (let [poke (future @inside (world/alter! w assoc :poked true))]
        (world/tick! w)
        @poke))
    (let [stats (world/take-stats! w)]
      (is (zero? (get-in stats [:tick :retries])))
      (is (= 1 (get-in stats [:wait :n])))
      (is (< 150 (get-in stats [:wait :longest])) "it waited for the step"))
    (is (:poked (world/state w)))
    (is (= 1 (:tick (world/state w))) "the tick happened once")))

(deftest a-world-line-has-flat-numbers
  (let [d (vitals/world-data "home"
                             {:tick {:n 4 :total 10.0 :longest 6.0 :retries 2}
                              :move {:n 8 :total 4.0 :longest 1.25 :retries 0}
                              :behind 1500}
                             {:hosts {1 {} 2 {}} :viruses {1 {}}})]
    (is (= {:env "home" :hosts 2 :viruses 1 :ticks 4 :moves 8 :behind_max 1500
            :tick_avg 2.5 :tick_max 6.0 :tick_retries 2
            :move_avg 0.5 :move_max 1.3 :move_retries 0
            :send_avg 0.0 :send_max 0.0
            :waits 0 :wait_avg 0.0 :wait_max 0.0}
           d))))

(deftest the-jvm-line-is-a-difference-of-two-samples
  (let [d (vitals/jvm-data {:at 0 :cpu-ns 0 :gc-ms 10 :gc-count 2}
                           {:at 1000000000 :cpu-ns 500000000 :gc-ms 30 :gc-count 5
                            :heap (* 64 1048576) :heap-max (* 768 1048576) :threads 40})]
    (is (= 50.0 (:cpu_pct d)) "half a second of CPU in a second")
    (is (= 20 (:gc_ms d)))
    (is (= 3 (:gc_count d)))
    (is (= 64 (:heap_mb d)))
    (is (pos? (:cpus d)))))

(deftest vitals-come-out-as-json-that-logs-insights-can-read
  ;; No JVM sample yet, so the world's is the only line.
  (reset! @#'vitals/last-jvm nil)
  (let [w (world/create)
        _ (world/tick! w)
        m (json/read-value (t/json-fn (tel/with-signal (vitals/log! {"home" w}))))]
    (is (= "gensymbiosis.vitals/world" (get m "id")))
    (is (= "home" (get-in m ["data" "env"])))
    (is (= 1 (get-in m ["data" "ticks"])))
    (is (number? (get-in m ["data" "tick_avg"])))))

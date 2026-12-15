(ns gensymbiosis.habitat-test
  (:require [clojure.core.async :as a]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]))

(defn- running-habitat []
  (let [genome (evolve/create {:timeout-ms 1000})]
    [genome (habitat/start! (habitat/create genome))]))

(defn- define! [genome n source]
  (let [r (evolve/define! genome n source {})]
    (is (not (:error r)) (pr-str r))
    r))

(defn- await-world [hab pred]
  (habitat/await-snapshot hab #(pred (:world %)) 3000))

(deftest events-fold-into-the-world
  (let [[genome hab] (running-habitat)]
    (try
      (define! genome "habitat-step" "(fn [{:keys [world event]}] (update world :n + (:by event 1)))")
      (define! genome "habitat-view" "(fn [{:keys [world]}] [:p (str \"n=\" (:n world))])")
      (habitat/set-world! hab {:n 0})
      (habitat/send! hab {:type "add" :by 2})
      (habitat/send! hab {:type "add" :by 3})
      (let [s (await-world hab #(= 5 (:n %)))]
        (is (= {:n 5} (:world s)))
        (is (= [:p "n=5"] (:view s)))
        (is (= {:step true :view true} (:genes s)))
        (is (nil? (:error s))))
      (finally (habitat/stop! hab)))))

(deftest a-broken-step-keeps-the-world
  (let [[genome hab] (running-habitat)]
    (try
      (define! genome "habitat-step" "(fn [{:keys [world event]}] (if (= \"boom\" (:type event)) (throw (ex-info \"boom\" {})) world))")
      (habitat/set-world! hab {:alive true})
      (habitat/send! hab {:type "boom"})
      (let [s (habitat/await-snapshot hab :error 3000)]
        (is (= {:alive true} (:world s)))
        (is (re-find #"habitat-step threw: boom" (str (:error s)))))
      (testing "the next good event clears the error"
        (habitat/send! hab {:type "fine"})
        (is (nil? (:error (habitat/await-snapshot hab (comp nil? :error) 3000)))))
      (finally (habitat/stop! hab)))))

(deftest redefining-the-view-rerenders
  (let [[genome hab] (running-habitat)]
    (try
      (define! genome "habitat-view" "(fn [_] [:p \"one\"])")
      (habitat/set-world! hab {})
      (is (= [:p "one"] (:view (habitat/await-snapshot hab #(= [:p "one"] (:view %)) 3000))))
      (define! genome "habitat-view" "(fn [_] [:p \"two\"])")
      (is (= [:p "two"] (:view (habitat/await-snapshot hab #(= [:p "two"] (:view %)) 3000))))
      (finally (habitat/stop! hab)))))

(deftest the-world-sets-its-own-heartbeat
  (let [[genome hab] (running-habitat)]
    (try
      (define! genome "habitat-step"
        "(fn [{:keys [world event]}] (if (= \"tick\" (:type event)) (update world :ticks inc) world))")
      (habitat/set-world! hab {:ticks 0 :tick-ms 50})
      (is (< 3 (:ticks (:world (await-world hab #(< 3 (:ticks % 0))))))
          "ticks arrive")
      (testing "and can stop it"
        (habitat/set-world! hab {:ticks 0})
        (await-world hab #(not (contains? % :tick-ms)))
        (Thread/sleep 300)
        (let [before (get-in (habitat/snapshot hab) [:world :ticks])]
          (Thread/sleep 400)
          (is (= before (get-in (habitat/snapshot hab) [:world :ticks])))))
      (finally (habitat/stop! hab)))))

(deftest watchers-get-snapshots
  (let [[_ hab] (running-habitat)
        ch (habitat/watch! hab)]
    (try
      (habitat/set-world! hab {:hello "world"})
      (let [[s _] (a/alts!! [ch (a/timeout 2000)])]
        (is (= {:hello "world"} (:world s))))
      (finally (habitat/unwatch! hab ch) (habitat/stop! hab)))))

(deftest tick-ms-is-clamped
  (is (nil? (habitat/tick-ms {})))
  (is (nil? (habitat/tick-ms {:tick-ms "fast"})))
  (is (nil? (habitat/tick-ms [1 2])))
  (is (= habitat/min-tick-ms (habitat/tick-ms {:tick-ms 1})))
  (is (= 300 (habitat/tick-ms {:tick-ms 300}))))

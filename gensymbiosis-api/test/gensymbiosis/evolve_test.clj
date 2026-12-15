(ns gensymbiosis.evolve-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.evolve :as evolve]))

(deftest define-invoke-rollback
  (let [g (evolve/create {})]
    (testing "unknown definitions"
      (is (= {:error :not-found} (evolve/invoke g "double" {:n 1}))))

    (testing "define and call"
      (is (= {:name "double" :version 1}
             (evolve/define! g "double" "(fn [{:keys [n]}] (* 2 n))" {:author "test"})))
      (is (= {:result 42} (evolve/invoke g "double" {:n 21}))))

    (testing "a new version replaces the active one and keeps history"
      (is (= {:name "double" :version 2}
             (evolve/define! g "double" "(fn [{:keys [n]}] (+ n n 1))" {:author "test"})))
      (is (= {:result 43} (evolve/invoke g "double" {:n 21})))
      (is (= [1 2] (map :version (get-in (evolve/describe g) ["double" :versions])))))

    (testing "rollback restores the previous version"
      (is (= {:name "double" :version 1} (evolve/rollback! g "double" {:author "test"})))
      (is (= {:result 42} (evolve/invoke g "double" {:n 21})))
      (is (= {:error "already at the first version"} (evolve/rollback! g "double" {}))))

    (testing "every change is in the event log"
      (is (= [[:define 1] [:define 2] [:rollback 1]]
             (map (juxt :event :version) (evolve/event-log g)))))))

(deftest bad-source-changes-nothing
  (let [g (evolve/create {})]
    (evolve/define! g "f" "(fn [x] x)" {})
    (testing "guard failures"
      (let [r (evolve/define! g "f" "(fn [_] (System/exit 1))" {})]
        (is (= "source failed the guard check" (:error r)))
        (is (seq (:problems r)))))
    (testing "compile errors"
      (is (re-find #"compile error" (:error (evolve/define! g "f" "(fn [x] (undefined-thing x))" {})))))
    (testing "non-functions"
      (is (re-find #"must evaluate to a function" (:error (evolve/define! g "f" "{:a 1}" {})))))
    (is (= 1 (get-in (evolve/describe g) ["f" :active])))
    (is (= {:result :same} (evolve/invoke g "f" :same)))))

(deftest runtime-failures-are-contained
  ;; Guard off only so the slow function can sleep (and so be interrupted)
  ;; instead of spinning a CPU after the test is over.
  (let [g (evolve/create {:timeout-ms 100 :guard? false})]
    (evolve/define! g "boom" "(fn [_] (throw (ex-info \"nope\" {})))" {})
    (evolve/define! g "slow" "(fn [_] (Thread/sleep 10000))" {})
    (is (= {:error :exception :message "nope"} (evolve/invoke g "boom" nil)))
    (is (= {:error :timeout} (evolve/invoke g "slow" nil)))))

(deftest guard-can-be-turned-off
  (let [g (evolve/create {:guard? false})]
    (is (= {:name "interop" :version 1}
           (evolve/define! g "interop" "(fn [_] (Math/abs -3))" {})))
    (is (= {:result 3} (evolve/invoke g "interop" nil)))))

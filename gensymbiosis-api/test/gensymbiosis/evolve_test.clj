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

(deftest examples-gate
  (let [g (evolve/create {:timeout-ms 200})
        examples [{:input {:n 1} :output 2} {:input {:n 5} :output 10}]]
    (testing "passing examples: goes live, examples are kept, the log counts them"
      (is (= {:name "double" :version 1}
             (evolve/define! g "double" "(fn [{:keys [n]}] (* 2 n))" {:examples examples})))
      (is (= examples (get-in (evolve/describe g) ["double" :versions 0 :examples])))
      (is (= 2 (:examples-passed (last (evolve/event-log g))))))

    (testing "a failing example blocks the new version"
      (let [r (evolve/define! g "double" "(fn [{:keys [n]}] (+ n 1))" {:examples examples})]
        (is (= "1 of 2 examples failed" (:error r)))
        (is (= [{:index 1 :input {:n 5} :expected 10 :actual 6}] (:failures r))))
      (is (= 1 (get-in (evolve/describe g) ["double" :active])))
      (is (= 1 (count (evolve/event-log g)))))

    (testing "exceptions inside examples count as failures"
      (is (= [{:index 0 :input nil :expected 1 :error "exception: x"}]
             (:failures (evolve/define! g "double" "(fn [_] (throw (ex-info \"x\" {})))"
                                        {:examples [{:input nil :output 1}]})))))

    (testing "a custom comparison"
      (is (= {:name "double" :version 2}
             (evolve/define! g "double" "(fn [{:keys [n]}] (* 2.0 n))"
                             {:examples examples :equiv ==}))))

    (testing "no examples means no gate"
      (is (= {:name "double" :version 3}
             (evolve/define! g "double" "(fn [_] :anything)" {}))))))

(deftest guard-can-be-turned-off
  (let [g (evolve/create {:guard? false})]
    (is (= {:name "interop" :version 1}
           (evolve/define! g "interop" "(fn [_] (Math/abs -3))" {})))
    (is (= {:result 3} (evolve/invoke g "interop" nil)))))

(deftest events-since-long-polls
  (let [g (evolve/create {})]
    (evolve/define! g "a" "(fn [x] x)" {})
    (testing "returns at once when there is something new"
      (is (= [[:define "a"]] (map (juxt :event :name) (:events (evolve/events-since g 0 5000)))))
      (is (= 1 (:next (evolve/events-since g 0 0)))))
    (testing "times out with nothing new"
      (is (= {:events [] :next 1} (evolve/events-since g 1 50))))
    (testing "wakes up when a change lands while waiting"
      (let [waiting (future (evolve/events-since g 1 5000))]
        (Thread/sleep 100)
        (evolve/define! g "b" "(fn [x] x)" {})
        (is (= ["b"] (map :name (:events (deref waiting 2000 nil)))))))
    (testing "an `after` beyond the log (say after a restart) answers at once"
      (let [t0 (System/currentTimeMillis)]
        (is (= {:events [] :next 2} (evolve/events-since g 10 5000)))
        (is (< (- (System/currentTimeMillis) t0) 1000))))))

(deftest restore-puts-versions-back-as-recorded
  (let [g (evolve/create {})]
    (is (= {:name "inc" :version 1}
           (evolve/restore! g "inc" {:version 1 :source "(fn [n] (inc n))" :author "a" :at "t1"})))
    (is (= {:name "inc" :version 2}
           (evolve/restore! g "inc" {:version 2 :source "(fn [n] (+ n 10))" :author "b" :at "t2"
                                     :examples [{:input 1 :output 11}]})))
    (is (= {:result 11} (evolve/invoke g "inc" 1)))
    (is (= [{:version 1 :source "(fn [n] (inc n))" :author "a" :at "t1"}
            {:version 2 :source "(fn [n] (+ n 10))" :author "b" :at "t2" :examples [{:input 1 :output 11}]}]
           (get-in (evolve/describe g) ["inc" :versions])))
    (testing "a rollback replays as the active version"
      (evolve/restore-active! g "inc" 1)
      (is (= {:result 2} (evolve/invoke g "inc" 1))))
    (testing "the next define carries on from the restored history"
      (is (= {:name "inc" :version 3} (evolve/define! g "inc" "(fn [n] (* n 3))" {}))))
    (testing "a version that no longer compiles stays in the history but can't be called"
      (is (:error (evolve/restore! g "broken" {:version 1 :source "(fn [n] (System/exit 1))"})))
      (is (= 1 (count (get-in (evolve/describe g) ["broken" :versions]))))
      (is (= {:error :not-found} (evolve/invoke g "broken" 1))))))

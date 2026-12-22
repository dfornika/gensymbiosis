(ns gensymbiosis.ui.storm-log-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.ui.storm-log :as storm-log]))

(deftest orders-are-carried-out-and-reported
  (is (= [{:seq 1} {:seq 2 :error "no"}]
         (storm-log/carry-out [{:seq 1 :order {:do "wake"}} {:seq 2 :order {:do "win"}}]
                              #(when (= "win" (:do %)) "no")))))

(deftest the-log-stays-until-there-is-a-newer-one
  (let [a (storm-log/heard {:log [] :seen 0 :lost? true} {:log [{:seq 5}] :agent true :seq 5})]
    (is (= {:log [{:seq 5}] :agent true :seen 5 :lost? false} a))
    (is (= [{:seq 5}] (:log (storm-log/heard a {:log nil :agent false :seq 5}))))))

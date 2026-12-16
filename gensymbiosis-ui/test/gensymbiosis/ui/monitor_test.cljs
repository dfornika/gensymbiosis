(ns gensymbiosis.ui.monitor-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]
            [gensymbiosis.ui.monitor :as monitor]))

(deftest the-ledger-names-the-world-most-outmatched
  (testing "nothing outmatched"
    (is (str/starts-with? (monitor/ledger-verdict [{:id "home" :variety {:gap 0.2}}]) "Responses keep pace"))
    (is (str/starts-with? (monitor/ledger-verdict []) "Responses keep pace")))
  (testing "the worst gap is named, with its counts"
    (let [line (monitor/ledger-verdict [{:id "home" :variety {:gap 0.6 :kinds 3 :responses 1}}
                                        {:id "marsh" :variety {:gap 1.5 :kinds 5 :responses 1}}])]
      (is (str/starts-with? line "marsh is outmatched: 5 kinds of threat against 1 kinds"))
      (is (str/includes? line "1.5 bits")))))

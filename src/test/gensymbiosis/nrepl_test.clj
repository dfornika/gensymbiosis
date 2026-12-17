(ns gensymbiosis.nrepl-test
  (:require [clojure.test :refer [deftest is]]
            [gensymbiosis.nrepl :as nrepl]))

(deftest the-port-is-off-unless-set
  (is (nil? (nrepl/port-of {})))
  (is (nil? (nrepl/port-of {:nrepl {:port nil}})))
  (is (nil? (nrepl/port-of {:nrepl {:port ""}})))
  (is (nil? (nrepl/port-of {:nrepl {:port "0"}})))
  (is (= 7888 (nrepl/port-of {:nrepl {:port "7888"}})))
  (is (= 7888 (nrepl/port-of {:nrepl {:port 7888}}))))

(deftest it-only-ever-listens-on-localhost
  (is (= "127.0.0.1" nrepl/host)))

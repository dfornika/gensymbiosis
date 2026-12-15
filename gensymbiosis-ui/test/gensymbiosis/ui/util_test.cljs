(ns gensymbiosis.ui.util-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.util :as util]))

(deftest on-text-passes-the-value-on
  (let [seen   (atom nil)
        target #js {:value "hello"}
        event  #js {:target target}]
    ((util/on-text #(reset! seen %)) event)
    (is (= "hello" @seen))
    (testing "and leaves the input alone"
      (is (= "hello" (.-value target))))))

(deftest parse-json-test
  (is (= {:value nil} (util/parse-json "")))
  (is (= {:value nil} (util/parse-json "  \n")))
  (is (= {:value [{"input" 1 "output" 2}]} (util/parse-json "[{\"input\": 1, \"output\": 2}]")))
  (is (string? (:error (util/parse-json "{nope")))))

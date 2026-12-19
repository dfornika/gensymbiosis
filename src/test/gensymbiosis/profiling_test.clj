(ns gensymbiosis.profiling-test
  (:require [clojure.test :refer [deftest is]]
            [gensymbiosis.profiling :as profiling]))

(deftest two-starts-at-once-make-one-recording
  ;; Two presses of Start close together: one records, the other is told
  ;; why not, however the two requests interleave.
  (try
    (let [go    (promise)
          tries (doall (for [_ (range 4)] (future @go (profiling/start! 1))))]
      (deliver go true)
      (let [results (map deref tries)]
        (is (= 1 (count (filter nil? results))))
        (is (every? #{"a recording is running already"} (remove nil? results)))))
    (finally (profiling/stop!))))

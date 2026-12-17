(ns gensymbiosis.store-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.store :as store])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- temp-dir []
  (.toFile (Files/createTempDirectory "gensymbiosis-test" (make-array FileAttribute 0))))

(deftest in-memory-store
  (let [s (store/create {})]
    (is (= {} (store/value s)))
    (is (= {:a 1} (store/replace! s {:a 1})))
    (is (= {:a 2} (store/update! s update :a inc)))
    (is (= {:a 2} (store/value s)))))

(deftest file-backed-store
  (let [f (io/file (temp-dir) "nested" "state.edn")]
    (testing "starts from :initial when there is no file"
      (is (= {:hello "world"} (store/value (store/create {:path (str f) :initial {:hello "world"}})))))
    (testing "writes survive a new store on the same file"
      (store/replace! (store/create {:path (str f)}) {:goodbye "earth"})
      (is (.exists f))
      (is (= {:goodbye "earth"} (store/value (store/create {:path (str f)})))))))

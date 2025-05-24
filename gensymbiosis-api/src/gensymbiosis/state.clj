(ns gensymbiosis.state
  (:require [clojure.java.io :as io]
            [clojure.edn :as edn]))

(defn read-state-local
  ""
  []
  (let [state-file (io/resource "state.edn")]
    (with-open [r (io/reader state-file)]
      (edn/read (java.io.PushbackReader. r)))))


(defn write-state-local
  ""
  [state]
  (let [state-file (io/resource "state.edn")]
    (with-open [wr (clojure.java.io/writer state-file)]
      (.write wr (with-out-str (clojure.pprint/pprint state))))))

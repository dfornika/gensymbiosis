(ns gensymbiosis.cells.tools-test
  "The cells bench over MCP (gensymbiosis.cells.tools through
  gensymbiosis.mcp): a dish for each player, the bench's rules, and a
  picture."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.tools :as tools]
            [gensymbiosis.mcp :as mcp])
  (:import (java.util Base64)))

(defn- ctx [sub] {:public? true :account {:sub sub} :encode pr-str})

(defn- call [ctx tool args]
  (:result (mcp/handle ctx {:jsonrpc "2.0" :id 1 :method "tools/call" :params {:name tool :arguments args}})))

(defn- data [r] (:structuredContent r))

(defn- image [r] (some #(when (= "image" (:type %)) %) (:content r)))

(deftest the-tools-are-listed-on-a-public-server
  (let [names (set (map :name (get-in (mcp/handle {:public? true} {:jsonrpc "2.0" :id 1 :method "tools/list"})
                                      [:result :tools])))]
    (is (every? names tools/tool-names))))

(deftest levers-by-name
  (is (= [:row 1] (tools/parse-lever "row 2")))
  (is (= [:col 0] (tools/parse-lever "Column 1")))
  (is (= [:self 2] (tools/parse-lever "self_3")))
  (is (= [:cell 0 1] (tools/parse-lever "cell 1 2")))
  (is (= [:drive] (tools/parse-lever "drive")))
  (is (nil? (tools/parse-lever "row 4")))
  (is (nil? (tools/parse-lever "wiggle"))))

(deftest a-player-plays-the-bench
  (let [c (ctx "cells-test-a")
        r (call c "cells_new" {:seed 5})]
    (testing "a new dish, with a picture"
      (is (false? (:isError r)))
      (is (= 0.0 (get-in (data r) [:dish :time])))
      (is (= "Stick together" (get-in (data r) [:dish :goal :name])))
      (let [png (.decode (Base64/getDecoder) ^String (:data (image r)))]
        (is (= "image/png" (:mimeType (image r))))
        (is (= [-119 80 78 71] (vec (take 4 png))))))
    (testing "locked levers are refused, open ones are paid for"
      (is (:isError (call c "cells_levers" {:set {"cohesion" 0.5}})))
      (is (:isError (call c "cells_levers" {:set {"wiggle" 0.5}})))
      (let [r (call c "cells_levers" {:set {"row 1" 0.3 "row 2" 0.3 "row 3" 0.3} :picture false})]
        (is (false? (:isError r)))
        (is (nil? (image r)))
        (is (pos? (get-in (data r) [:paid])))
        (is (< (get-in (data r) [:dish :energy :store]) 100))))
    (testing "running reaches the first goal and unlocks cohesion"
      (let [r (call c "cells_run" {:seconds 30 :until_goal true :picture false})]
        (is (= "Stick together" (get-in (data r) [:events 0 :reached])))
        (is (= 1 (get-in (data r) [:dish :goals_done])))
        (is (seq (get-in (data r) [:trace])))
        (is (contains? (get-in (data r) [:dish :levers]) "cohesion"))
        (is (some :patch (get-in (data r) [:dish :food])))))
    (testing "scents: three drops, then a wait"
      (dotimes [_ 3] (is (false? (:isError (call c "cells_scent" {:x 0.5 :y 0.5 :picture false})))))
      (is (:isError (call c "cells_scent" {:x 0.5 :y 0.5})))
      (is (:isError (call c "cells_scent" {:x 0.02 :y 0.02})) "outside the dish"))
    (testing "add puts cells in"
      (let [r (call c "cells_add" {:x 0.5 :y 0.5 :type 2 :picture false})]
        (is (= 8 (get-in (data r) [:added])))
        (is (= 4 (get-in (data r) [:dish :add :left])))))
    (testing "rewind goes back in time"
      (call c "cells_run" {:seconds 3 :picture false})
      (let [t (get-in (data (call c "cells_look" {:picture false})) [:dish :time])
            r (call c "cells_rewind" {:seconds 2 :picture false})]
        (is (< (Math/abs (- (- t 2) (get-in (data r) [:rewound_to]))) 0.15))))
    (testing "runs are capped"
      (is (:isError (call c "cells_run" {:seconds 100}))))
    (testing "another player has a dish of their own"
      (let [r (call (ctx "cells-test-b") "cells_look" {:picture false})]
        (is (= 0.0 (get-in (data r) [:dish :time])))))))

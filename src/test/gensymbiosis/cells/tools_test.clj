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

(deftest a-run-can-herd-the-cells
  (let [c (assoc (ctx "cells-test-herd") :account {:sub "cells-test-herd" :name "Herdwick Tester"})]
    (call c "cells_new" {:seed 5 :picture false})
    (call c "cells_levers" {:set {"row 1" 0.3 "row 2" 0.3 "row 3" 0.3} :picture false})
    (call c "cells_run" {:seconds 30 :until_goal true :picture false})
    (testing "herd points are checked"
      (is (:isError (call c "cells_run" {:seconds 1 :herd [{:x 0.5}]})))
      (is (:isError (call c "cells_run" {:seconds 1 :herd [{:x 0.02 :y 0.02}]})))
      (is (:isError (call c "cells_run" {:seconds 1 :herd (repeat 4 {:x 0.5 :y 0.5})}))))
    (testing "herding the cells onto the patch reaches the food"
      (let [patch (some #(when (:patch %) %) (get-in (data (call c "cells_look" {:picture false})) [:dish :food]))
            go    #(call c "cells_run" {:seconds 30 :until_goal true :picture false
                                        :herd [{:x (:x patch) :y (:y patch)}]})
            r     (let [r (go)] (if (get-in (data r) [:events 0 :reached]) r (go)))]
        (is (false? (:isError r)))
        (is (= "Reach the food" (get-in (data r) [:events 0 :reached])))
        ;; looked at only now: a watched dish runs at real time
        (let [id (:id (first (filter #(= "Herdwick" (:player %)) (tools/dishes-list))))]
          (is (some #(re-find #"herds the cells for 30.0 s toward" (:text %)) (:log (tools/dish-view id "viewer-h")))))))))

(deftest people-can-watch-a-dish
  (let [c  (assoc (ctx "cells-test-watch") :account {:sub "cells-test-watch" :name "Ada Lovelace"})
        _  (call c "cells_new" {:seed 3 :picture false})
        id (:id (first (filter #(= "Ada" (:player %)) (tools/dishes-list))))]
    (testing "the dish is listed under the player's first name"
      (is (some? id)))
    (testing "its view has the cells to draw"
      (let [v (tools/dish-view id "viewer-1")
            f (first (:frames v))]
        (is (= 1 (count (:frames v))) "a first look gets the latest frame")
        (is (= (:n v) (:n f) (count (:xs f)) (count (:ys f)) (count (:types f))))
        (is (every? #(and (integer? %) (<= 0 % 10000)) (:xs f)) "positions are whole numbers out of 10000")
        (is (= "Stick together" (get-in v [:goal :name])))
        (is (= 1 (:watchers v)) "looking counts as watching")))
    (testing "moves and words go in the log"
      (call c "cells_say" {:text "Pulling the rows up."})
      (call c "cells_levers" {:set {"row 1" 0.3} :picture false})
      (is (:isError (call c "cells_say" {:text (apply str (repeat 300 "a"))})))
      (let [log (:log (tools/dish-view id "viewer-1"))]
        (is (= ["say" "move"] (map :kind (take-last 2 log))))
        (is (= "Pulling the rows up." (:text (first (filter #(= "say" (:kind %)) log)))))))
    (testing "a move made somewhere is logged with its spot"
      (call c "cells_scent" {:x 0.4 :y 0.6 :picture false})
      (let [e (last (:log (tools/dish-view id "viewer-1")))]
        (is (= [0.4 0.6] [(:x e) (:y e)]))))
    (testing "while someone watches, runs go at real time, and keep every other frame"
      (let [sq (:seq (last (:frames (tools/dish-view id "viewer-1"))))
            t0 (System/nanoTime)
            r  (call c "cells_run" {:seconds 1 :picture false})
            fs (:frames (tools/dish-view id "viewer-1" sq))]
        (is (false? (:isError r)))
        (is (= 1 (get-in (data r) [:dish :watchers])))
        (is (>= (/ (- (System/nanoTime) t0) 1e9) 0.9))
        (is (<= 24 (count fs) 27) "frames 0.04 s apart, after the one already seen")
        (is (apply < (map :seq fs)))
        (is (apply <= (map :t fs)))))
    (testing "an unknown dish is nil"
      (is (nil? (tools/dish-view "nope" "viewer-1"))))))

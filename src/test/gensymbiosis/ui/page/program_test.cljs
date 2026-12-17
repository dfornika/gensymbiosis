(ns gensymbiosis.ui.page.program-test
  (:require [cljs.test :refer [deftest is testing]]
            [datascript.core :as d]
            [gensymbiosis.ui.page.program :as program]))

(deftest parses-and-prints-cells
  (let [text "ignored\n;; == a ==\n(def x 1)\n\n;; == b-2 ==\n(def y (inc x))\n"
        cells (program/parse text)]
    (is (= [{:id "a" :source "(def x 1)"} {:id "b-2" :source "(def y (inc x))"}] cells))
    (is (= cells (program/parse (program/unparse cells))))))

(deftest the-known-good-program-is-whole
  (let [{:keys [values owners errors]} (program/evaluate program/known-good)]
    (is (= {} errors))
    (is (= #{:schema :controls :background :setup :step :draw :tap :emerge} (set (keys values))))
    (is (= "portals" (:emerge owners)))
    (is (= "step" (:step owners)))
    (is (= "draw" (:draw owners)))
    (is (every? :id (:controls values)))))

(deftest a-broken-cell-keeps-the-rest
  (let [{:keys [values owners errors]}
        (program/evaluate [{:id "ok" :source "(defn step [db f] [])"}
                           {:id "bad" :source "(defn draw [db f] (oops"}
                           {:id "later" :source "(defn tap [db f] [])"}])]
    (is (contains? errors "bad"))
    (is (fn? (:step values)))
    (is (nil? (:draw values)))
    (is (= "later" (:tap owners)))))

(deftest the-program-sees-math-datascript-and-hsl
  (let [{:keys [values errors]}
        (program/evaluate [{:id "c" :source "(def background [(Math/floor 2.5) (hsl 0 1 0.5) (count (d/q '[:find ?e :where [?e :a 1]] (d/db-with (d/empty-db) [{:a 1}])))])"}])]
    (is (= {} errors))
    (is (= [2 0xff0000 1] (:background values)))))

(deftest hsl-makes-colours
  (is (= 0xff0000 (program/hsl 0 1 0.5)))
  (is (= 0x00ff00 (program/hsl 120 1 0.5)))
  (is (= 0xffffff (program/hsl 0 0 1))))

(defn- walk-robot
  "Run the known-good step for `seconds` on one robot, picked or not, and
  return where it ends up and how many frames it stood still."
  [seconds picked?]
  (let [{:keys [values]} (program/evaluate program/known-good)
        step  (:step values)
        conn  (d/create-conn (:schema values))
        _     (d/transact! conn [{:db/id -1 :mote/x 0.5 :mote/y 0.5 :mote/vx 0.1 :mote/vy 0 :mote/r 1
                                  :mote/organism {:kind :host :id "h1" :genome [] :state :S}}])
        eid   (ffirst (d/q '[:find ?e :where [?e :mote/organism]] @conn))
        dt    (/ 1 30)]
    (loop [t 0 still 0]
      (let [before (d/pull @conn [:mote/x :mote/y] eid)]
        (if (>= t seconds)
          [before still]
          (let [{:keys [tx]} (step @conn {:t t :dt dt :width 800 :height 600 :pixel 1
                                         :settings {:count 0 :speed 1 :hue 0 :size 5}
                                         :picked (when picked? eid)})]
            (d/transact! conn (vec (remove #(and (vector? %) (= :db/retractEntity (first %)) (not= eid (second %))) tx)))
            (recur (+ t dt) (if (= before (d/pull @conn [:mote/x :mote/y] eid)) (inc still) still))))))))

(deftest robots-walk-in-bursts-and-stand-still-when-picked
  (let [[at still] (walk-robot 6 false)]
    (is (not= {:mote/x 0.5 :mote/y 0.5} at) "a robot gets somewhere")
    (is (< 10 still 170) "and pauses along the way, but not the whole time"))
  (let [[at _] (walk-robot 3 true)]
    (is (= {:mote/x 0.5 :mote/y 0.5} at) "a picked robot doesn't move")))

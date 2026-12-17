(ns gensymbiosis.ui.page.engine-test
  (:require [cljs.test :refer [deftest is testing]]
            [datascript.core :as d]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.program :as program]))

(def size {:width 800 :height 600})

(defn- motes []
  (count (d/q '[:find ?e :where [?e :mote/x]] @(:conn @engine/!run))))

(deftest the-known-good-page-runs
  (engine/reset-page!)
  (is (= 90 (motes)) "setup made the Motes slider's count")
  (is (= 90 (get-in @engine/!ui [:settings :count])))
  (let [{:keys [shapes background]} (engine/frame! (assoc size :dt 0.016))]
    (is (= 244 (count shapes)) "two wormholes of 32 shapes, then a halo and a core per mote")
    (is (number? background)))
  (testing "a tap throws a burst, and the count drifts back one per frame"
    (engine/tap! (assoc size :x 400 :y 300))
    (is (= 106 (motes)))
    (engine/frame! (assoc size :dt 0.016))
    (is (= 105 (motes))))
  (testing "sliders are settings in the world"
    (engine/set-setting! :count 10)
    (is (= 10 (get (engine/settings-of @(:conn @engine/!run)) :count)))))

(deftest a-broken-edit-falls-back-to-what-worked
  (engine/reset-page!)
  (engine/frame! (assoc size :dt 0.016))
  (engine/apply-cell! "draw" "(defn draw [db frame] (throw (ex-info \"boom\" {})))")
  (let [{:keys [shapes]} (engine/frame! (assoc size :dt 0.016))]
    (is (empty? shapes) "the frame that threw draws nothing")
    (is (re-find #"boom" (get-in @engine/!ui [:errors "draw"]))))
  (let [{:keys [shapes]} (engine/frame! (assoc size :dt 0.016))]
    (is (= 244 (count shapes)) "the next frame uses the draw that worked"))
  (testing "the edited source is still what the code view shows"
    (is (re-find #"boom" (some #(when (= "draw" (:id %)) (:source %)) (:cells @engine/!ui)))))
  (testing "a cell that doesn't even read keeps the old hook too"
    (engine/apply-cell! "step" "(defn step [db")
    (is (get-in @engine/!ui [:errors "step"]))
    (engine/frame! (assoc size :dt 0.016))
    (is (= 90 (motes))))
  (testing "reset brings back the known-good program and a fresh world"
    (engine/reset-page!)
    (is (= {} (:errors @engine/!ui)))
    (is (= program/known-good (:cells @engine/!ui)))))

(deftest a-change-to-the-program-shows-at-once
  (engine/reset-page!)
  (engine/apply-cell! "draw" "(defn draw [db {:keys [width height]}] [{:shape :rect :x 0 :y 0 :w width :h height :color 0x112233}])")
  (is (= [{:shape :rect :x 0 :y 0 :w 800 :h 600 :color 0x112233}]
         (:shapes (engine/frame! (assoc size :dt 0.016))))))

(deftest pixel-mode-draws-a-floor
  (engine/reset-page!)
  (let [{:keys [shapes]} (engine/frame! (assoc size :dt 0.016 :pixel 3))
        floor (first (filter #(= :back (:layer %)) shapes))]
    (is (= :sprite (:shape floor)) "the environment's floor is a sprite under the rest")
    (is (= [267 200] [(get-in floor [:sprite :w]) (get-in floor [:sprite :h])])
        "one sprite pixel per canvas pixel")
    (is (= :station (get-in floor [:sprite :kind])) "home is a space station")))

(deftest a-bloom-is-drawn-where-the-canvas-has-one
  (engine/reset-page!)
  (engine/set-environments! {:canvas "marsh"
                             :envs [{:id "marsh" :bloom (apply str "f8" (repeat 1022 "0"))}]})
  (let [{:keys [shapes]} (engine/frame! (assoc size :dt 0.016))
        green (filter #(= 0x9ccc65 (:color %)) shapes)]
    (is (= 2 (count green)) "one wash per cell thick enough to see")
    (is (= [0 25] (mapv :x green)) "32 cells across 800 pixels")
    (is (< (:alpha (second green)) (:alpha (first green))) "thicker is brighter"))
  (engine/set-environments! {:canvas "home" :envs [{:id "home"}]})
  (is (= 244 (count (:shapes (engine/frame! (assoc size :dt 0.016))))) "and none where there isn't")
  (engine/set-environments! nil))

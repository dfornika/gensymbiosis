(ns gensymbiosis.ui.page.engine-test
  "What the canvas keeps itself: dust, the floor, which world it shows, carrying robots."
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.life.station :as station]
            [gensymbiosis.ui.page.engine :as engine]))

(def size {:width 800 :height 600 :dt 0.016})

(defn- with-link [f]
  (let [sent (atom [])
        old  @engine/!link]
    (reset! engine/!link {:carry (fn [id x y d] (swap! sent conj [:carry id x y d]))})
    (try (f) (finally (reset! engine/!link old)))
    @sent))

(defn- fresh! []
  (engine/set-environments! nil)
  (engine/reset-here!))

(deftest the-canvas-starts-with-dust
  (fresh!)
  (is (= 70 (:dust (engine/counts))))
  (let [{:keys [shapes background]} (engine/frame! size)]
    (is (number? background))
    (is (= 70 (count shapes)) "one faint shape a speck")
    (is (every? #(< (:alpha %) 0.35) shapes) "and all of it faint")))

(deftest dust-drifts-and-stays-on-the-canvas
  (fresh!)
  (let [before (:specks @engine/!dust)
        sent   (with-link #(dotimes [_ 600] (engine/frame! size)))
        after  (:specks @engine/!dust)]
    (is (empty? sent) "the server hears nothing of it")
    (is (not= (map :x before) (map :x after)) "it moves")
    (is (every? #(and (<= 0 (:x %) 1) (<= 0 (:y %) 1)) after) "and wraps round the edges")))

(deftest a-tap-stirs-the-dust-near-it
  (fresh!)
  (swap! engine/!dust assoc :specks [{:x 0.52 :y 0.5 :vx 0 :vy 0 :r 1 :a 0.2 :phase 0}
                                     {:x 0.9 :y 0.9 :vx 0 :vy 0 :r 1 :a 0.2 :phase 0}])
  (is (true? (engine/tap! {:x 400 :y 300 :width 800 :height 600})))
  (let [[near far] (:specks @engine/!dust)]
    (is (pos? (:vx near)) "the speck near the tap is pushed away from it")
    (is (zero? (:vx far)) "the far one isn't"))
  (dotimes [_ 300] (engine/frame! size))
  (is (< (js/Math.hypot (:vx (first (:specks @engine/!dust))) (:vy (first (:specks @engine/!dust)))) 0.02)
      "and it settles back to a drift"))

(deftest pixel-mode-draws-a-floor
  (fresh!)
  (let [{:keys [shapes]} (engine/frame! (assoc size :pixel 3))
        floor (first (filter #(= :back (:layer %)) shapes))]
    (is (= :sprite (:shape floor)) "the environment's floor is a sprite under the rest")
    (is (= [267 200] [(get-in floor [:sprite :w]) (get-in floor [:sprite :h])])
        "one sprite pixel per canvas pixel")
    (is (= :station (get-in floor [:sprite :kind])) "home is a space station")))

(deftest a-bloom-is-drawn-where-the-canvas-has-one
  (fresh!)
  (engine/set-environments! {:canvas "marsh"
                             :envs [{:id "marsh" :bloom (apply str "f8" (repeat 1022 "0"))}]})
  (let [{:keys [shapes]} (engine/frame! size)
        bloom (some #(when (and (= :back (:layer %)) (= 32 (get-in % [:sprite :w]))) %) shapes)]
    (is (some? bloom) "as one 32 by 32 sprite")
    (is (= [15 8 0] (take 3 (get-in bloom [:sprite :data]))) "thick cells show, thin ones don't")
    (is (= 25 (* (:scale bloom) 1)) "stretched over the canvas"))
  (testing "and none where there isn't one"
    (engine/set-environments! {:canvas "home" :envs [{:id "home"}]})
    (is (not-any? :layer (:shapes (engine/frame! size)))))
  (engine/set-environments! nil))

(deftest a-robot-is-carried-and-put-down
  (fresh!)
  (battlefield/reset-field!)
  (battlefield/receive! {"robots" [7 500 500 0] "looks" (pr-str [{:id "h7" :hue 10 :genome []}])
                         "gates" "{}" "shots" [] "sparks" [] "wrecks" []})
  (let [sent (with-link
               (fn []
                 (is (engine/pick-robot! {:x 400 :y 300 :width 800 :height 600}) "picked")
                 (engine/carry! {:x 200 :y 150 :width 800 :height 600})
                 (is (= [0.25 0.25] (battlefield/position "h7")) "it's drawn under the pointer")
                 (engine/put-down!)))]
    (is (= [[:carry "h7" 0.25 0.25 false] [:carry "h7" 0.25 0.25 true]] sent)
        "the server hears where it's held, then where it's put down")
    (is (not (engine/carrying?)))))

(deftest a-page-can-look-at-another-world
  (engine/set-environments! {:canvas "home" :envs [{:id "home"} {:id "marsh"}]})
  (engine/look-at! nil)
  (is (= "home" (engine/shown-env)))
  (is (engine/station?))
  (engine/look-at! "marsh")
  (is (= "marsh" (engine/shown-env)))
  (is (not (engine/station?)))
  (engine/look-at! "home")
  (is (nil? @engine/!looking) "looking at the canvas's world follows the canvas again")
  (engine/set-environments! {:canvas "marsh" :envs [{:id "home"} {:id "marsh"}]})
  (is (= "marsh" (engine/shown-env))))

(deftest the-station-floor-lands-where-the-server-walks
  ;; A wide screen: the world is bigger than the floor picture can be, so
  ;; the picture is stretched over the world, walls and all.
  (let [ww 3900 wh 2600 px 3
        {:keys [sprite scale scale-y]} (engine/floor-sprite "home" ww wh px)
        {:keys [w h data]} sprite
        at (fn [x y] (nth data (+ (* w (int (* y h))) (int (* x w)))))]
    (is (< (js/Math.abs (- ww (* px scale w))) 1e-6) "the picture covers the world's width")
    (is (< (js/Math.abs (- wh (* px scale-y h))) 1e-6) "and its height")
    (doseq [c (range station/cols) r (range station/rows)
            :let [[x y] (station/centre [c r])
                  v (at x y)]]
      (if (station/walkable? x y)
        (is (not= 4 v) (str "floor drawn at walkable tile " [c r]))
        (is (contains? #{3 4 5} v) (str "a bulkhead drawn at wall tile " [c r]))))))

(deftest only-your-own-gate-ends-can-be-charged
  (let [old @battlefield/!field]
    (try
      (swap! battlefield/!field assoc
             :gates {"g-dunes" [0.06 0.5] "f-dunes" [0.13 0.5]}
             :gate-state {"g-dunes" [60 100 true 1 "dunes"] "f-dunes" [nil 100 true 3 "dunes"]})
      (is (= "dunes" (battlefield/own-gate-near 1 0.07 0.5)) "your own near end")
      (is (nil? (battlefield/own-gate-near 3 0.13 0.5)) "not an enemy's far end, even on their side")
      (is (= [["dunes" [60 100 true]]] (vec (battlefield/own-gates 1))))
      (finally (reset! battlefield/!field old)))))

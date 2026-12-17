(ns gensymbiosis.ui.page.engine-test
  "The canvas's own world: motes, portals, the floor, viruses passing through."
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.ui.page.engine :as engine]))

(def size {:width 800 :height 600 :dt 0.016})

(defn- with-link [f]
  (let [sent (atom [])
        old  @engine/!link]
    (reset! engine/!link {:through       (fn [p ms] (swap! sent conj [:through p ms]) true)
                          :portal-update (fn [id ch] (swap! sent conj [:update id ch]) true)
                          :carry         (fn [id x y d] (swap! sent conj [:carry id x y d]))})
    (try (f) (finally (reset! engine/!link old)))
    @sent))

(defn- portal [id] (some #(when (= id (:id %)) %) (:portals @engine/!portals)))

(defn- fresh! []
  (engine/set-environments! nil)
  (engine/set-portals! {:portals engine/local-portals})
  (engine/reset-here!))

(deftest the-canvas-starts-with-motes-and-two-portals
  (fresh!)
  (is (= {:motes 90 :portals 2} (select-keys (engine/counts) [:motes :portals])))
  (let [{:keys [shapes background]} (engine/frame! size)]
    (is (number? background))
    (is (< 200 (count shapes) 300) "motes and portals are drawn")))

(deftest a-tap-throws-a-burst
  (fresh!)
  (let [notes (engine/tap! {:x 400 :y 300 :width 800 :height 600})]
    (is (= 2 (count notes)) "with a chord")
    (is (= 106 (:motes (engine/counts)))))
  (engine/frame! size)
  (is (= 105 (:motes (engine/counts))) "and the count drifts back one a frame"))

(deftest a-mote-in-a-mouth-is-thrown-in
  (fresh!)
  (swap! engine/!run assoc :t 10 :sent-at 0)
  (let [{:keys [x y]} (portal "p1")
        sent (with-link
               (fn []
                 (swap! engine/!run update :motes conj
                        {:x x :y y :vx 0 :vy 0 :r 1 :born 0 :hue 42 :notes ["C4"]})
                 (engine/frame! size)))
        into-p1 (some (fn [[k p ms]] (when (and (= :through k) (= "p1" p)) ms)) sent)]
    (is (some #(and (= 42 (:hue %)) (= ["C4"] (:notes %))) into-p1)
        "it went to the server as data, hue and melody included")
    (is (not-any? #(= 42 (:hue %)) (:motes @engine/!run)) "and left this page")))

(deftest motes-come-back-out-of-the-far-side
  (fresh!)
  (engine/emerge! "p2" [{:r 2 :hue 77 :vx 0.1 :vy 0 :notes ["E5" "G5"]}
                        {:organism {:id "h3" :kind :host :genome []}}])
  (let [{:keys [notes]} (engine/frame! size)
        m (some #(when (= 77 (:hue %)) %) (:motes @engine/!run))
        {:keys [ox oy]} (portal "p2")]
    (is (some? m) "the mote is in the world")
    (is (< (js/Math.abs (- ox (:x m))) 0.01))
    (is (< (js/Math.abs (- oy (:y m))) 0.01) "at the portal's far side")
    (is (= ["E5" "G5"] (:notes m)) "with its melody")
    (is (some #{"E5"} notes) "it sings as it arrives")
    (is (zero? (:organisms (engine/counts))) "a robot is left to the server's battlefield")))

(deftest viruses-pass-through-and-are-drawn
  (fresh!)
  (engine/emerge! "p1" (vec (repeat 45 {:organism {:id "v1" :kind :virus :hue 300 :genome []}})))
  (let [{:keys [shapes]} (engine/frame! size)]
    (is (= 40 (:organisms (engine/counts))) "at most 40 at a time")
    (is (some #(= :sprite (:shape %)) shapes) "as sprites")))

(deftest rings-drag
  (fresh!)
  (let [{:keys [x y]} (portal "p1")]
    (is (engine/grab! {:x (* 800 x) :y (* 600 y) :width 800 :height 600}))
    (engine/drag! {:x 400 :y 300 :width 800 :height 600})
    (let [sent (with-link engine/drop!)]
      (is (= [[:update "p1" {:x 0.5 :y 0.5 :ox 0.78 :oy 0.72}]] sent)))
    (is (= 0.5 (:x (portal "p1"))))))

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

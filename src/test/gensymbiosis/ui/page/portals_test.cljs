(ns gensymbiosis.ui.page.portals-test
  "Portals on the page: motes thrown in, motes coming back, rings dragged."
  (:require [cljs.test :refer [deftest is testing]]
            [datascript.core :as d]
            [gensymbiosis.ui.page.engine :as engine]))

(def size {:width 800 :height 600 :dt 0.016})

(defn- db [] @(:conn @engine/!run))

(defn- portal [id] (d/pull (db) '[*] [:portal/id id]))

(defn- with-link [f]
  (let [sent (atom [])
        old  @engine/!link]
    (reset! engine/!link {:through       (fn [p ms] (swap! sent conj [:through p ms]) true)
                          :portal-update (fn [id ch] (swap! sent conj [:update id ch]) true)})
    (try (f) (finally (reset! engine/!link old)))
    @sent))

(deftest the-known-good-page-has-two-portals
  (engine/reset-page!)
  (is (= {:motes 90 :portals 2} (select-keys (engine/counts) [:motes :portals])))
  (is (= "prism" (:portal/kind (portal "p1")))))

(deftest a-mote-in-a-mouth-is-thrown-in
  (engine/reset-page!)
  (swap! engine/!run assoc :t 10 :sent-at 0)
  (let [{:portal/keys [x y]} (portal "p1")
        sent (with-link
               (fn []
                 (d/transact! (:conn @engine/!run)
                              [{:mote/x x :mote/y y :mote/vx 0 :mote/vy 0 :mote/r 1 :mote/born 0
                                :mote/hue 42 :mote/notes ["C4"]}])
                 (engine/frame! size)))
        into-p1 (some (fn [[k p ms]] (when (and (= :through k) (= "p1" p)) ms)) sent)]
    (is (some #(and (= 42 (:hue %)) (= ["C4"] (:notes %))) into-p1)
        "it went to the server as data, hue and melody included")
    (is (empty? (d/q '[:find ?e :where [?e :mote/hue 42]] (db))) "and left this page")))

(deftest motes-come-back-out-of-the-far-side
  (engine/reset-page!)
  (engine/set-setting! :count 91)
  (engine/emerge! "p2" [{:r 2 :hue 77 :vx 0.1 :vy 0 :notes ["E5" "G5"]
                         :form '(fn [t] {:r 1.5 :hue 10})}])
  (let [{:keys [notes shapes]} (engine/frame! size)
        [m] (d/q '[:find [(pull ?e [*]) ...] :where [?e :mote/hue 77]] (db))
        {:portal/keys [ox oy]} (portal "p2")]
    (is (some? m) "the mote is in the world")
    (is (< (js/Math.abs (- ox (:mote/x m))) 0.01))
    (is (< (js/Math.abs (- oy (:mote/y m))) 0.01) "at the portal's far side")
    (is (= ["E5" "G5"] (:mote/notes m)) "with its melody")
    (is (string? (:mote/form m)) "and its own program, kept as text")
    (is (some #{"E5"} notes) "it sings as it arrives")
    (is (= 246 (count shapes)) "and is drawn")))

(deftest a-mote-program-that-breaks-does-no-harm
  (engine/reset-page!)
  (engine/set-setting! :count 92)
  (engine/emerge! "p1" [{:r 1 :hue 5 :form '(fn [t] (/ nope t))}
                        {:r 1 :hue 6 :form '(fn [t] "not a map")}])
  (engine/frame! size)
  (is (= 248 (count (:shapes (engine/frame! size)))))
  (is (= {} (:errors @engine/!ui))))

(deftest page-compile-and-read
  (engine/reset-page!)
  (is (= {:value 6} (engine/eval-pushed! "((page/compile \"(fn [t] (* 2 t))\") 3)")))
  (is (= {:value 4} (engine/eval-pushed! "((page/compile '(fn [t] (* 2 t))) 2)")) "a form works too")
  (is (= {:value nil} (engine/eval-pushed! "(page/compile \"(fn [\")")))
  (is (= {:value {:a 1}} (engine/eval-pushed! "(page/read \"{:a 1}\")"))))

(deftest the-servers-portals-go-into-the-world
  (engine/reset-page!)
  (engine/set-portals! {:portals [{:id "p1" :kind "prism" :x 0.1 :y 0.1 :ox 0.9 :oy 0.9 :to "p7"}
                                  {:id "p7" :kind "breed" :x 0.5 :y 0.5 :ox 0.2 :oy 0.8}
                                  {:id "p9" :kind "past" :x 0.3 :y 0.6 :ox 0.6 :oy 0.3}]
                        :auto? true :kinds [{:kind "prism"}]})
  (is (= 3 (:portals (engine/counts))))
  (is (= "p7" (:portal/to (portal "p1"))))
  (is (seq (filter #(and (= :rect (:shape %)) (= 0.95 (:alpha %))) (:shapes (engine/frame! size))))
      "a link is drawn as a shuttle route, with its shuttle")
  (engine/set-portals! {:portals [{:id "p1" :kind "prism" :x 0.1 :y 0.1 :ox 0.9 :oy 0.9}]})
  (is (= 1 (:portals (engine/counts))))
  (is (nil? (:portal/to (portal "p1"))) "unlinked")
  (testing "a fresh world keeps the server's portals"
    (engine/reset-here!)
    (is (= 1 (:portals (engine/counts)))))
  (engine/set-portals! {:portals engine/local-portals}))

(deftest rings-drag
  (engine/reset-page!)
  (let [{:portal/keys [x y]} (portal "p1")
        sent (with-link
               (fn []
                 (is (engine/grab! {:x (* 800 x) :y (* 600 y) :width 800 :height 600}))
                 (engine/drag! {:x 400 :y 150 :width 800 :height 600})
                 (engine/drop!)))]
    (is (= 0.5 (:portal/x (portal "p1"))))
    (is (= [:update "p1" {:x 0.5 :y 0.25 :ox 0.78 :oy 0.72}] (first sent)) "and the server is told"))
  (is (not (engine/grab! {:x 400 :y 590 :width 800 :height 600})) "nowhere near a ring: a tap")
  (engine/set-portals! {:portals engine/local-portals}))

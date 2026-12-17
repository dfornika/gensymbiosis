(ns gensymbiosis.ui.page.life-test
  "Hosts and viruses on the page: they come out of portals, a virus infects
  the host it touches, and they go back in."
  (:require [cljs.test :refer [deftest is testing]]
            [datascript.core :as d]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.program :as program]))

(def size {:width 800 :height 600 :dt 0.016})

(defn- db [] @(:conn @engine/!run))

(defn- organisms []
  (d/q '[:find [?o ...] :where [_ :mote/organism ?o]] (db)))

(def host {:id "h1" :kind :host :state :S :hue 120
           :genome (:tinker modules/host-genomes)})

(def virus {:id "v2" :kind :virus :hue 300 :genome (:worm modules/virus-genomes)})

(deftest genes-run-the-same-in-the-browser
  (is (= {:out [6 7 :divide] :spent? false}
         (select-keys (genes/express '[(map inc) (tag (> 6) :divide)] [5 6]) [:out :spent?])))
  (is (genes/dud? '(eval 1)))
  (let [{:keys [values errors]}
        (program/evaluate [{:id "c" :source "(def background (:out (life/express '[(map (* 2))] [1 2])))"}])]
    (is (= {} errors))
    (is (= [2 4] (:background values)) "the program sees them as life/..."))
  (testing "and the ribosome"
    (is (= (dna/proteins (:worm modules/virus-genomes)) '[(coat 3) (tag odd? :virion)]))
    (let [{:keys [values errors]}
          (program/evaluate [{:id "c" :source "(def background (life/proteins (life/assemble '[(gene (map inc) (receptor 2))])))"}])]
      (is (= {} errors))
      (is (= '[(map inc) (receptor 2)] (:background values))))))

(deftest a-virus-infects-the-host-it-touches
  (engine/reset-page!)
  (engine/set-setting! :speed 0)
  (engine/emerge! "p1" [{:r 1.8 :hue 120 :vx 0 :vy 0 :organism host}
                        {:r 0.9 :hue 300 :vx 0 :vy 0 :organism virus}])
  (engine/frame! size)
  (let [[h & more] (organisms)]
    (is (empty? more) "the virus is used up")
    (is (= :I (:state h)) "the host is infected")
    (is (= "v2" (get-in h [:infection :virus])))
    (is (some? (dna/find-segment (:genome h) (:genome virus))) "with the virus's bytes in its genome")
    (is (some #{'(tag odd? :virion)} (dna/proteins (:genome h))) "so it makes the virus's proteins")
    (is (= 1 (:organisms (engine/counts))))))

(deftest organisms-are-drawn-with-the-census
  (engine/reset-page!)
  (engine/set-setting! :count 90)
  (try
    (engine/set-census! {:census {:S 3 :I 1 :R 0} :history [[3 1 0 2] [2 2 0 4] [1 3 0 5]]})
    (let [before (count (:shapes (engine/frame! size)))]
      (engine/emerge! "p2" [{:r 1.8 :hue 120 :vx 0 :vy 0 :organism (assoc host :state :R)}])
      (let [{:keys [shapes]} (engine/frame! size)]
        (is (some #(= :ring (:shape %)) shapes) "a host has a ring for its state")
        (is (<= (+ before 1) (count shapes)))
        (is (some #(= :line (:shape %)) shapes) "and the census is a chart")))
    (finally (engine/set-census! nil))))

(deftest an-organism-in-a-mouth-goes-back-to-the-server
  (engine/reset-page!)
  (swap! engine/!run assoc :t 10 :sent-at 0)
  (let [{:portal/keys [x y]} (d/pull (db) '[*] [:portal/id "p1"])
        sent (atom [])
        old  @engine/!link]
    (reset! engine/!link {:through (fn [p ms] (swap! sent conj [p ms]) true)})
    (try
      (d/transact! (:conn @engine/!run)
                   [{:mote/x x :mote/y y :mote/vx 0 :mote/vy 0 :mote/r 1.8 :mote/born 0
                     :mote/organism host}])
      (engine/frame! size)
      (finally (reset! engine/!link old)))
    (is (some (fn [[p ms]] (and (= "p1" p) (some #(= "h1" (get-in % [:organism :id])) ms))) @sent)
        "it went to the server with its organism")
    (is (empty? (organisms)))))

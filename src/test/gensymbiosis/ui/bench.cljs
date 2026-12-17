(ns gensymbiosis.ui.bench
  "How long the canvas's own work takes each frame with n robots: the
  page program's step and draw, in SCI over DataScript, without Pixi's
  drawing. From the repo root:

    npx shadow-cljs compile bench && node out/bench.js 50 200 500

  A phone is several times slower than this machine; a frame has 16.7 ms
  at 60 fps."
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.program :as program]))

(defn- program-for
  "The known-good program with room for n organisms."
  [n]
  (mapv (fn [c] (update c :source str/replace "(def max-organisms 40)" (str "(def max-organisms " n ")")))
        program/known-good))

(defn- robots [n]
  (let [gs (vec (vals modules/host-genomes))]
    (for [i (range n)]
      {:mote/x (rand) :mote/y (rand) :mote/vx 0.05 :mote/vy 0.03 :mote/r 1.8 :mote/born 0
       :mote/organism {:id (str "h" i) :kind :host :state (rand-nth [:S :S :I :R]) :hue (rand-int 360)
                       :genome (nth gs (mod i (count gs)))}})))

(defn- ms [f]
  (let [t0 (js/performance.now)] (f) (- (js/performance.now) t0)))

(defn run [n]
  (engine/load! (program-for n) {:fresh? true})
  (engine/set-setting! :count 0)
  (d/transact! (:conn @engine/!run) (vec (robots n)))
  (let [frame {:width 390 :height 700 :dt 0.016 :pixel 2}
        _     (dotimes [_ 10] (engine/frame! frame))
        times (sort (repeatedly 60 #(ms (fn [] (engine/frame! frame)))))
        shapes (count (:shapes (engine/frame! frame)))]
    {:n n :organisms (:organisms (engine/counts)) :shapes shapes
     :mean (/ (reduce + times) (count times)) :p95 (nth times 56)}))

(defn main [& sizes]
  (doseq [n (map js/parseInt (or (seq sizes) ["50" "200" "500"]))]
    (let [{:keys [organisms shapes mean p95]} (run n)]
      (println (.toFixed mean 1) "ms/frame mean," (.toFixed p95 1) "p95 |" organisms "robots," shapes "shapes"))))

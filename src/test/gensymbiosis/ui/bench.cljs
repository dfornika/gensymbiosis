(ns gensymbiosis.ui.bench
  "How long the canvas's own work takes each frame with n robots, without
  Pixi's drawing: moving and drawing the motes and portals
  (gensymbiosis.ui.page.engine), taking in the server's battle snapshots
  (about one every 12 frames) and working out where every robot is now
  (gensymbiosis.ui.page.battlefield). From the repo root:

    npx shadow-cljs compile bench && node out/bench.js 50 200 500

  A phone is several times slower than this machine; a frame has 16.7 ms
  at 60 fps."
  (:require [gensymbiosis.life.modules :as modules]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.ui.page.engine :as engine]))

(defn- battle-message
  "A battle message like the server's, with n robots and their looks."
  [n]
  (let [gs (vec (vals modules/host-genomes))]
    {"robots" (vec (mapcat (fn [i] [i (rand-int 1000) (rand-int 1000) (bit-shift-left (mod i 4) 3)]) (range n)))
     "looks"  (pr-str (vec (for [i (range n)]
                             {:id (str "h" i) :hue (rand-int 360) :genome (nth gs (mod i (count gs)))})))
     "gates"  (pr-str {"marsh" [100 500]})
     "shots"  (vec (repeat (quot n 10) [100 100 300 300]))
     "sparks" (vec (repeat (quot n 20) [200 200]))
     "wrecks" []}))

(defn- ms [f]
  (let [t0 (js/performance.now)] (f) (- (js/performance.now) t0)))

(defn run [n]
  (engine/reset-here!)
  (battlefield/reset-field!)
  (let [msg   (battle-message n)
        frame {:width 585 :height 1050 :dt 0.016 :pixel 2}
        one   (fn [i]
                (when (zero? (mod i 12)) (battlefield/receive! msg))
                (count (:shapes (engine/frame! frame)))
                (count (battlefield/positions)))
        _     (dotimes [i 12] (one i))
        times (sort (map (fn [i] (ms #(one i))) (range 120)))]
    {:n n :robots (battlefield/count-robots) :shapes (count (:shapes (engine/frame! frame)))
     :mean (/ (reduce + times) (count times)) :p95 (nth times 113)}))

(defn main [& sizes]
  (doseq [n (map js/parseInt (or (seq sizes) ["50" "200" "500"]))]
    (let [{:keys [robots shapes mean p95]} (run n)]
      (println (.toFixed mean 2) "ms/frame mean," (.toFixed p95 2) "p95 |" robots "robots," shapes "shapes"))))

(ns gensymbiosis.bench
  "How long a world's tick takes with n robots, and where the time goes.
  From the repo root:

    clojure -M:dev -m gensymbiosis.bench 50 200 500

  prints one line per size: milliseconds per tick (mean and 95th
  percentile) and the share spent in each phase. Fixed seed, so runs
  compare."
  (:require [gensymbiosis.battle :as battle]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.world :as world]))

(def phases
  "Functions in gensymbiosis.world timed on their own."
  ['think 'feed 'read-organism 'express-timers 'census-of 'step-viruses 'record-deaths 'divide])

(defn- timed [acc k f]
  (fn [& args]
    (let [t0 (System/nanoTime)
          r  (apply f args)]
      (swap! acc update k (fnil + 0) (- (System/nanoTime) t0))
      r)))

(defn world-of
  "A world that holds about n robots: room for them, food for them."
  [n]
  (let [p (assoc world/default-params
                 :min-hosts n :max-hosts n :max-viruses (* 3 (quot n 2))
                 :nutrients (* 8 n))]
    (loop [s (world/seeded p) i 0]
      (if (or (>= (count (:hosts s)) n) (> i 400)) s (recur (world/step s) (inc i))))))

(defn run
  "Ticks a world of about n robots `ticks` times after warming up.
  -> {:n :hosts :viruses :mean-ms :p95-ms :phases {phase share}}"
  [n & {:keys [ticks warm] :or {ticks 100 warm 30}}]
  (rng/with-seed 7
    (fn []
      (let [s0   (world-of n)
            s1   (nth (iterate world/step s0) warm)
            acc  (atom {})
            vars (into {} (for [k phases] [k (ns-resolve 'gensymbiosis.world k)]))
            orig (update-vals vars deref)]
        (try
          (doseq [[k v] vars] (alter-var-root v (fn [f] (timed acc k f))))
          (let [times (volatile! [])
                s     (reduce (fn [s _]
                                (let [t0 (System/nanoTime)
                                      s' (world/step s)]
                                  (vswap! times conj (/ (- (System/nanoTime) t0) 1e6))
                                  s'))
                              s1 (range ticks))
                total (* 1e6 (reduce + @times))
                ts    (sort @times)]
            {:n n :hosts (count (:hosts s)) :viruses (count (:viruses s))
             :mean-ms (/ (reduce + ts) (count ts))
             :p95-ms  (nth ts (int (* 0.95 (dec (count ts)))))
             ;; A battle step (gensymbiosis.battle), ten of which go with
             ;; every two ticks.
             :move-ms (let [bury (fn [s _ _] s)
                            s    (nth (iterate #(battle/clear-events (battle/step % bury)) s) 20)
                            t0   (System/nanoTime)]
                        (reduce (fn [s _] (battle/clear-events (battle/step s bury))) s (range 100))
                        (/ (- (System/nanoTime) t0) 1e8))
             :phases  (into (sorted-map) (for [[k ns] @acc] [k (/ ns total)]))})
          (finally
            (doseq [[k v] vars] (alter-var-root v (constantly (orig k))))))))))

(defn -main [& sizes]
  (doseq [n (map parse-long (or (seq sizes) ["50" "200" "500"]))]
    (let [{:keys [hosts viruses mean-ms p95-ms move-ms phases]} (run n)]
      (println (format "%4d robots (%d hosts, %d viruses): %.1f ms/tick mean, %.1f p95, %.1f ms/battle step | %s"
                       n hosts viruses mean-ms p95-ms move-ms
                       (clojure.string/join " " (for [[k v] phases] (format "%s %.0f%%" k (* 100 v)))))))
    (flush))
  (shutdown-agents))

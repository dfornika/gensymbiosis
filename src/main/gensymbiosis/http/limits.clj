(ns gensymbiosis.http.limits
  "How much one account's agents and scripts may ask of a public server:
  so many requests a minute, and only a couple at a time.")

(def public-limits
  "Per account: at most :calls requests in any :window-ms, :in-flight at once."
  {:calls 120 :window-ms 60000 :in-flight 2})

(defn rate-limiter
  "A fresh limiter: (try-acquire! limiter key now-ms) is true if `key` may
  go ahead (and must later call release!), false if it's over a limit."
  ([] (rate-limiter public-limits))
  ([limits] {:limits limits :state (atom {})}))

(defn try-acquire! [{:keys [limits state]} k now]
  (let [{:keys [calls window-ms in-flight]} limits
        ok? (volatile! false)]
    (swap! state update k
           (fn [{:keys [start n busy] :or {start now n 0 busy 0}}]
             (let [[start n] (if (>= (- now start) window-ms) [now 0] [start n])]
               (if (and (< n calls) (< busy in-flight))
                 (do (vreset! ok? true) {:start start :n (inc n) :busy (inc busy)})
                 (do (vreset! ok? false) {:start start :n n :busy busy})))))
    @ok?))

(defn release! [{:keys [state]} k]
  (swap! state update-in [k :busy] #(max 0 (dec (or % 1)))))

(defn limited
  "Call (f) if `k` is within `limiter`'s limits, else answer 429."
  [limiter k f]
  (if (try-acquire! limiter k (System/currentTimeMillis))
    (try (f) (finally (release! limiter k)))
    {:status 429 :headers {"Retry-After" "5" "Content-Type" "application/json"}
     :body "{\"error\":\"too many requests; slow down a little\"}"}))

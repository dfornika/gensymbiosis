(ns gensymbiosis.http.mcp-api
  "POST /mcp: the MCP server (gensymbiosis.mcp) over Streamable HTTP, with
  plain JSON responses and no server-sent event stream.

  Two kinds. Locally, every tool, for whoever has the server's admin token
  (and evolution on). On a public server, the admin kind is gone, as is
  everything else that runs code sent from outside; instead an agent acting
  for a signed-in person, with one of their access tokens (see
  gensymbiosis.accounts), gets the public tools: looking and experimenting
  on copies. The sign-in gate (gensymbiosis.http.auth-api) checks the token;
  here each account gets a few calls a second and two at a time."
  (:require [gensymbiosis.config :as config]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.mcp :as mcp]
            [clojure.string :as str]
            [muuntaja.core :as m]))

(defn parse-origins
  "A comma-separated string (or a collection) of origins, as a set, with
  blanks and trailing slashes dropped."
  [origins]
  (->> (if (string? origins) (str/split origins #",") origins)
       (map #(str/replace (str/trim (str %)) #"/+$" ""))
       (remove str/blank?)
       set))

(defn local-origin?
  "Browsers send Origin; MCP clients like Claude Code don't. Refusing other
  origins stops a web page from driving the server through DNS rebinding.
  Allowed: no Origin, an http(s) localhost origin on any port, or one of
  `allowed` (exact match)."
  ([origin] (local-origin? #{} origin))
  ([allowed origin]
   (or (nil? origin)
       (boolean (re-matches #"https?://(localhost|127\.0\.0\.1|\[::1\])(:\d+)?" origin))
       (contains? allowed origin))))

(defn wrap-local-origin [handler allowed]
  (fn [request]
    (if (local-origin? allowed (get-in request [:headers "origin"]))
      (handler request)
      {:status 403 :body {:error "origin not allowed"}})))

(defn- encode-json [x]
  (slurp (m/encode "application/json" x)))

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
           (fn [{:keys [start n busy] :or {start now n 0 busy 0} :as e}]
             (let [[start n] (if (>= (- now start) window-ms) [now 0] [start n])]
               (if (and (< n calls) (< busy in-flight))
                 (do (vreset! ok? true) {:start start :n (inc n) :busy (inc busy)})
                 (do (vreset! ok? false) (assoc e :start start :n n :busy busy))))))
    @ok?))

(defn release! [{:keys [state]} k]
  (swap! state update-in [k :busy] #(max 0 (dec (or % 1)))))

(defn wrap-account-limits
  "Public /mcp: only with an access token (the gate puts its account on
  the request as :gensymbiosis.http.auth-api/account, with :token-id), and
  within `limiter`'s limits."
  [handler limiter]
  (fn [request]
    (let [a (:gensymbiosis.http.auth-api/account request)]
      (cond
        (not (:token-id a))
        {:status 401
         :headers {"WWW-Authenticate" "Bearer"}
         :body {:error "an access token is needed: make one on /auth once you're signed in"}}

        (not (try-acquire! limiter (:sub a) (System/currentTimeMillis)))
        {:status 429 :headers {"Retry-After" "5"} :body {:error "too many calls; slow down a little"}}

        :else
        (try (handler request) (finally (release! limiter (:sub a))))))))

(defn- handler [ctx]
  (fn [request]
    (if-some [out (mcp/handle-payload ctx (:body-params request))]
      {:status 200 :body out}
      {:status 202})))

(defn routes [{:keys [config genome store habitat world environments]}]
  (let [ctx {:genome genome
             :store store
             :habitat habitat
             :world world
             :environments environments
             :equiv evolve-api/json-equiv
             :json-safe evolve-api/json-safe
             :encode encode-json}
        origins (parse-origins (get-in config [:http :allowed-origins]))
        get-405 {:handler (fn [_] {:status 405 :headers {"Allow" "POST"}})}]
    (if (config/public? config)
      [["/mcp"
        {:no-doc true
         :middleware [[wrap-local-origin origins]
                      [wrap-account-limits (rate-limiter)]]
         :post {:handler (handler (assoc ctx :public? true))}
         :get get-405}]]
      [["/mcp"
        {:no-doc true
         :public? false
         ;; Every MCP call needs evolution on and the bearer token, reads included.
         :middleware [[wrap-local-origin origins]
                      (evolve-api/wrap-writes (:evolve config))]
         :post {:handler (handler ctx)}
         :get get-405}]])))

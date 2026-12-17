(ns gensymbiosis.http.mcp-api
  "POST /mcp: the MCP server (gensymbiosis.mcp) over Streamable HTTP, with
  plain JSON responses and no server-sent event stream."
  (:require [gensymbiosis.http.evolve-api :as evolve-api]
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

(defn routes [{:keys [config genome store habitat world environments]}]
  (let [ctx {:genome genome
             :store store
             :habitat habitat
             :world world
             :environments environments
             :equiv evolve-api/json-equiv
             :json-safe evolve-api/json-safe
             :encode encode-json}]
    [["/mcp"
      {:no-doc true
       :public? false
       ;; Every MCP call needs evolution on and the bearer token, reads included.
       :middleware [[wrap-local-origin (parse-origins (get-in config [:http :allowed-origins]))]
                    (evolve-api/wrap-writes (:evolve config))]
       :post {:handler (fn [request]
                         (if-some [out (mcp/handle-payload ctx (:body-params request))]
                           {:status 200 :body out}
                           {:status 202}))}
       :get {:handler (fn [_] {:status 405 :headers {"Allow" "POST"}})}}]]))

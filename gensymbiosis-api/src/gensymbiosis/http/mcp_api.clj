(ns gensymbiosis.http.mcp-api
  "POST /mcp: the MCP server (gensymbiosis.mcp) over Streamable HTTP, with
  plain JSON responses and no server-sent event stream."
  (:require [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.mcp :as mcp]
            [muuntaja.core :as m]))

(defn local-origin?
  "Browsers send Origin; MCP clients like Claude Code don't. Refusing other
  origins stops a web page from driving the server through DNS rebinding."
  [origin]
  (or (nil? origin)
      (boolean (re-matches #"https?://(localhost|127\.0\.0\.1|\[::1\])(:\d+)?" origin))))

(defn wrap-local-origin [handler]
  (fn [request]
    (if (local-origin? (get-in request [:headers "origin"]))
      (handler request)
      {:status 403 :body {:error "origin not allowed"}})))

(defn- encode-json [x]
  (slurp (m/encode "application/json" x)))

(defn routes [{:keys [config genome store]}]
  (let [ctx {:genome genome
             :store store
             :equiv evolve-api/json-equiv
             :encode encode-json}]
    [["/mcp"
      {:no-doc true
       ;; Every MCP call needs evolution on and the bearer token, reads included.
       :middleware [wrap-local-origin (evolve-api/wrap-writes (:evolve config))]
       :post {:handler (fn [request]
                         (if-some [out (mcp/handle-payload ctx (:body-params request))]
                           {:status 200 :body out}
                           {:status 202}))}
       :get {:handler (fn [_] {:status 405 :headers {"Allow" "POST"}})}}]]))

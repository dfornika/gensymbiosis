(ns gensymbiosis.system
  "Starting and stopping the parts of the app, kept as a plain map.

  The live Ring handler sits in an atom that the server reads on every
  request, so the handler can be rebuilt (new routes, new middleware) without
  restarting Jetty."
  (:require [clojure.tools.logging :as log]
            [gensymbiosis.config :as config]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.http.router :as router]
            [gensymbiosis.store :as store]
            [ring.adapter.jetty :as jetty]))

(defn rebuild-handler!
  "Rebuild the Ring handler from the system and the current extra middleware."
  [{:keys [handler middleware] :as system}]
  (reset! handler (router/app system @middleware))
  system)

(defn init
  "Everything except the HTTP server. Handy for tests."
  [config]
  (config/validate! config)
  (let [genome (evolve/create (:evolve config))]
    (rebuild-handler! {:config     config
                       :store      (store/create (:store config))
                       :genome     genome
                       :habitat    (habitat/start! (habitat/create genome))
                       :middleware (atom [])
                       :handler    (atom nil)})))

(defn loopback? [host]
  (contains? #{"127.0.0.1" "localhost" "::1"} host))

(defn start [config]
  (let [{:keys [handler] :as system} (init config)
        {:keys [host port]} (:http config)
        server (jetty/run-jetty (fn [request] (@handler request))
                                {:host host :port port :join? false})]
    (log/info "gensymbiosis listening on" (str host ":" port)
              "| evolution" (if (get-in config [:evolve :enabled?]) "ENABLED" "disabled"))
    (when-not (loopback? host)
      (log/warn "Listening on" host "so other machines that can reach this one can reach the server."
                "Reads are open to them; writes and /mcp still need the token."))
    (assoc system :server server)))

(defn stop [{:keys [server habitat] :as system}]
  (when server
    (.stop ^org.eclipse.jetty.server.Server server))
  (some-> habitat habitat/stop!)
  (dissoc system :server))

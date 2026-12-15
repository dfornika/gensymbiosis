(ns gensymbiosis.system
  "Starting and stopping the parts of the app, kept as a plain map.

  The live Ring handler sits in an atom that the server reads on every
  request, so the handler can be rebuilt (new routes, new middleware) without
  restarting Jetty."
  (:require [clojure.tools.logging :as log]
            [gensymbiosis.config :as config]
            [gensymbiosis.db :as db]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.journal :as journal]
            [gensymbiosis.page :as page]
            [gensymbiosis.playground :as playground]
            [gensymbiosis.portals :as portals]
            [gensymbiosis.http.router :as router]
            [gensymbiosis.store :as store]
            [ring.adapter.jetty :as jetty]))

(defn rebuild-handler!
  "Rebuild the Ring handler from the system and the current extra middleware."
  [{:keys [handler middleware] :as system}]
  (reset! handler (router/app system @middleware))
  system)

(defn- open-journal
  "With a database configured: replay its journal into the genome and the
  habitat, then keep recording. Returns the journal handle, or nil."
  [db-config genome hab pg ps]
  (when-let [db (db/connect db-config)]
    (let [{:keys [events versions broken world? program?]} (journal/replay! db genome hab pg ps)]
      (log/info "XTDB journal replayed:" events "events," versions "versions"
                (if world? "and the habitat's world" "(no saved world)")
                (if program? "and the page's program" "(no saved page program)"))
      (when (seq broken)
        (log/warn "These versions no longer compile and can't be called:" broken)))
    (journal/start! db genome hab pg ps)))

(defn init
  "Everything except the HTTP server. Handy for tests."
  [config]
  (config/validate! config)
  (let [genome (evolve/create (:evolve config))
        hab    (habitat/start! (habitat/create genome))
        pg     (page/create)
        ps     (portals/create pg)
        _      (portals/reset-portals! ps)]
    (-> {:config     config
         :store      (store/create (:store config))
         :genome     genome
         :habitat    hab
         :page       pg
         :portals    ps
         :journal    (open-journal (:db config) genome hab pg ps)
         :middleware (atom [])
         :handler    (atom nil)}
        playground/install!
        rebuild-handler!
        (doto (-> :portals portals/start!)))))

(defn loopback? [host]
  (contains? #{"127.0.0.1" "localhost" "::1"} host))

(defn start [config]
  (let [{:keys [handler] :as system} (init config)
        {:keys [host port]} (:http config)
        server (jetty/run-jetty (fn [request] (@handler request))
                                {:host host :port port :join? false})]
    (log/info "gensymbiosis listening on" (str host ":" port)
              "| evolution" (if (get-in config [:evolve :enabled?]) "ENABLED" "disabled")
              "| storage" (if (:journal system) "XTDB" "memory only"))
    (when-not (loopback? host)
      (log/warn "Listening on" host "so other machines that can reach this one can reach the server."
                "Reads are open to them; writes and /mcp still need the token."))
    (assoc system :server server)))

(defn stop [{:keys [server habitat journal] :as system}]
  (when server
    (.stop ^org.eclipse.jetty.server.Server server))
  (playground/stop-all!)
  (some-> (:portals system) portals/stop!)
  (some-> journal journal/stop!)
  (some-> habitat habitat/stop!)
  (dissoc system :server))

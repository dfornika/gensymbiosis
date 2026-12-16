(ns gensymbiosis.nrepl
  "An nREPL server inside the running app, so an editor (CIDER, Calva,
  Conjure) can connect to it. Off unless GENSYMBIOSIS_NREPL_PORT is set,
  and always on 127.0.0.1 only: whoever connects runs any code at all.

  nREPL isn't a dependency of the app itself. Start with the :nrepl alias
  (clojure -M:nrepl:run) to put it, and cider-nrepl, on the classpath; the
  server is found with requiring-resolve, so without them this logs a
  warning and does nothing."
  (:require [clojure.java.io :as io]
            [clojure.tools.logging :as log]))

(def host "127.0.0.1")

(def port-file ".nrepl-port")

(defn port-of
  "The port asked for in the config, as a number, or nil for off."
  [config]
  (let [p (get-in config [:nrepl :port])]
    (cond
      (int? p) (when (pos? p) p)
      (string? p) (some-> (parse-long p) (#(when (pos? %) %)))
      :else nil)))

(defn- handler []
  (or (try (some-> (requiring-resolve 'cider.nrepl/cider-nrepl-handler) deref)
           (catch Exception _ nil))
      ((requiring-resolve 'nrepl.server/default-handler))))

(defn start!
  "Start nREPL on `port` at 127.0.0.1 and write .nrepl-port, so CIDER finds
  it. Returns the server, or nil if nREPL isn't on the classpath."
  [port]
  (if-let [start-server (try (requiring-resolve 'nrepl.server/start-server)
                             (catch Exception _ nil))]
    (let [server (start-server :bind host :port port :handler (handler))
          port   (:port server)]
      (spit port-file (str port))
      (log/info "nREPL listening on" (str host ":" port) "(wrote" port-file ")")
      server)
    (log/warn "GENSYMBIOSIS_NREPL_PORT is set, but nREPL isn't on the classpath."
              "Start with: clojure -M:nrepl:run")))

(defn stop! [server]
  (when server
    ((requiring-resolve 'nrepl.server/stop-server) server)
    (io/delete-file port-file true)))

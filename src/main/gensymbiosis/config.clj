(ns gensymbiosis.config
  "Loading configuration with aero. Defaults live in resources/config.edn;
  a file given on the command line replaces them."
  (:require [aero.core :as aero]
            [clojure.java.io :as io]
            [clojure.tools.logging :as log]))

(defn load-config
  "Read config from `path`, or from resources/config.edn when `path` is nil."
  ([path] (load-config path {}))
  ([path {:keys [profile] :or {profile :default}}]
   (aero/read-config (or path (io/resource "config.edn")) {:profile profile})))

(defn public?
  "Is this a public server (see :public? in resources/config.edn)?"
  [config]
  (true? (:public? config)))

(defn harden
  "In public mode, turn off whatever would run code sent from outside,
  whatever the rest of the config says: evolution (and with it the token,
  which every code-running endpoint asks for) and nREPL. And start fresh
  every time: no XTDB journal, so no saved definitions, canvas program or
  world come back; the page starts from the known-good program and the
  environments from their starters. Anything else comes back as it was."
  [config]
  (if-not (public? config)
    config
    (do (when (or (get-in config [:evolve :enabled?]) (get-in config [:nrepl :port]))
          (log/warn "Public mode: evolution, the token and nREPL are off, whatever the config says."))
        (when (get-in config [:db :url])
          (log/warn "Public mode: starting fresh, so the XTDB journal is off."))
        (-> config
            (assoc-in [:evolve :enabled?] false)
            (assoc-in [:evolve :token] nil)
            (assoc-in [:nrepl :port] nil)
            (assoc-in [:db :url] nil)))))

(defn validate!
  "Throw if the config would start something unsafe or broken."
  [{:keys [evolve] :as config}]
  (when (and (:enabled? evolve) (empty? (:token evolve)))
    (throw (ex-info "Evolution is enabled but no token is set. Set GENSYMBIOSIS_TOKEN or :evolve :token."
                    {:evolve (dissoc evolve :token)})))
  config)

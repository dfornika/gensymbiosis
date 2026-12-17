(ns gensymbiosis.config
  "Loading configuration with aero. Defaults live in resources/config.edn;
  a file given on the command line replaces them."
  (:require [aero.core :as aero]
            [clojure.java.io :as io]
            [clojure.string :as str]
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

(defn auth?
  "Must people sign in (with Google, and be let in) to use this server?
  Always in public mode."
  [config]
  (or (public? config) (true? (get-in config [:auth :google?]))))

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

(defn- origin-of [url]
  (when-let [[_ o] (re-find #"^(https?://[^/]+)" (str url))] o))

(defn with-base-origin
  "Pages served from the server's own public address may open its
  WebSockets: add that origin to the allowed ones."
  [config]
  (if-let [o (origin-of (get-in config [:auth :base-url]))]
    (update-in config [:http :allowed-origins] #(str/join "," (remove str/blank? [% o])))
    config))

(defn validate!
  "Throw if the config would start something unsafe or broken."
  [{:keys [evolve] :as config}]
  (when (and (:enabled? evolve) (empty? (:token evolve)))
    (throw (ex-info "Evolution is enabled but no token is set. Set GENSYMBIOSIS_TOKEN or :evolve :token."
                    {:evolve (dissoc evolve :token)})))
  (when (auth? config)
    (let [{:keys [base-url client-id client-secret session-secret]} (:auth config)
          missing (cond-> []
                    (str/blank? base-url)      (conj "GENSYMBIOSIS_BASE_URL")
                    (str/blank? client-id)     (conj "GOOGLE_CLIENT_ID")
                    (str/blank? client-secret) (conj "GOOGLE_CLIENT_SECRET")
                    (< (count (str session-secret)) 32) (conj "GENSYMBIOSIS_SESSION_SECRET (32 characters or more)"))]
      (when (seq missing)
        (throw (ex-info (str "Sign-in with Google is on" (when (public? config) " (public mode)")
                             " but these aren't set: " (str/join ", " missing))
                        {:missing missing})))
      (when-not (origin-of base-url)
        (throw (ex-info "GENSYMBIOSIS_BASE_URL should be an http(s) address, like https://gensymbiosis.dfornika.net"
                        {:base-url base-url})))))
  config)

(ns gensymbiosis.config
  "Loading configuration with aero. Defaults live in resources/config.edn;
  a file given on the command line replaces them."
  (:require [aero.core :as aero]
            [clojure.java.io :as io]))

(defn load-config
  "Read config from `path`, or from resources/config.edn when `path` is nil."
  ([path] (load-config path {}))
  ([path {:keys [profile] :or {profile :default}}]
   (aero/read-config (or path (io/resource "config.edn")) {:profile profile})))

(defn validate!
  "Throw if the config would start something unsafe or broken."
  [{:keys [evolve] :as config}]
  (when (and (:enabled? evolve) (empty? (:token evolve)))
    (throw (ex-info "Evolution is enabled but no token is set. Set GENSYMBIOSIS_TOKEN or :evolve :token."
                    {:evolve (dissoc evolve :token)})))
  config)

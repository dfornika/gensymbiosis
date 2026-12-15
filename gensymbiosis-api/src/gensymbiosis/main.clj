(ns gensymbiosis.main
  (:require [clojure.string :as str]
            [clojure.tools.cli :as cli]
            [clojure.tools.logging :as log]
            [gensymbiosis.config :as config]
            [gensymbiosis.system :as system])
  (:gen-class))

(set! *warn-on-reflection* true)

(def cli-options
  [["-c" "--config CONFIG_FILE" "Config file (EDN, aero tags allowed). Defaults to the bundled config."
    :validate [#(.exists (java.io.File. ^String %)) "Config file does not exist."]]
   ["-h" "--help"]])

(defn- usage [summary]
  (str/join \newline ["Usage: java -jar gensymbiosis.jar [OPTIONS]" "" "Options:" summary]))

(defn- exit [status msg]
  (println msg)
  (System/exit status))

(defn -main [& args]
  (Thread/setDefaultUncaughtExceptionHandler
   (reify Thread$UncaughtExceptionHandler
     (uncaughtException [_ thread ex]
       (log/error ex "Uncaught exception on" (.getName thread)))))
  (let [{:keys [options errors summary]} (cli/parse-opts args cli-options)]
    (cond
      errors           (exit 1 (str/join \newline errors))
      (:help options)  (exit 0 (usage summary))
      :else
      (let [sys (system/start (config/load-config (:config options)))]
        (.addShutdownHook (Runtime/getRuntime)
                          (Thread. ^Runnable (fn []
                                               (system/stop sys)
                                               (shutdown-agents))))))))

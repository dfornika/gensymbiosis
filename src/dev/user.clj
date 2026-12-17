(ns user
  "REPL entry point: (go), (halt), (reset). The running system is in `sys`."
  (:require [clj-reload.core :as reload]
            [dev-middleware]
            [gensymbiosis.config :as config]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.system :as system]
            [portal.api :as p]))

(reload/init {:dirs ["src" "dev" "test"]
              :no-reload '#{user}})

(defonce sys (atom nil))

(defn go []
  (reset! sys (system/start (config/load-config nil {:profile :dev})))
  :started)

(defn halt []
  (some-> @sys system/stop)
  (reset! sys nil)
  :stopped)

(defn reset
  "Stop, reload changed namespaces, start again."
  []
  (halt)
  (reload/reload)
  (go))

;; Changing the running app from the inside, without a restart.

(defn add-middleware!
  "Wrap the live handler in `mw` (outermost). Takes effect on the next request."
  [mw]
  (swap! (:middleware @sys) conj mw)
  (system/rebuild-handler! @sys)
  (count @(:middleware @sys)))

(defn clear-middleware! []
  (reset! (:middleware @sys) [])
  (system/rebuild-handler! @sys)
  :cleared)

(comment
  (go)
  (halt)
  (reset)

  ;; Portal
  (def portal (p/open))
  (add-tap #'p/submit)
  (p/clear)
  (remove-tap #'p/submit)
  (p/close)

  ;; Tap every request and response while the server keeps running
  (add-middleware! dev-middleware/tap-request)
  (add-middleware! dev-middleware/tap-response)
  (clear-middleware!)

  ;; The same genome the HTTP API changes, from the REPL
  (def genome (:genome @sys))
  (evolve/define! genome "hello" "(fn [{:keys [query-params]}] (str \"Hello, \" (:name query-params \"world\")))"
                  {:author "repl"
                   :examples [{:input {:query-params {:name "Dan"}} :output "Hello, Dan"}
                              {:input {} :output "Hello, world"}]})
  (evolve/invoke genome "hello" {:query-params {:name "Dan"}})
  (evolve/describe genome)
  (evolve/event-log genome)
  (evolve/rollback! genome "hello" {:author "repl"})
  )

(ns user
  (:require [clj-reload.core :as reload]
            [portal.api :as p]
            [reitit.middleware :as reitit-middleware]
            [dev-middleware]
            [gensymbiosis.core :as core]
            [gensymbiosis.state :as state]))

(reload/init
  {:dirs ["src" "dev"]})

(comment
  (reload/reload)
  )

(comment
  ;; Portal setup
  (def p (p/open))
  (add-tap #'p/submit)

  (p/clear)
  (remove-tap #'p/submit)
  (p/close)
  )

(comment
  ;; Starting/restarting the web server
  @core/server
  (core/start-server!)
  (core/restart-server!)
  )

 
(defn add-middleware
  ""
  [m name]
  (swap! core/route-data update :middleware
         (fn [ms]
             (conj ms (reitit-middleware/map->Middleware {:name name :wrap m})))))

(defn remove-middleware
  ""
  [name]
  (swap! core/route-data update :middleware
         (fn [ms] (vec (filter #(not= name (:name %)) ms)))))


(defn reset-default-middleware
  ""
  []
  (swap! core/route-data assoc :middleware core/matched-route-middleware-stack))


(comment
  ;; Add/remove dev middleware
  (add-middleware dev-middleware/tap-request :dev-middleware/tap-request)
  (remove-middleware :dev-middleware/tap-request)
  
  (add-middleware dev-middleware/tap-response :dev-middleware/tap-response)
  (remove-middleware :dev-middleware/tap-response)


  
  (tap> (:middleware @core/route-data))
  
  (reset-default-middleware)
  )

(comment
  (state/read-state-local)
  (state/write-state-local {:goodbye "earth"})
  )



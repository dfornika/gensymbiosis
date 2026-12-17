(ns gensymbiosis.http.handlers
  "Plain Ring handlers for the app's own (non-evolved) endpoints."
  (:require [gensymbiosis.store :as store])
  (:import [java.lang.management ManagementFactory]
           [java.time Instant]))

(defn root [_request]
  {:status 200 :body {:name "gensymbiosis" :ui "/ui/" :openapi "/openapi.json"}})

(defn health [_request]
  {:status 200
   :body {:status "up"
          :time (str (Instant/now))
          :up-since (str (Instant/ofEpochMilli (.getStartTime (ManagementFactory/getRuntimeMXBean))))}})

(defn echo
  "The parts of the request map that serialize cleanly."
  [request]
  {:status 200
   :body (select-keys request [:request-method :uri :query-string :query-params
                               :headers :remote-addr :scheme :server-name :server-port])})

(defn greet [request]
  (let [name (or (-> request :parameters :body :name) "World")]
    {:status 200 :body {:greeting (str "Hello, " name "!")}}))

(defn get-state [store]
  (fn [_request]
    {:status 200 :body (store/value store)}))

(defn set-state [store]
  (fn [request]
    (if-some [v (:body-params request)]
      {:status 200 :body (store/replace! store v)}
      {:status 400 :body {:error "send the new state as a JSON body"}})))

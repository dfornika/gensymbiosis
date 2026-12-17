(ns dev-middleware
  "Middleware to splice into the running app from the REPL (see user/add-middleware!)."
  (:require [clojure.pprint :refer [pprint]]))

(defn tap-request [handler]
  (fn [request]
    (tap> request)
    (handler request)))

(defn tap-response [handler]
  (fn [request]
    (let [response (handler request)]
      (tap> response)
      response)))

(defn pprint-request [handler]
  (fn [request]
    (pprint request)
    (handler request)))

(defn pprint-response [handler]
  (fn [request]
    (let [response (handler request)]
      (pprint response)
      response)))

(ns gensymbiosis.http.cells-api-test
  "Watching agents' cells dishes over HTTP (gensymbiosis.http.cells-api)."
  (:require [clojure.test :refer [deftest is]]
            [gensymbiosis.cells.tools :as tools]
            [gensymbiosis.http.cells-api :as cells-api]
            [gensymbiosis.http.auth-api :as auth-api]))

(defn- handler [path] (get-in (into {} (cells-api/routes {})) [path :get :handler]))

(deftest the-dishes-and-one-dish
  (tools/call {:account {:sub "cells-api-test" :name "Grace Hopper"}} "cells_new" {:seed 2 :picture false})
  (let [list-r (handler "/api/cells/dishes")
        one    (handler "/api/cells/dishes/:id")
        ds     (:dishes (:body (list-r {})))
        id     (:id (first (filter #(= "Grace" (:player %)) ds)))
        r      (one {:parameters {:path {:id id}} ::auth-api/account {:sub "someone-watching"}})]
    (is (some? id))
    (is (= 200 (:status r)))
    (is (= "Grace" (:player (:body r))))
    (is (pos? (:n (:body r))))
    (is (= 404 (:status (one {:parameters {:path {:id "missing"}}}))))))

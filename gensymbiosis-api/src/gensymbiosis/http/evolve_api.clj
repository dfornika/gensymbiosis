(ns gensymbiosis.http.evolve-api
  "HTTP surface of the self-modification mechanism: read and change the
  genome under /api, call evolved definitions under /x."
  (:require [gensymbiosis.evolve :as evolve]
            [gensymbiosis.store :as store])
  (:import [java.nio.charset StandardCharsets]
           [java.security MessageDigest]))

(def def-name-schema
  [:re {:description "lower-case letters, digits and dashes"} #"^[a-z][a-z0-9-]{0,62}$"])

(defn- constant-time= [^String a ^String b]
  (MessageDigest/isEqual (.getBytes a StandardCharsets/UTF_8)
                         (.getBytes b StandardCharsets/UTF_8)))

(defn wrap-writes
  "Gate for endpoints that change the genome: off unless evolution is
  enabled, and then only with the bearer token."
  [{:keys [enabled? token]}]
  (fn [handler]
    (fn [request]
      (let [auth (get-in request [:headers "authorization"] "")]
        (cond
          (not enabled?)
          {:status 403 :body {:error "evolution is disabled on this server"}}

          (not (and (seq token) (constant-time= auth (str "Bearer " token))))
          {:status 401 :body {:error "missing or wrong bearer token"}}

          :else (handler request))))))

(defn- author [request]
  (or (get-in request [:headers "x-author"]) "anonymous"))

(defn- def-name [request]
  (-> request :parameters :path :name))

(defn invoke-handler [genome store]
  (fn [request]
    ;; Evolved code gets data only: no request map, no store handle.
    (let [input {:query-params (:query-params request)
                 :body (:body-params request)
                 :state (store/value store)}
          r (evolve/invoke genome (def-name request) input)]
      (case (:error r)
        nil        {:status 200 :body {:result (:result r)}}
        :not-found {:status 404 :body {:error "no such definition"}}
        :timeout   {:status 504 :body {:error "evolved function timed out"}}
        {:status 500 :body {:error (:message r)}}))))

(defn routes [{:keys [config genome store]}]
  (let [gate (wrap-writes (:evolve config))]
    [["/api" {:tags #{"evolve"}}
      ["/defs"
       {:get {:summary "All definitions with their versions"
              :handler (fn [_] {:status 200 :body (evolve/describe genome)})}}]
      ["/defs/:name"
       {:parameters {:path [:map [:name def-name-schema]]}
        :get {:summary "One definition with its versions"
              :handler (fn [request]
                         (if-let [d (get (evolve/describe genome) (def-name request))]
                           {:status 200 :body d}
                           {:status 404 :body {:error "no such definition"}}))}
        :put {:summary "Compile source and make it the active version"
              :description "Source is one Clojure form that evaluates to a function of one argument."
              :middleware [gate]
              :parameters {:body [:map [:source :string]]}
              :handler (fn [request]
                         (let [r (evolve/define! genome (def-name request)
                                                 (-> request :parameters :body :source)
                                                 {:author (author request)})]
                           {:status (if (:error r) 400 200) :body r}))}}]
      ["/defs/:name/rollback"
       {:parameters {:path [:map [:name def-name-schema]]}
        :post {:summary "Make the previous version active again"
               :middleware [gate]
               :handler (fn [request]
                          (let [r (evolve/rollback! genome (def-name request) {:author (author request)})]
                            {:status (if (:error r) 409 200) :body r}))}}]
      ["/log"
       {:get {:summary "Every change to the genome, oldest first"
              :handler (fn [_] {:status 200 :body (evolve/event-log genome)})}}]]

     ["/x/:name"
      {:tags #{"evolved"}
       :parameters {:path [:map [:name def-name-schema]]}
       :get {:summary "Call an evolved definition with the query params"
             :handler (invoke-handler genome store)}
       :post {:summary "Call an evolved definition with the JSON body"
              :handler (invoke-handler genome store)}}]]))

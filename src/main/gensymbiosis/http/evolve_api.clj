(ns gensymbiosis.http.evolve-api
  "HTTP surface of the self-modification mechanism: read and change the
  genome under /api, call evolved definitions under /x."
  (:require [gensymbiosis.evolve :as evolve]
            [gensymbiosis.store :as store]
            [muuntaja.core :as m])
  (:import [java.nio.charset StandardCharsets]
           [java.security MessageDigest]))

(def def-name-schema
  [:re {:description "lower-case letters, digits and dashes"} evolve/name-pattern])

(defn constant-time= [^String a ^String b]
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

(def define-body-schema
  [:map
   [:source :string]
   [:examples {:optional true
               :description "Each {input, output} pair must hold for the new version to go live."}
    [:vector {:max evolve/max-examples}
     [:map
      [:input {:optional true} :any]
      [:output :any]]]]])

(defn- json-roundtrip
  "What `x` looks like after a trip through JSON: keywords become strings,
  map keys come back as keywords, sets and lists become vectors."
  [x]
  (m/decode "application/json" (m/encode "application/json" x)))

(defn json-equiv
  "Compare expected output (decoded from JSON) with what a function returned,
  as a JSON client would see them."
  [expected actual]
  (try
    (= expected (json-roundtrip actual))
    (catch Exception _ false)))

(defn json-safe
  "x as a JSON client would see it, or its printed form if it has no JSON form."
  [x]
  (try (json-roundtrip x) (catch Exception _ (pr-str x))))

(defn author [request]
  (or (get-in request [:headers "x-author"]) "anonymous"))

(defn- def-name [request]
  (-> request :parameters :path :name))

(defn invoke-handler [genome store]
  (fn [request]
    ;; Evolved code gets data only: no request map, no store handle. Query
    ;; param keys are keywordized so real calls look like JSON examples.
    (let [input {:query-params (update-keys (:query-params request) keyword)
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
      ["/token"
       {:get {:summary "Would this server take the bearer token for changes?"
              :description (str "Always 200, so a wrong token isn't an error in the browser: "
                                "{accepted, changes} where changes says whether this server allows changes at all.")
              :handler (fn [request]
                         (let [{:keys [enabled? token]} (:evolve config)
                               auth (get-in request [:headers "authorization"] "")]
                           {:status 200
                            :body {:changes (boolean enabled?)
                                   :accepted (boolean (and enabled? (seq token)
                                                           (constant-time= auth (str "Bearer " token))))}}))}}]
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
              :public? false
              :description (str "Source is one Clojure form that evaluates to a function of one argument. "
                                "If examples are given, the new version only goes live when every one passes; "
                                "outputs are compared as JSON.")
              :middleware [gate]
              :parameters {:body define-body-schema}
              :handler (fn [request]
                         (let [{:keys [source examples]} (-> request :parameters :body)
                               r (evolve/define! genome (def-name request) source
                                                 {:author (author request)
                                                  :examples examples
                                                  :equiv json-equiv})]
                           {:status (if (:error r) 400 200)
                            :body (cond-> r
                                    (:failures r) (update :failures
                                                          (partial mapv #(cond-> % (contains? % :actual)
                                                                           (update :actual json-safe)))))}))}}]
      ["/defs/:name/rollback"
       {:parameters {:path [:map [:name def-name-schema]]}
        :post {:summary "Make the previous version active again"
               :public? false
               :middleware [gate]
               :handler (fn [request]
                          (let [r (evolve/rollback! genome (def-name request) {:author (author request)})]
                            {:status (if (:error r) 409 200) :body r}))}}]
      ["/log"
       {:get {:summary "Every change to the genome, oldest first"
              :handler (fn [_] {:status 200 :body (evolve/event-log genome)})}}]
      ["/changes"
       {:get {:summary "Long poll for changes"
              :description (str "Events after the first `after`, waiting up to `wait` seconds for one to "
                                "appear. Pass back the `next` you got. Used by the UI's live view.")
              :parameters {:query [:map
                                   [:after {:optional true} [:int {:min 0}]]
                                   [:wait {:optional true} [:int {:min 0 :max 25}]]]}
              :handler (fn [request]
                         (let [{:keys [after wait] :or {after 0 wait 0}} (-> request :parameters :query)]
                           {:status 200 :body (evolve/events-since genome after (* 1000 wait))}))}}]]

     ["/x/:name"
      {:tags #{"evolved"}
       :public? false
       :parameters {:path [:map [:name def-name-schema]]}
       :get {:summary "Call an evolved definition with the query params"
             :handler (invoke-handler genome store)}
       :post {:summary "Call an evolved definition with the JSON body"
              :handler (invoke-handler genome store)}}]]))

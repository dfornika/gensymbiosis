(ns gensymbiosis.http.router
  "Assembles the Ring handler: routes, coercion, content negotiation, OpenAPI."
  (:require [gensymbiosis.config :as config]
            [gensymbiosis.http.auth-api :as auth-api]
            [gensymbiosis.http.cells-api :as cells-api]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.telemetry :as telemetry]
            [gensymbiosis.http.habitat-api :as habitat-api]
            [gensymbiosis.http.handlers :as handlers]
            [gensymbiosis.http.mcp-api :as mcp-api]
            [gensymbiosis.http.page-api :as page-api]
            [gensymbiosis.http.storm-api :as storm-api]
            [gensymbiosis.http.export-api :as export-api]
            [gensymbiosis.http.lab-api :as lab-api]
            [gensymbiosis.http.watch-api :as watch-api]
            [muuntaja.core :as m]
            [reitit.coercion.malli :as malli]
            [reitit.openapi :as openapi]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as coercion]
            [reitit.ring.middleware.exception :as exception]
            [reitit.ring.middleware.muuntaja :as muuntaja]
            [reitit.ring.middleware.parameters :as parameters]
            [ring.middleware.not-modified :refer [wrap-not-modified]]
            [ring.util.response :as response]))

(def ^:private http-methods #{:get :head :post :put :patch :delete :options})

(defn public-only
  "Leave out of `route` (a reitit route vector, with any children) every
  route whose data says :public? false, and every method whose data says
  so. A route left with no methods and no children goes too. Marked routes
  are the ones that run code sent from outside, or change what code runs."
  [route]
  (let [[path & more] route
        data     (when (map? (first more)) (first more))
        children (if data (rest more) more)]
    (when-not (false? (:public? data))
      (let [kept     (keep public-only children)
            data'    (when data
                       (reduce-kv (fn [m k v]
                                    (if (and (http-methods k) (false? (:public? v))) (dissoc m k) m))
                                  data data))
            had?     (some http-methods (keys data))
            has?     (some http-methods (keys data'))]
        (when (or has? (not had?) (seq kept))
          (into (if data' [path data'] [path]) kept))))))

(defn- all-routes [{:keys [store config] :as system}]
  (into
   [["/openapi.json"
     {:get {:no-doc true
            :openapi {:info {:title "gensymbiosis"
                             :description "An API you can change while it runs."
                             :version "0.2.0"}
                      :components {:securitySchemes {"bearer" {:type "http" :scheme "bearer"}}}}
            :handler (openapi/create-openapi-handler)}}]
    ["/" {:get {:no-doc true :handler handlers/root}}]
    ["/health" {:get {:summary "Liveness and uptime" :handler handlers/health}}]
    ["/api/mode" {:get {:summary "Is this a public server, and who's signed in? {public, user}"
                        :handler (fn [request]
                                   (let [a (::auth-api/account request)]
                                     {:status 200
                                      :body (cond-> {:public (config/public? config)}
                                              a (assoc :user {:email (:email a)
                                                              :name  (:name a)
                                                              :admin (boolean (:admin? a))
                                                              :csrf  (get-in request [:session :csrf])}))}))}}]
    ["/echo" {:get {:summary "Echo the request" :handler handlers/echo}}]
    ["/greet" {:post {:summary "Say hello"
                      :parameters {:body [:maybe [:map [:name {:optional true} :string]]]}
                      :handler handlers/greet}}]
    ["/state" {:get {:summary "The whole application state" :handler (handlers/get-state store)}
               :post {:summary "Replace the whole application state" :public? false
                      :handler (handlers/set-state store)}}]]
   (concat (auth-api/routes system)
           (evolve-api/routes system)
           (habitat-api/routes system)
           (page-api/routes system)
           (lab-api/routes system)
           (export-api/routes system)
           (watch-api/routes system)
           (cells-api/routes system)
           (storm-api/routes system)
           (mcp-api/routes system))))

(defn routes
  "Every route; in public mode, only those that run no code sent from outside."
  [{:keys [config] :as system}]
  (cond->> (all-routes system)
    (config/public? config) (into [] (keep public-only))))

(def base-middleware
  [telemetry/wrap-telemetry
   openapi/openapi-feature
   parameters/parameters-middleware
   muuntaja/format-negotiate-middleware
   muuntaja/format-response-middleware
   exception/exception-middleware
   muuntaja/format-request-middleware
   coercion/coerce-response-middleware
   coercion/coerce-request-middleware])

(defn- wrap-revalidate
  "Ask the browser to check with the server before reusing a cached copy
  (`Cache-Control: no-cache`), and answer that check with 304 Not
  Modified when the file hasn't changed. Without it a browser may guess
  the built UI is fresh and run an old main.js after a rebuild."
  [handler]
  (let [handler (wrap-not-modified handler)
        mark    #(some-> % (response/header "Cache-Control" "no-cache"))]
    (fn
      ([request] (mark (handler request)))
      ([request respond raise] (handler request (comp respond mark) raise)))))

(defn app
  "Build the Ring handler for `system`. `extra-middleware` (a vector, e.g.
  from the REPL) wraps everything else, so it sees raw requests and final
  responses."
  ([system] (app system []))
  ([system extra-middleware]
   (cond-> (ring/ring-handler
            (ring/router (routes system)
                         {:data {:coercion malli/coercion
                                 :muuntaja m/instance
                                 :middleware (into (vec extra-middleware) base-middleware)}})
            ;; The ClojureScript UI (src/main/gensymbiosis/ui), built into resources/public/ui.
            (ring/routes
             (wrap-revalidate (ring/create-resource-handler {:path "/ui" :root "public/ui"}))
             (ring/create-default-handler)))
     ;; Sign-in: a gate in front of everything, the UI's files included.
     (:accounts system) (auth-api/wrap system))))

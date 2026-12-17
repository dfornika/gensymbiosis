(ns gensymbiosis.http.public-test
  "Public mode: nothing that runs code sent from outside is left."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.config :as config]
            [gensymbiosis.http.router :as router]
            [gensymbiosis.page :as page]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.system :as system]
            [muuntaja.core :as m]
            [ring.middleware.session.store :as session-store]
            [ring.util.codec :as codec])
  (:import [java.io InputStream]))

(def token "test-token")

(def auth
  {:base-url "https://game.example.org" :client-id "c" :client-secret "s"
   :session-secret "0123456789abcdef0123456789abcdef" :admins "boss@example.org"})

(defn- test-system [public?]
  ;; Evolution on and a token set, as in local dev: public mode has to win.
  (system/init {:public? public?
                :auth auth
                :http {:host "127.0.0.1" :port 0}
                :store {}
                :nrepl {:port 7888}
                :db {:url "jdbc:postgresql://localhost:1/nowhere"}
                :evolve {:enabled? true :token token :guard? true :timeout-ms 1000}}))

(defn- cookie
  "A session cookie for the admin, signed in and so let in."
  [sys]
  (when-let [accts (:accounts sys)]
    (accounts/sign-in! accts {:sub "sub-boss" :email "boss@example.org" :name "Boss"})
    (str "gensymbiosis="
         (codec/form-encode (session-store/write-session (:session-store sys) nil {:sub "sub-boss"})))))

(defn- request
  ([sys method uri] (request sys method uri nil))
  ([sys method uri body]
   (let [[path query] (str/split uri #"\?" 2)
         response (@(:handler sys)
                   (cond-> {:request-method method
                            :uri path
                            :query-string query
                            :headers (cond-> {"accept" "application/json"
                                              "authorization" (str "Bearer " token)}
                                       (cookie sys) (assoc "cookie" (cookie sys)))}
                     body (-> (assoc :body (m/encode "application/json" body))
                              (assoc-in [:headers "content-type"] "application/json"))))]
     (update response :body #(if (instance? InputStream %) (m/decode "application/json" %) %)))))

(def code-runners
  "Every way in for code from outside, with a body that would run if it could."
  [[:post "/api/eval" {:code "(+ 1 2)"}]
   [:post "/mcp" {:jsonrpc "2.0" :id 1 :method "tools/list"}]
   [:put "/api/defs/hello" {:source "(fn [_] 1)"}]
   [:post "/api/defs/hello/rollback" nil]
   [:get "/x/hello" nil]
   [:post "/x/hello" {}]
   [:put "/api/page" {:cells "[]"}]
   [:post "/api/page/reset" nil]
   [:put "/api/watch/controller" {:source "(defn control [o k] k)"}]
   [:post "/api/starters/counter/load" nil]
   [:post "/api/habitat/events" {:kind "tick"}]
   [:put "/api/habitat/world" {}]
   [:post "/state" {:hello "earth"}]])

(deftest public-mode-leaves-out-code-from-outside
  (let [sys (test-system true)]
    (try
      (testing "the config is hardened whatever it said"
        (is (false? (get-in sys [:config :evolve :enabled?])))
        (is (nil? (get-in sys [:config :evolve :token])))
        (is (nil? (get-in sys [:config :nrepl :port])))
        (is (nil? (get-in sys [:config :db :url])))
        (is (nil? (:journal sys)) "no saved state comes back"))
      (testing "it starts from the known-good program"
        (is (= cells/known-good (:cells (page/program (:page sys)))))
        (is (zero? (:version (page/program (:page sys))))))
      (testing "with the token, none of them answer"
        (doseq [[method uri body] code-runners]
          (is (#{404 405} (:status (request sys method uri body)))
              (str (name method) " " uri))))
      (testing "token-only actions are refused too"
        (is (= 403 (:status (request sys :post "/api/watch/intervene" {:do "lockdown" :env "home"})))))
      (testing "watching still works, signed in"
        (is (true? (:public (:body (request sys :get "/api/mode")))))
        (is (= "up" (-> (request sys :get "/health") :body :status)))
        (is (= 200 (:status (request sys :get "/api/environments"))))
        (is (= 200 (:status (request sys :get "/api/page"))))
        (is (= 200 (:status (request sys :get "/api/life"))))
        (is (= 200 (:status (request sys :get "/state")))))
      (finally (system/stop sys)))))

(deftest local-mode-keeps-them
  (let [sys (system/init {:http {:host "127.0.0.1" :port 0}
                          :store {}
                          :evolve {:enabled? true :token token :guard? true :timeout-ms 1000}})]
    (try
      (is (= {:public false} (:body (request sys :get "/api/mode"))))
      (is (= 200 (:status (request sys :post "/api/eval" {:code "(+ 1 2)"}))))
      (is (= 200 (:status (request sys :post "/state" {:hello "earth"}))))
      (finally (system/stop sys)))))

(deftest public-only-prunes-route-trees
  (is (= ["/a" {:get {:handler :g}}]
         (router/public-only ["/a" {:get {:handler :g} :put {:public? false :handler :p}}])))
  (is (nil? (router/public-only ["/b" {:public? false :get {:handler :g}}])))
  (is (nil? (router/public-only ["/c" {:post {:public? false :handler :p}}])))
  (is (= ["/api" {:tags #{"t"}} ["/d" {:get {:handler :g}}]]
         (router/public-only ["/api" {:tags #{"t"}}
                              ["/d" {:get {:handler :g}}]
                              ["/e" {:public? false :get {:handler :g}}]]))))

(deftest harden-leaves-local-config-alone
  (let [c {:evolve {:enabled? true :token "t"} :nrepl {:port 7888} :db {:url "jdbc:x"}}]
    (is (= c (config/harden c)))
    (is (= (assoc c :public? false) (config/harden (assoc c :public? false))))))

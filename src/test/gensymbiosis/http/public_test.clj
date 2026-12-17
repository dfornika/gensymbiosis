(ns gensymbiosis.http.public-test
  "Public mode: nothing that runs code sent from outside is left."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.config :as config]
            [gensymbiosis.http.mcp-api :as mcp-api]
            [gensymbiosis.http.router :as router]
            [gensymbiosis.mcp :as mcp]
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
      (testing "the admin token gets nothing from /mcp"
        (is (= 401 (:status (request sys :post "/mcp" {:jsonrpc "2.0" :id 1 :method "tools/list"})))))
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

;; ---------------------------------------------------------------------------
;; Agents, with a person's access token

(defn- agent-call
  "POST one JSON-RPC message to /mcp with `bearer` and no cookie."
  [sys bearer msg]
  (let [r (@(:handler sys)
           {:request-method :post :uri "/mcp"
            :headers (cond-> {"accept" "application/json" "content-type" "application/json"}
                       bearer (assoc "authorization" (str "Bearer " bearer)))
            :body (m/encode "application/json" msg)})]
    (update r :body #(if (instance? InputStream %) (m/decode "application/json" %) %))))

(defn- rpc [method & [params]]
  (cond-> {:jsonrpc "2.0" :id 1 :method method} params (assoc :params params)))

(deftest agents-with-access-tokens
  (let [sys   (test-system true)
        accts (:accounts sys)]
    (try
      (cookie sys)                      ; the admin has signed in
      (accounts/sign-in! accts {:sub "sub-ann" :email "ann@example.org" :name "Ann"})
      (testing "no token, or not one of ours: 401"
        (is (= 401 (:status (agent-call sys nil (rpc "tools/list")))))
        (is (= 401 (:status (agent-call sys token (rpc "tools/list")))))
        (is (= 401 (:status (agent-call sys "gsb_made-up" (rpc "tools/list"))))))
      (testing "only an approved account can make one"
        (is (:error (accounts/mint-token! accts "sub-ann" "x"))))
      (let [{boss-token :token boss-id :id} (accounts/mint-token! accts "sub-boss" "Claude")]
        (is (str/starts-with? boss-token "gsb_"))
        (is (= ["Claude"] (map :label (accounts/tokens accts "sub-boss"))))
        (is (not-any? :hash (accounts/tokens accts "sub-boss")) "hashes stay inside")
        (testing "an agent gets the public tools and instructions"
          (let [init (agent-call sys boss-token (rpc "initialize" {:protocolVersion "2025-06-18"}))]
            (is (= 200 (:status init)))
            (is (= mcp/public-instructions (get-in init [:body :result :instructions]))))
          (let [names (set (map :name (get-in (agent-call sys boss-token (rpc "tools/list")) [:body :result :tools])))]
            (is (= mcp/public-tool-names names))
            (is (not-any? names ["eval" "define" "release" "cull" "life_params" "define_environment" "intervene"]))))
        (testing "it can look"
          (let [r (agent-call sys boss-token (rpc "tools/call" {:name "census" :arguments {}}))]
            (is (false? (get-in r [:body :result :isError])))
            (is (get-in r [:body :result :structuredContent :census]))))
        (testing "but tools outside the public set don't exist"
          (doseq [t ["eval" "release" "cull" "define_environment" "life_params"]]
            (is (= -32602 (get-in (agent-call sys boss-token (rpc "tools/call" {:name t :arguments {:code "(+ 1 2)"}}))
                                  [:body :error :code]))
                t)))
        (testing "a session cookie alone doesn't do: agents use tokens"
          (is (= 401 (:status (request sys :post "/mcp" (rpc "tools/list"))))))
        (testing "a revoked token stops working"
          (is (accounts/revoke-token! accts "sub-boss" boss-id))
          (is (= 401 (:status (agent-call sys boss-token (rpc "tools/list")))))))
      (testing "rejecting an account shuts out its tokens"
        (accounts/decide! accts "sub-ann" :approved "boss@example.org")
        (let [{ann-token :token} (accounts/mint-token! accts "sub-ann" "")]
          (is (= "agent" (:label (first (accounts/tokens accts "sub-ann")))))
          (is (= 200 (:status (agent-call sys ann-token (rpc "tools/list")))))
          (accounts/decide! accts "sub-ann" :rejected "boss@example.org")
          (is (= 401 (:status (agent-call sys ann-token (rpc "tools/list")))))))
      (testing "at most five each"
        (dotimes [i 5] (accounts/mint-token! accts "sub-boss" (str "t" i)))
        (is (:error (accounts/mint-token! accts "sub-boss" "one too many"))))
      (finally (system/stop sys)))))

(deftest public-wait-is-short
  (is (= 40 (get-in (first (filter #(= "wait" (:name %)) mcp/public-tools))
                    [:inputSchema :properties :ticks :maximum]))))

(deftest rate-limits
  (let [l (mcp-api/rate-limiter {:calls 3 :window-ms 1000 :in-flight 2})]
    (testing "two at a time"
      (is (mcp-api/try-acquire! l :a 0))
      (is (mcp-api/try-acquire! l :a 0))
      (is (not (mcp-api/try-acquire! l :a 0)))
      (is (mcp-api/try-acquire! l :b 0) "others aren't held up"))
    (testing "and so many a window"
      (mcp-api/release! l :a)
      (mcp-api/release! l :a)
      (is (mcp-api/try-acquire! l :a 10))
      (mcp-api/release! l :a)
      (is (not (mcp-api/try-acquire! l :a 20)) "three in this window already")
      (is (mcp-api/try-acquire! l :a 1000) "a new window"))))

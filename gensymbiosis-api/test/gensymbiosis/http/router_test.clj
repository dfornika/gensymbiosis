(ns gensymbiosis.http.router-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.http.mcp-api :as mcp-api]
            [gensymbiosis.system :as system]
            [muuntaja.core :as m])
  (:import [java.io InputStream]))

(def token "test-token")

(defn- test-system [evolve-opts]
  (system/init {:http {:host "127.0.0.1" :port 0}
                :store {}
                :evolve (merge {:enabled? true :token token :guard? true :timeout-ms 1000}
                               evolve-opts)}))

(defn- request
  ([sys method uri] (request sys method uri nil nil))
  ([sys method uri body] (request sys method uri body nil))
  ([sys method uri body headers]
   (let [[path query] (str/split uri #"\?" 2)
         response (@(:handler sys)
                   (cond-> {:request-method method
                            :uri path
                            :query-string query
                            :headers (merge {"accept" "application/json"} headers)}
                     body (-> (assoc :body (m/encode "application/json" body))
                              (assoc-in [:headers "content-type"] "application/json"))))]
     (update response :body #(if (instance? InputStream %) (m/decode "application/json" %) %)))))

(def auth {"authorization" (str "Bearer " token)})

(deftest basic-endpoints
  (let [sys (test-system {})]
    (is (= "up" (-> (request sys :get "/health") :body :status)))
    (is (= {:greeting "Hello, Dan!"} (:body (request sys :post "/greet" {:name "Dan"}))))
    (is (= 400 (:status (request sys :post "/greet" {:name 42}))))
    (is (= 200 (:status (request sys :get "/openapi.json"))))
    (is (= 404 (:status (request sys :get "/nope"))))))

(deftest state-round-trip
  (let [sys (test-system {})]
    (is (= {} (:body (request sys :get "/state"))))
    (is (= {:hello "earth"} (:body (request sys :post "/state" {:hello "earth"}))))
    (is (= {:hello "earth"} (:body (request sys :get "/state"))))))

(deftest evolving-over-http
  (let [sys (test-system {})
        source "(fn [{:keys [query-params state]}] {:hi (:name query-params) :keys (sort (keys state))})"]
    (testing "writes need the token"
      (is (= 401 (:status (request sys :put "/api/defs/hello" {:source source})))))

    (testing "define, then call"
      (let [r (request sys :put "/api/defs/hello" {:source source} (assoc auth "x-author" "claude"))]
        (is (= 200 (:status r)))
        (is (= {:name "hello" :version 1} (:body r))))
      (request sys :post "/state" {:a 1})
      (is (= {:result {:hi "Dan" :keys ["a"]}} (:body (request sys :get "/x/hello?name=Dan")))))

    (testing "rejected source leaves the definition alone"
      (let [r (request sys :put "/api/defs/hello" {:source "(fn [_] (System/exit 1))"} auth)]
        (is (= 400 (:status r)))
        (is (= "source failed the guard check" (-> r :body :error))))
      (is (= 1 (-> (request sys :get "/api/defs/hello") :body :active))))

    (testing "rollback and log"
      (request sys :put "/api/defs/hello" {:source "(fn [_] :v2)"} auth)
      (is (= {:result "v2"} (:body (request sys :post "/x/hello" {}))))
      (is (= 200 (:status (request sys :post "/api/defs/hello/rollback" nil auth))))
      (is (= "Dan" (-> (request sys :get "/x/hello?name=Dan") :body :result :hi)))
      (is (= ["define" "define" "rollback"] (map :event (:body (request sys :get "/api/log"))))))

    (testing "bad names and unknown definitions"
      (is (= 400 (:status (request sys :put "/api/defs/Bad_Name" {:source "(fn [x] x)"} auth))))
      (is (= 404 (:status (request sys :get "/x/missing")))))))

(deftest examples-gate
  (let [sys (test-system {})
        put! (fn [body] (request sys :put "/api/defs/shout" body auth))]
    (testing "a version whose examples pass goes live, and keeps its examples"
      (let [r (put! {:source "(fn [{:keys [body]}] {:text (str/upper-case (:text body)) :ok :yes})"
                     :examples [{:input {:body {:text "hi"}} :output {:text "HI" :ok "yes"}}]})]
        (is (= 200 (:status r)))
        (is (= {:name "shout" :version 1} (:body r))))
      (is (= [{:input {:body {:text "hi"}} :output {:text "HI" :ok "yes"}}]
             (-> (request sys :get "/api/defs/shout") :body :versions first :examples)))
      (is (= {:text "HEY" :ok "yes"} (-> (request sys :post "/x/shout" {:text "hey"}) :body :result))))

    (testing "a version that fails an example is refused and the old one stays live"
      (let [r (put! {:source "(fn [{:keys [body]}] {:text (:text body) :ok :yes})"
                     :examples [{:input {:body {:text "hi"}} :output {:text "HI" :ok "yes"}}
                                {:input {:body {:text "HI"}} :output {:text "HI" :ok "yes"}}]})]
        (is (= 400 (:status r)))
        (is (= "1 of 2 examples failed" (-> r :body :error)))
        (is (= [{:index 0 :input {:body {:text "hi"}} :expected {:text "HI" :ok "yes"}
                 :actual {:text "hi" :ok "yes"}}]
               (-> r :body :failures))))
      (is (= 1 (-> (request sys :get "/api/defs/shout") :body :active)))
      (is (= "HEY" (-> (request sys :post "/x/shout" {:text "hey"}) :body :result :text))))

    (testing "an example that throws is reported, not raised"
      (let [r (put! {:source "(fn [_] (throw (ex-info \"broken\" {})))"
                     :examples [{:input nil :output 1}]})]
        (is (= 400 (:status r)))
        (is (= "exception: broken" (-> r :body :failures first :error)))))

    (testing "examples must be well formed"
      (is (= 400 (:status (put! {:source "(fn [x] x)" :examples [{:input 1}]})))))

    (testing "only definitions that pass examples are in the log"
      (is (= [{:event "define" :version 1 :examples-passed 1}]
             (map #(select-keys % [:event :version :examples-passed])
                  (:body (request sys :get "/api/log"))))))))

(deftest mcp-over-http
  (let [sys (test-system {})
        ping {:jsonrpc "2.0" :id 1 :method "ping"}
        rpc (fn ([msg] (request sys :post "/mcp" msg auth))
              ([msg headers] (request sys :post "/mcp" msg (merge auth headers))))]
    (testing "needs the token"
      (is (= 401 (:status (request sys :post "/mcp" ping)))))

    (testing "refuses browser origins other than localhost"
      (is (= 403 (:status (rpc ping {"origin" "https://example.com"}))))
      (is (= 403 (:status (rpc ping {"origin" "http://localhost.example.com"}))))
      (is (= 200 (:status (rpc ping {"origin" "http://localhost:3000"})))))
    (testing "extra allowed origins are exact matches"
      (let [allowed (mcp-api/parse-origins " http://172.20.1.5:8080/ ,,http://wsl.local:8080")]
        (is (= #{"http://172.20.1.5:8080" "http://wsl.local:8080"} allowed))
        (is (mcp-api/local-origin? allowed "http://172.20.1.5:8080"))
        (is (mcp-api/local-origin? allowed "http://127.0.0.1:8080"))
        (is (not (mcp-api/local-origin? allowed "http://172.20.1.5:9999")))
        (is (not (mcp-api/local-origin? allowed "https://example.com")))))

    (testing "initialize, then the initialized notification"
      (let [r (rpc {:jsonrpc "2.0" :id 1 :method "initialize"
                    :params {:protocolVersion "2025-06-18" :capabilities {}
                             :clientInfo {:name "test" :version "0"}}})]
        (is (= 200 (:status r)))
        (is (= "2025-06-18" (-> r :body :result :protocolVersion))))
      (is (= 202 (:status (rpc {:jsonrpc "2.0" :method "notifications/initialized"})))))

    (testing "define with examples compared as JSON, then call"
      (let [r (rpc {:jsonrpc "2.0" :id 2 :method "tools/call"
                    :params {:name "define"
                             :arguments {:name "status"
                                         :source "(fn [{:keys [body]}] {:ok :yes :n (inc (:n body))})"
                                         :examples [{:input {:body {:n 1}} :output {:ok "yes" :n 2}}]}}})]
        (is (false? (-> r :body :result :isError)))
        (is (= {:name "status" :version 1} (-> r :body :result :structuredContent))))
      (is (= {:result {:ok "yes" :n 42}}
             (-> (rpc {:jsonrpc "2.0" :id 3 :method "tools/call"
                       :params {:name "call" :arguments {:name "status" :body {:n 41}}}})
                 :body :result :structuredContent)))
      (testing "and the same definition is live over plain HTTP"
        (is (= {:result {:ok "yes" :n 42}} (:body (request sys :post "/x/status" {:n 41}))))))

    (testing "GET has no event stream"
      (is (= 405 (:status (request sys :get "/mcp" nil auth)))))))

(deftest live-changes-and-ui
  (let [sys (test-system {})]
    (is (= {:events [] :next 0} (:body (request sys :get "/api/changes?after=0&wait=0"))))
    (request sys :put "/api/defs/one" {:source "(fn [x] x)"} auth)
    (let [{:keys [events next]} (:body (request sys :get "/api/changes?after=0&wait=1"))]
      (is (= ["one"] (map :name events)))
      (is (= 1 next)))
    (is (= 400 (:status (request sys :get "/api/changes?wait=600"))))
    (testing "the UI page is served from the classpath"
      (let [r (request sys :get "/ui/index.html")]
        (is (= 200 (:status r)))
        (is (re-find #"gensymbiosis" (slurp (:body r))))))))

(deftest evolution-disabled
  (let [sys (test-system {:enabled? false})]
    (is (= 403 (:status (request sys :post "/mcp" {:jsonrpc "2.0" :id 1 :method "ping"} auth))))
    (is (= 403 (:status (request sys :put "/api/defs/hello" {:source "(fn [x] x)"} auth))))
    (is (= {} (:body (request sys :get "/api/defs"))))))

(deftest enabled-without-token-refuses-to-start
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"no token"
                        (test-system {:token nil}))))

(deftest middleware-can-be-added-while-running
  (let [sys (test-system {})
        seen (atom [])]
    (swap! (:middleware sys) conj (fn [handler] (fn [req] (swap! seen conj (:uri req)) (handler req))))
    (system/rebuild-handler! sys)
    (request sys :get "/health")
    (is (= ["/health"] @seen))))

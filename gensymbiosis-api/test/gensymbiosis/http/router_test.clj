(ns gensymbiosis.http.router-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.system :as system]
            [muuntaja.core :as m])
  (:import [java.io ByteArrayInputStream InputStream]))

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
                     body (-> (assoc :body (ByteArrayInputStream. (m/encode "application/json" body)))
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
        source "(fn [{:keys [query-params state]}] {:hi (get query-params \"name\") :keys (sort (keys state))})"]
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

(deftest evolution-disabled
  (let [sys (test-system {:enabled? false})]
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

(ns gensymbiosis.http.router-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.http.mcp-api :as mcp-api]
            [gensymbiosis.system :as system]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.world :as world]
            [muuntaja.core :as m])
  (:import [java.io ByteArrayInputStream InputStream]
           [java.net URI]
           [java.net.http HttpClient WebSocket WebSocket$Listener]
           [java.util.concurrent CompletionException LinkedBlockingQueue TimeUnit]
           [org.eclipse.jetty.server Server ServerConnector]))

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

(deftest environments-over-http
  (let [sys (test-system {})
        {:keys [status body]} (request sys :get "/api/environments")]
    (is (= 200 status))
    (is (= ["home" "dunes" "highlands" "marsh"] (map :id (:environments body))) "home and the starters")
    (is (every? (comp :hosts :census) (:environments body)))
    (is (= "home" (:canvas body)) "the canvas shows home to start")
    (system/stop sys)))

(deftest checking-the-token
  (let [sys (test-system {})
        check (fn [headers] (let [r (request sys :get "/api/token" nil headers)] [(:status r) (:body r)]))]
    (is (= [200 {:changes true :accepted true}] (check auth)))
    (is (= [200 {:changes true :accepted false}] (check nil)))
    (is (= [200 {:changes true :accepted false}] (check {"authorization" "Bearer nope"})))
    (system/stop sys))
  (let [sys (test-system {:enabled? false})]
    (is (= {:changes false :accepted false} (:body (request sys :get "/api/token" nil auth))))
    (system/stop sys)))

(deftest the-world-of-hosts-and-viruses-over-http
  (let [sys (test-system {})
        {:keys [status body]} (request sys :get "/api/life")]
    (is (= 200 status))
    (is (pos? (get-in body [:census :hosts])))
    (is (number? (get-in body [:params :contact])))
    (is (vector? (read-string (:organisms body))))
    (system/stop sys)))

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
        (is (re-find #"gensymbiosis" (slurp (:body r))))
        (testing "with the browser told to check before reusing it"
          (is (= "no-cache" (get-in r [:headers "Cache-Control"]))))
        (testing "and the check answered with 304 when nothing changed"
          (let [lm (get-in r [:headers "Last-Modified"])
                r2 (request sys :get "/ui/index.html" nil {"if-modified-since" lm})]
            (is (string? lm))
            (is (= 304 (:status r2)))
            (is (= "no-cache" (get-in r2 [:headers "Cache-Control"])))))))))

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

(deftest starters-and-habitat-over-http
  (let [sys (test-system {})
        hab (:habitat sys)]
    (is (some #{"counter"} (map :name (-> (request sys :get "/api/starters") :body :starters))))
    (testing "loading needs the token"
      (is (= 401 (:status (request sys :post "/api/starters/counter/load"))))
      (is (= 404 (:status (request sys :post "/api/starters/nope/load" nil auth))))
      (is (= 200 (:status (request sys :post "/api/starters/counter/load" nil auth)))))
    (habitat/await-snapshot hab :view 3000)
    (testing "events need the token too"
      (is (= 401 (:status (request sys :post "/api/habitat/events" {:type "inc"}))))
      (is (= 202 (:status (request sys :post "/api/habitat/events" {:type "inc"} auth)))))
    (habitat/await-snapshot hab #(= 1 (get-in % [:world :count])) 3000)
    (let [body (:body (request sys :get "/api/habitat"))]
      (is (= {:count 1} (:world body)))
      (is (= "div" (first (:view body))) "the view is hiccup as JSON")
      (is (= {:step true :view true} (:genes body))))
    (is (= 202 (:status (request sys :put "/api/habitat/world" {:count 10} auth))))
    (is (= {:count 10} (:world (habitat/await-snapshot hab #(= 10 (get-in % [:world :count])) 3000))))
    (habitat/stop! hab)))

(defn- json [s]
  (m/decode "application/json" (ByteArrayInputStream. (.getBytes (str s) "UTF-8"))))

(defn- connect
  "Open a WebSocket. Returns [ws queue-of-decoded-messages], or throws."
  [url headers]
  (let [q (LinkedBlockingQueue.)
        buf (StringBuilder.)
        listener (reify WebSocket$Listener
                   (onOpen [_ ws] (.request ws 1))
                   (onText [_ ws data last?]
                     (.append buf data)
                     (when last?
                       (.put q (json (str buf)))
                       (.setLength buf 0))
                     (.request ws 1)
                     nil))
        builder (reduce-kv (fn [b k v] (.header b k v))
                           (.newWebSocketBuilder (HttpClient/newHttpClient))
                           headers)]
    [(.join (.buildAsync builder (URI. url) listener)) q]))

(defn- next-message
  "The next message on `q` that `pred` likes, or nil after 30 seconds (or 5
  with nothing at all)."
  [^LinkedBlockingQueue q pred]
  (let [until (+ (System/currentTimeMillis) 30000)]
    (loop []
      (when-let [m (.poll q 5 TimeUnit/SECONDS)]
        (cond (pred m) m
              (< (System/currentTimeMillis) until) (recur))))))

(defn- send-text [^WebSocket ws x]
  (.join (.sendText ws (slurp (m/encode "application/json" x)) true)))

(deftest habitat-websocket
  ;; Bound to every interface, as under WSL, and reached through localhost.
  (let [sys (system/start {:http {:host "0.0.0.0" :port 0 :allowed-origins ""}
                           :store {}
                           :evolve {:enabled? true :token token :guard? true :timeout-ms 1000}})
        port (.getLocalPort ^ServerConnector (first (.getConnectors ^Server (:server sys))))
        url (str "ws://127.0.0.1:" port "/api/habitat/ws")]
    (try
      (request sys :post "/api/starters/counter/load" nil auth)
      (habitat/await-snapshot (:habitat sys) :view 3000)
      (testing "another site's page can't connect"
        (is (thrown? CompletionException (connect url {"Origin" "https://evil.example"}))))
      (let [[ws q] (connect url {"Origin" (str "http://localhost:" port)})]
        (testing "a snapshot arrives on connect, no token needed"
          (is (= {:count 0} (:world (next-message q #(= "snapshot" (:type %)))))))
        (testing "events before auth are refused"
          (send-text ws {:type "event" :event {:type "inc"}})
          (is (next-message q #(= "error" (:type %)))))
        (testing "a wrong token is refused"
          (send-text ws {:type "auth" :token "nope"})
          (is (false? (:ok (next-message q #(= "auth" (:type %)))))))
        (testing "after auth, events come back as new snapshots"
          (send-text ws {:type "auth" :token token})
          (is (true? (:ok (next-message q #(= "auth" (:type %))))))
          (send-text ws {:type "event" :event {:type "inc"}})
          (is (= {:count 1} (:world (next-message q #(and (= "snapshot" (:type %))
                                                         (= 1 (get-in % [:world :count]))))))))
        (testing "changes made elsewhere arrive too"
          (request sys :put "/api/habitat/world" {:count 99} auth)
          (is (next-message q #(= 99 (get-in % [:world :count])))))
        (.join (.sendClose ws WebSocket/NORMAL_CLOSURE "bye")))
      (finally (system/stop sys)))))

(deftest page-over-http
  (let [sys (test-system {})]
    (is (= 0 (-> (request sys :get "/api/page") :body :version)))
    (testing "eval needs the token"
      (is (= 401 (:status (request sys :post "/api/eval" {:code "(+ 1 2)"})))))
    (is (= {:value "3" :out ""} (:body (request sys :post "/api/eval" {:code "(+ 1 2)"} auth))))
    (is (= 400 (:status (request sys :post "/api/eval" {:code "(/ 1 0)"} auth))))
    (testing "a program shared over HTTP"
      (let [r (request sys :put "/api/page" {:cells (pr-str [{:id "draw" :source "(defn draw [d f] [])"}])} auth)]
        (is (= 200 (:status r)))
        (is (= 1 (-> r :body :version))))
      (is (= 400 (:status (request sys :put "/api/page" {:cells "{}"} auth))) "not a program"))
    (testing "reset"
      (request sys :post "/api/page/reset" nil auth)
      (is (= 2 (-> (request sys :get "/api/page") :body :version))))
    (system/stop sys)))

(deftest page-websocket
  (let [sys (system/start {:http {:host "127.0.0.1" :port 0 :allowed-origins ""}
                           :store {}
                           :evolve {:enabled? true :token token :guard? true :timeout-ms 1000}})
        port (.getLocalPort ^ServerConnector (first (.getConnectors ^Server (:server sys))))
        url (str "ws://127.0.0.1:" port "/api/page/ws")]
    (try
      (let [[ws q] (connect url {"Origin" (str "http://localhost:" port)})
            [ws2 q2] (connect url {})]
        (testing "the shared program arrives on connect"
          (is (= 9 (count (read-string (:cells (next-message q #(= "program" (:type %)))))))))
        (next-message q2 #(= "program" (:type %)))
        (testing "the portals arrive on connect"
          (is (= ["p1" "p2"] (map :id (read-string (:portals (next-message q #(= "portals" (:type %)))))))))
        (testing "while a page watches, the world's census arrives every tick"
          (is (number? (:hosts (read-string (:census (next-message q #(= "census" (:type %)))))))))
        (testing "an organism dropped into a portal goes into the server's world"
          (send-text ws2 {:type "through" :portal "p2"
                          :motes (pr-str [{:r 1.8 :organism {:id "h777777" :kind :host :genome '[(map inc)]}}])})
          (is (loop [n 50]
                (cond (world/organism (:world sys) "h777777") true
                      (zero? n) false
                      :else (do (Thread/sleep 100) (recur (dec n)))))))
        (testing "anyone can drop a mote into a portal; it comes out in every page"
          (send-text ws {:type "through" :portal "p1" :motes (pr-str [{:r 1 :hue 0}])})
          (is (next-message q2 (fn [m] (and (= "emerge" (:type m)) (= "p1" (:portal m))
                                            (some #(= 60.0 (:hue %)) (read-string (:motes m))))))))
        (testing "a page sees the canvas's battlefield, or one it picks"
          (is (= "home" (:env (next-message q #(= "battle" (:type %))))))
          (send-text ws {:type "view" :env "marsh"})
          (is (= "marsh" (:env (next-message q #(= "view" (:type %))))))
          (is (= "marsh" (:env (next-message q #(and (= "battle" (:type %)) (= "marsh" (:env %)))))))
          (is (= "home" (:env (next-message q2 #(= "battle" (:type %))))) "the other page still sees home")
          (send-text ws {:type "view" :env "nowhere"})
          (is (next-message q #(= "error" (:type %))))
          (send-text ws {:type "view" :env nil})
          (next-message q #(and (= "view" (:type %)) (nil? (:env %))))
          (is (next-message q #(and (= "battle" (:type %)) (= "home" (:env %))))))
        (testing "a page picks a side, and every page hears how many are on each"
          (send-text ws {:type "hello" :player "page-test-1"})
          (let [m (next-message q #(and (= "side" (:type %)) (:can %)))]
            (is (true? (:can m)))
            (is (= ["home" "marsh" "highlands" "dunes"] (map :id (:sides m)))))
          (send-text ws {:type "side" :pick "marsh"})
          (is (= "marsh" (:side (next-message q #(and (= "side" (:type %)) (:side %))))))
          (let [m (next-message q2 #(and (= "side" (:type %)) (seq (filter (comp pos? :players) (:sides %)))))]
            (is (nil? (:side m)) "the other page hasn't picked")
            (is (= 1 (:players (first (filter #(= "marsh" (:id %)) (:sides m))))))
            (is (= "home" (:suggest m))))
          (send-text ws {:type "side" :pick "rebels"})
          (is (next-message q #(= "error" (:type %)))))
        (testing "a player orders robots of their own side, and only theirs"
          (let [w    (environments/world-of (:environments sys) "home")
                ids  (keys (:hosts @(:state w)))
                mine (filter #(= "marsh" (get-in @(:state w) [:hosts % :faction])) ids)]
            (send-text ws {:type "order" :ids (vec ids) :mode "hold"})
            (is (= (count mine) (:n (next-message q #(= "ordered" (:type %))))))
            (is (every? #(nil? (get-in @(:state w) [:hosts % :order]))
                        (remove (set mine) ids))
                "other sides' robots are left alone"))
          (send-text ws {:type "order" :ids [] :mode "dance"})
          (is (re-find #"no mode" (:message (next-message q #(= "error" (:type %))))))
          (send-text ws2 {:type "order" :ids [] :mode "hold"})
          (is (re-find #"side" (:message (next-message q2 #(= "error" (:type %)))))
              "a page on no side can't give orders"))
        (testing "battle messages carry the builds, the side's energy and the gates"
          (let [m (next-message q #(= "battle" (:type %)))]
            (is (vector? (:builds m)))
            (is (map? (:energy m)))
            (is (string? (:gate-state m)))))
        (testing "a player builds only on their own side's world"
          (send-text ws {:type "build" :kind "turret" :x 0.5 :y 0.5})
          (let [m (next-message q #(= "built" (:type %)))]
            (is (false? (:ok m)))
            (is (= "world" (:why m)) "this page looks at home; its side is the marsh"))
          (send-text ws {:type "build" :kind "moat" :x 0.5 :y 0.5})
          (is (re-find #"can't build" (:message (next-message q #(= "error" (:type %))))))
          (send-text ws2 {:type "build" :kind "wall" :x 0.5 :y 0.5})
          (is (re-find #"side" (:message (next-message q2 #(= "error" (:type %)))))))
        (testing "changing portals needs the token"
          (send-text ws {:type "portal-add" :kind "grow"})
          (is (next-message q #(= "error" (:type %)))))
        (testing "eval before auth is refused"
          (send-text ws {:type "eval" :id 1 :code "(+ 1 2)"})
          (is (next-message q #(= "error" (:type %)))))
        (send-text ws {:type "auth" :token token})
        (is (true? (:ok (next-message q #(= "auth" (:type %))))))
        (testing "code goes to the server and the answer comes back"
          (send-text ws {:type "eval" :id 2 :code "(+ 1 2)"})
          (is (= {:type "result" :id 2 :value "3" :out ""} (next-message q #(= "result" (:type %))))))
        (testing "code the server pushes reaches every page, the watcher too"
          (send-text ws {:type "eval" :id 3 :code "(page-eval! '(page/log! \"hi\"))"})
          (is (= "(page/log! \"hi\")" (:code (next-message q2 #(= "eval" (:type %)))))))
        (testing "a shared program reaches every page"
          (send-text ws {:type "program" :cells (pr-str [{:id "draw" :source "(defn draw [d f] [])"}])})
          (is (= 1 (:version (next-message q2 #(= "program" (:type %)))))))
        (testing "reports reach the reflex, which can answer"
          (send-text ws {:type "eval" :id 4 :code "(on-report! (fn [{:keys [n]}] (page-eval! (list 'page/log! (inc n)))))"})
          (next-message q #(and (= "result" (:type %)) (= 4 (:id %))))
          (send-text ws {:type "report" :data "{:n 41}"})
          (is (= "(page/log! 42)" (:code (next-message q2 #(= "eval" (:type %)))))))
        (testing "with the token, portals can be added and linked"
          (send-text ws {:type "portal-add" :kind "grow"})
          (is (= 3 (count (read-string (:portals (next-message q2 #(and (= "portals" (:type %))
                                                                           (= 3 (count (read-string (:portals %)))))))))))
          (send-text ws {:type "portal-update" :id "p1" :changes (pr-str {:to "p3"})})
          (is (= "p3" (:to (first (read-string (:portals (next-message q2 #(and (= "portals" (:type %))
                                                                                  (:to (first (read-string (:portals %)))))))))))))
        (testing "reset tells every page"
          (send-text ws {:type "reset"})
          (is (next-message q2 #(= "reset" (:type %))))
          (is (= 2 (count (read-string (:portals (-> (request sys :get "/api/portals") :body)))))
              "and the portals are back to known good"))
        (.join (.sendClose ws WebSocket/NORMAL_CLOSURE "bye"))
        (.join (.sendClose ws2 WebSocket/NORMAL_CLOSURE "bye")))
      (finally (system/stop sys)))))

(deftest the-lab-over-http
  (let [sys (test-system {})
        pulled (request sys :get "/api/lab/organisms?env=marsh&kind=host&n=5")
        {:keys [organisms macros]} (read-string (get-in pulled [:body :edn]))
        g (:genome (first organisms))]
    (is (= 200 (:status pulled)))
    (is (= 5 (count organisms)))
    (is (every? #(= :host (:kind %)) organisms))
    (is (map? macros))
    (testing "one organism by id"
      (is (= (:id (first organisms))
             (:id (read-string (get-in (request sys :get (str "/api/lab/organism?env=marsh&id=" (:id (first organisms))))
                                       [:body :edn])))))
      (is (= 404 (:status (request sys :get "/api/lab/organism?env=marsh&id=h999999")))))
    (testing "a sandbox run"
      (let [{:keys [status body]} (request sys :post "/api/lab/sandbox"
                                           {:genome (pr-str g) :kind "host" :env "marsh" :ticks 30})]
        (is (= 200 status))
        (is (= 30 (count (:rows body))))
        (is (seq (:proteins body))))
      (is (= 400 (:status (request sys :post "/api/lab/sandbox" {:genome "(nonsense" :kind "host"})))))
    (testing "release needs the token"
      (is (= 401 (:status (request sys :post "/api/lab/release" {:genome (pr-str g) :kind "host"}))))
      (let [{:keys [status body]} (request sys :post "/api/lab/release" {:genome (pr-str g) :kind "host"} auth)]
        (is (= 200 status))
        (is (= g (:genome body)))))
    (is (= 404 (:status (request sys :get "/api/lab/organisms?env=nowhere"))))
    (system/stop sys)))

(deftest the-monitoring-centre-over-http
  (let [sys (test-system {})
        r (request sys :get "/api/watch")]
    (is (= 200 (:status r)))
    (is (= ["home" "dunes" "highlands" "marsh"] (map :id (get-in r [:body :envs]))))
    (is (= 401 (:status (request sys :post "/api/watch" {:fog true}))))
    (is (true? (get-in (request sys :post "/api/watch" {:fog true :scheme {:delay 4}} auth) [:body :fog])))
    (is (= 400 (:status (request sys :post "/api/watch" {:mode "chaos"} auth))))
    (is (= 3.0 (get-in (request sys :post "/api/watch/intervene" {:do "close-gate" :from "marsh" :to "home"} auth)
                       [:body :cost])))
    (is (= 400 (:status (request sys :post "/api/watch/intervene" {:do "nuke"} auth))))
    (is (re-find #"defn control" (get-in (request sys :get "/api/watch/controller") [:body :source])))
    (is (= 400 (:status (request sys :put "/api/watch/controller" {:source "(oops"} auth))))
    (is (= 200 (:status (request sys :post "/api/watch/reset" nil auth))))
    (system/stop sys)))

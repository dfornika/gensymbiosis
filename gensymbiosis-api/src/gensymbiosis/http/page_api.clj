(ns gensymbiosis.http.page-api
  "The canvas page's line to the server: a WebSocket for code going both
  ways, plus a few plain HTTP endpoints for scripts and tests.

  GET /api/page/ws is a WebSocket. Messages are JSON objects; Clojure code
  and data inside them travel as EDN text.
  The server sends:
    {\"type\": \"program\", \"epoch\", \"version\", \"cells\": EDN, \"author\", \"at\"}
        the shared program, on connect and whenever it changes
    {\"type\": \"eval\", \"code\": \"...\"}      evaluate this in your program
    {\"type\": \"log\", \"text\": \"...\"}       show this in the console
    {\"type\": \"reset\"}                    back to known good, fresh world, no timers
    {\"type\": \"result\", \"id\", \"value\": EDN, \"out\"} or {..., \"error\"}
        the answer to an eval sent by this page
    {\"type\": \"auth\", \"ok\": true|false}   {\"type\": \"error\", \"message\"}
  and accepts (all but auth need the token first):
    {\"type\": \"auth\", \"token\": \"...\"}
    {\"type\": \"eval\", \"id\": n, \"code\": \"...\"}   Clojure for the server to eval
    {\"type\": \"program\", \"cells\": EDN}       share a new program with every page
    {\"type\": \"report\", \"data\": EDN}         data for the server's reflex
    {\"type\": \"reset\"}                         stop the server's loops, known-good program
  The server eval is real `eval` (gensymbiosis.playground): with the token,
  anything goes."
  (:require [clojure.core.async :as a]
            [clojure.edn :as edn]
            [clojure.tools.logging :as log]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.http.mcp-api :as mcp-api]
            [gensymbiosis.page :as page]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.playground :as playground]
            [muuntaja.core :as m]
            [ring.websocket :as ws]))

(def ping-ms 20000)

(def max-messages-per-second
  "Per socket. A page in a loop with itself shouldn't be able to drown the
  server; messages beyond this get one error a second and are dropped."
  40)

(defn- encode [x] (slurp (m/encode "application/json" x)))

(defn- send-json! [socket x]
  (when (ws/open? socket)
    (ws/send socket (encode x)
             (fn [])
             (fn [e] (log/debug e "page websocket: send failed")))))

(defn- decode [message]
  (try
    (let [x (m/decode "application/json"
                      (java.io.ByteArrayInputStream. (.getBytes (str message) "UTF-8")))]
      (if (map? x) x {:type ::bad}))
    (catch Exception _ {:type ::bad})))

(defn read-edn
  "EDN text -> {:value v} or {:error msg}."
  [s]
  (if-not (string? s)
    {:error "expected EDN text"}
    (try {:value (edn/read-string s)}
         (catch Exception e {:error (str "not EDN: " (ex-message e))}))))

(defn program-message [p]
  (-> (select-keys p [:epoch :version :author :at])
      (assoc :type "program" :cells (pr-str (:cells p)))))

(defn- outgoing [{:keys [kind] :as msg}]
  (case kind
    :program (program-message (:program msg))
    :eval    {:type "eval" :code (:code msg)}
    :log     {:type "log" :text (:text msg)}
    :reset   {:type "reset"}
    nil))

(defn- over-rate? [rate]
  (let [now (quot (System/currentTimeMillis) 1000)
        {:keys [n]} (swap! rate (fn [{:keys [second] :as r}]
                                  (if (= second now) (update r :n inc) {:second now :n 1})))]
    (> n max-messages-per-second)))

(defn ws-listener
  "A Ring WebSocket listener for one page."
  [pg {:keys [enabled? token]}]
  (let [authed?  (atom false)
        watching (atom nil)
        rate     (atom {:second 0 :n 0})
        warned   (atom 0)]
    {:on-open
     (fn [socket]
       (let [ch (page/watch! pg)]
         (reset! watching ch)
         (send-json! socket (program-message (page/program pg)))
         (a/go-loop []
           (let [[msg port] (a/alts! [ch (a/timeout ping-ms)])]
             (if (= port ch)
               (when msg
                 (some->> (outgoing msg) (send-json! socket))
                 (recur))
               (do (when (ws/open? socket)
                     (try (ws/ping socket) (catch Exception _)))
                   (recur)))))))

     :on-message
     (fn [socket message]
       (let [{:keys [type] :as msg} (decode message)
             refuse (fn [why] (send-json! socket {:type "error" :message why}))
             gated  (fn [f]
                      (cond
                        (not @authed?)
                        (refuse "send {\"type\": \"auth\", \"token\": ...} first")

                        (over-rate? rate)
                        (let [now (System/currentTimeMillis)]
                          (when (> (- now @warned) 1000)
                            (reset! warned now)
                            (refuse (str "more than " max-messages-per-second
                                         " messages a second; dropping some"))))

                        :else (f)))]
         (case type
           "auth"
           (let [ok (boolean (and enabled? (seq token) (string? (:token msg))
                                  (evolve-api/constant-time= (:token msg) token)))]
             (reset! authed? ok)
             (send-json! socket (cond-> {:type "auth" :ok ok}
                                  (not enabled?) (assoc :error "evolution is disabled on this server")
                                  (and enabled? (not ok)) (assoc :error "wrong token"))))

           "eval"
           (gated (fn []
                    (if (string? (:code msg))
                      ;; Off the socket's thread: an eval can take seconds.
                      (future
                        (send-json! socket (merge {:type "result" :id (:id msg)}
                                                  (playground/eval-string (:code msg)))))
                      (refuse "eval needs code, a string"))))

           "program"
           (gated (fn []
                    (let [{:keys [value error]} (read-edn (:cells msg))
                          r (if error {:error error} (page/set-program! pg value "a page"))]
                      (when (:error r) (refuse (str "program not shared: " (:error r)))))))

           "report"
           (gated (fn []
                    (let [{:keys [value error]} (read-edn (:data msg))]
                      (if error (refuse error) (page/report! pg value)))))

           "reset"
           (gated (fn [] (playground/reset-page!)))

           (refuse "expected a JSON object with type auth, eval, program, report or reset"))))

     :on-close
     (fn [_ _ _]
       (some->> @watching (page/unwatch! pg)))

     :on-error
     (fn [_ e]
       (log/debug e "page websocket error"))}))

(defn routes [{:keys [config page]}]
  (let [gate (evolve-api/wrap-writes (:evolve config))
        allowed-origins (mcp-api/parse-origins (get-in config [:http :allowed-origins]))]
    [["/api/page"
      {:get {:summary "The canvas page's shared program (cells as EDN text)"
             :handler (fn [_] {:status 200 :body (dissoc (program-message (page/program page)) :type)})}
       :put {:summary "Share a new program with every page: {\"cells\": EDN text}"
             :middleware [gate]
             :parameters {:body [:map [:cells :string]]}
             :handler (fn [request]
                        (let [{:keys [value error]} (read-edn (-> request :parameters :body :cells))
                              r (if error
                                  {:error error}
                                  (page/set-program! page value (evolve-api/author request)))]
                          (if (:error r)
                            {:status 400 :body r}
                            {:status 200 :body (dissoc (program-message r) :type)})))}}]
     ["/api/page/reset"
      {:post {:summary "Stop the server's loops and put the known-good program back"
              :middleware [gate]
              :handler (fn [_]
                         (playground/reset-page!)
                         {:status 200 :body {:cells (pr-str cells/known-good)}})}}]
     ["/api/eval"
      {:post {:summary "Evaluate Clojure on the server (real eval: token only): {\"code\": \"...\"}"
              :middleware [gate]
              :parameters {:body [:map [:code :string]]}
              :handler (fn [request]
                         (let [r (playground/eval-string (-> request :parameters :body :code))]
                           {:status (if (:error r) 400 200) :body r}))}}]
     ["/api/page/ws"
      {:no-doc true
       :middleware [[mcp-api/wrap-local-origin allowed-origins]]
       :get {:handler (fn [request]
                        (if (ws/upgrade-request? request)
                          {::ws/listener (ws-listener page (:evolve config))}
                          {:status 400 :body {:error "expected a WebSocket upgrade"}}))}}]]))

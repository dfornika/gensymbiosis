(ns gensymbiosis.http.habitat-api
  "HTTP and WebSocket surface of the habitat and the starters.

  GET /api/habitat/ws is a WebSocket. The server sends JSON text messages:
    {\"type\": \"snapshot\", \"version\", \"world\", \"view\", \"error\", \"genes\"}
      on connect and after every change
    {\"type\": \"auth\", \"ok\": true|false}   answer to an auth message
    {\"type\": \"error\", \"message\": \"...\"}
  and accepts:
    {\"type\": \"auth\", \"token\": \"...\"}   needed before anything below
    {\"type\": \"event\", \"event\": {...}}   an event for habitat-step
    {\"type\": \"world\", \"world\": ...}     replace the world
  Watching needs no token. Browsers can't put headers on a WebSocket, so the
  token goes in the first message rather than the URL, where it would end up
  in logs. The upgrade itself goes through the same Origin check as /mcp, so
  another site open in the browser can't connect."
  (:require [clojure.core.async :as a]
            [clojure.tools.logging :as log]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.http.mcp-api :as mcp-api]
            [gensymbiosis.starters :as starters]
            [muuntaja.core :as m]
            [ring.websocket :as ws]))

(def ping-ms
  "Ping idle sockets this often so proxies and Jetty's idle timeout don't
  close them."
  20000)

(defn safe-snapshot
  "A snapshot whose world and view are sure to encode as JSON."
  [snapshot]
  (-> snapshot
      (update :world evolve-api/json-safe)
      (update :view evolve-api/json-safe)))

(defn- encode [x]
  (slurp (m/encode "application/json" x)))

(defn- send-json! [socket x]
  (when (ws/open? socket)
    (ws/send socket (encode x)
             (fn [])
             (fn [e] (log/debug e "habitat websocket: send failed")))))

(defn- snapshot-message [s]
  (assoc (safe-snapshot s) :type "snapshot"))

(defn- decode [message]
  (try
    (let [x (m/decode "application/json"
                       (java.io.ByteArrayInputStream. (.getBytes (str message) "UTF-8")))]
      (if (map? x) x {:type ::bad}))
    (catch Exception _ {:type ::bad})))

(defn ws-listener
  "A Ring WebSocket listener for one connection."
  [hab {:keys [enabled? token]}]
  (let [authed? (atom false)
        watching (atom nil)]
    {:on-open
     (fn [socket]
       (let [ch (habitat/watch! hab)]
         (reset! watching ch)
         (send-json! socket (snapshot-message (habitat/snapshot hab)))
         ;; Forward every new snapshot; ping when quiet. Ends when the
         ;; watch channel is closed on disconnect.
         (a/go-loop []
           (let [[s port] (a/alts! [ch (a/timeout ping-ms)])]
             (if (= port ch)
               (when s
                 (send-json! socket (snapshot-message s))
                 (recur))
               (do (when (ws/open? socket)
                     (try (ws/ping socket) (catch Exception _)))
                   (recur)))))))

     :on-message
     (fn [socket message]
       (let [{:keys [type] :as msg} (decode message)
             refuse (fn [why] (send-json! socket {:type "error" :message why}))]
         (case type
           "auth"
           (let [ok (boolean (and enabled? (seq token) (string? (:token msg))
                                  (evolve-api/constant-time= (:token msg) token)))]
             (reset! authed? ok)
             (send-json! socket (cond-> {:type "auth" :ok ok}
                                  (not enabled?) (assoc :error "evolution is disabled on this server")
                                  (and enabled? (not ok)) (assoc :error "wrong token"))))

           "event"
           (if @authed?
             (habitat/send! hab (:event msg))
             (refuse "send {\"type\": \"auth\", \"token\": ...} first"))

           "world"
           (if @authed?
             (habitat/set-world! hab (:world msg))
             (refuse "send {\"type\": \"auth\", \"token\": ...} first"))

           (refuse "expected a JSON object with type auth, event or world"))))

     :on-close
     (fn [_ _ _]
       (some->> @watching (habitat/unwatch! hab)))

     :on-error
     (fn [_ e]
       (log/debug e "habitat websocket error"))}))

(def starter-name-schema
  [:re {:description "a starter's name"} #"^[a-z][a-z0-9-]{0,40}$"])

(defn routes [{:keys [config genome habitat]}]
  (let [gate (evolve-api/wrap-writes (:evolve config))
        allowed-origins (mcp-api/parse-origins (get-in config [:http :allowed-origins]))]
    [["/api/starters"
      {:get {:summary "Ready-made definitions to load"
             :handler (fn [_] {:status 200 :body {:starters (starters/catalog)}})}}]
     ["/api/starters/:name/load"
      {:post {:summary "Load a starter: give the habitat its world (if any) and define its definitions"
              :public? false
              :middleware [gate]
              :parameters {:path [:map [:name starter-name-schema]]}
              :handler (fn [request]
                         (let [r (starters/load! genome habitat (-> request :parameters :path :name)
                                                 {:equiv evolve-api/json-equiv
                                                  :author (str (evolve-api/author request) " (starter)")})]
                           {:status (cond (nil? (:error r)) 200
                                          (:results r) 400
                                          :else 404)
                            :body r}))}}]
     ["/api/habitat"
      {:get {:summary "The habitat now: world, rendered view, last error, which genes exist"
             :handler (fn [_] {:status 200 :body (safe-snapshot (habitat/snapshot habitat))})}}]
     ["/api/habitat/events"
      {:post {:summary "Queue an event for habitat-step"
              :public? false
              :middleware [gate]
              :parameters {:body :any}
              :handler (fn [request]
                         (habitat/send! habitat (-> request :parameters :body))
                         {:status 202 :body {:queued true}})}}]
     ["/api/habitat/world"
      {:put {:summary "Replace the habitat's world"
             :public? false
             :middleware [gate]
             :parameters {:body :any}
             :handler (fn [request]
                        (habitat/set-world! habitat (-> request :parameters :body))
                        {:status 202 :body {:queued true}})}}]
     ["/api/habitat/ws"
      {:no-doc true
       :middleware [[mcp-api/wrap-local-origin allowed-origins]]
       :get {:handler (fn [request]
                        (if (ws/upgrade-request? request)
                          {::ws/listener (ws-listener habitat (:evolve config))}
                          {:status 400 :body {:error "expected a WebSocket upgrade"}}))}}]]))

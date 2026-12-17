(ns gensymbiosis.ui.page.wire
  "The canvas page's WebSocket to the server (/api/page/ws). Data travels
  as EDN text inside JSON messages.

  Watching needs no token: the page gets the server's portals, the motes
  that come out of them, the battlefield and the environments. Anyone may
  drop motes into a portal (through!) and carry robots; moving portals
  and choosing what the canvas shows need the token."
  (:require [cljs.reader]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.ui.page.cues :as cues]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.sound :as sound]))

;; {:connected? bool :authed? bool :message str}
(defonce !wire (atom {:connected? false :authed? false}))

(defonce ^:private !socket (atom nil))
(defonce ^:private !token (atom ""))

(defn- ws-url []
  (str (if (= "https:" js/location.protocol) "wss:" "ws:")
       "//" js/location.host "/api/page/ws"))

(defn- send-json! [x]
  (let [^js ws @!socket]
    (when (and ws (= 1 (.-readyState ws)))
      (.send ws (js/JSON.stringify (clj->js x)))
      true)))

(defn- authed? [] (:authed? @!wire))

(defn- read-edn [s] (cljs.reader/read-string s))

(defn- on-message [^js e]
  (let [m (js->clj (js/JSON.parse (.-data e)))]
    (try
      (case (get m "type")
        "portals" (engine/set-portals! {:portals (read-edn (get m "portals"))
                                        :auto?   (get m "auto")
                                        :kinds   (read-edn (get m "kinds"))})
        "emerge"  (engine/emerge! (get m "portal") (read-edn (get m "motes")))
        ;; Only the battlefield this page looks at: after a switch, one
        ;; from the old world may still be on its way.
        "battle"  (let [env (get m "env") want @engine/!looking]
                    (when (or (nil? want) (nil? env) (= env want))
                      (battlefield/receive! m)))
        "census"  (engine/set-census! {:census  (read-edn (get m "census"))
                                       :history (read-edn (get m "history"))})
        "environments" (let [old @engine/!environments
                             new (read-edn (get m "view"))]
                         (when (and old (not= (:canvas old) (:canvas new)) (nil? @engine/!looking))
                           (battlefield/reset-field!))
                         (engine/set-environments! new)
                         (sound/play! (cues/cues old new)))
        "view"    nil
        "ordered" (swap! engine/!squad assoc :took (get m "n"))
        "built"   (swap! engine/!build assoc :ok (true? (get m "ok")) :error (get m "error") :at (js/Date.now))
        "side"    (reset! engine/!side {:side    (get m "side")
                                        :can     (true? (get m "can"))
                                        :sides   (mapv (fn [x] {:id (get x "id") :players (get x "players")})
                                                       (get m "sides"))
                                        :suggest (get m "suggest")})
        "card"    (battlefield/set-card! (get m "id") (read-edn (get m "card")))
        "reset"   (engine/reset-here!)
        "auth"    (swap! !wire assoc :authed? (true? (get m "ok")) :message (get m "error"))
        "error"   (js/console.warn "server:" (get m "message"))
        nil)
      (catch :default err
        (js/console.warn "couldn't read a" (get m "type") "message:" (ex-message err))))))

(defn- authenticate! []
  (when (seq @!token)
    (send-json! {:type "auth" :token @!token})))

(defn connect!
  "Open the socket, once per page load, and keep it open."
  []
  (when-not @!socket
    (letfn [(open []
              (let [ws (js/WebSocket. (ws-url))]
                (reset! !socket ws)
                (set! (.-onopen ws) (fn []
                                      (swap! !wire assoc :connected? true)
                                      (authenticate!)
                                      ;; Who this page is, for a server
                                      ;; without sign-in.
                                      (when-let [p (engine/player-id)]
                                        (send-json! {:type "hello" :player p}))
                                      ;; A world this page picked before.
                                      (when-let [id @engine/!looking]
                                        (send-json! {:type "view" :env id}))))
                (set! (.-onmessage ws) on-message)
                (set! (.-onclose ws) (fn []
                                       (swap! !wire assoc :connected? false :authed? false)
                                       (js/setTimeout open 1000)))))]
      (open))))

(defn set-token!
  "Use `token` from now on, and authenticate the open socket with it."
  [token]
  (when (not= token @!token)
    (reset! !token (or token ""))
    (if (seq token)
      (authenticate!)
      (swap! !wire assoc :authed? false :message nil))))

(defn- through!
  "Motes fell into `portal` here. True if they're on their way."
  [portal motes]
  (send-json! {:type "through" :portal portal :motes (pr-str motes)}))

(defn- carry!
  "A robot held at x, y (0-1) here, or put down there."
  [id x y drop?]
  (send-json! {:type "carry" :id id :x x :y y :drop (boolean drop?)}))

(defn- look!
  "Look at environment `id`'s battlefield (nil: the canvas's)."
  [id]
  (send-json! {:type "view" :env id}))

(defn- ask-card!
  "Ask the server for robot `id`'s gene card."
  [id]
  (send-json! {:type "card" :id id}))

(defn- pick-side!
  "Play for faction `id`."
  [id]
  (send-json! {:type "side" :pick id}))

(defn- order!
  "Robots `ids` of your side: an order (mode keyword), at x, y or not."
  [ids mode x y]
  (send-json! (cond-> {:type "order" :ids ids :mode (name mode)}
                (number? x) (assoc :x x :y y))))

(defn- build!
  "Build a `kind` (keyword) at x, y on your own world."
  [kind x y]
  (send-json! {:type "build" :kind (name kind) :x x :y y}))

(defn- power!
  "Fill your world's gate to `to` with power."
  [to]
  (send-json! {:type "power" :to to}))

(defn- unbuild!
  "Take down your build `id`."
  [id]
  (send-json! {:type "unbuild" :id id}))

(defn update-portal!
  "Move portal `id` on the server: {:x :y :ox :oy} (token only)."
  [id changes]
  (when (authed?)
    (send-json! {:type "portal-update" :id id :changes (pr-str changes)})))

(defn show-on-canvas!
  "Ask the server to show environment `id` on every canvas (token only)."
  [id]
  (when (authed?)
    (send-json! {:type "canvas" :env id})))

(defn install!
  "Let the engine reach the server through this socket."
  []
  (reset! engine/!link {:through through! :portal-update update-portal! :carry carry!
                        :view look!
                        :card ask-card! :side pick-side! :order order!
                        :build build! :unbuild unbuild! :power power!}))

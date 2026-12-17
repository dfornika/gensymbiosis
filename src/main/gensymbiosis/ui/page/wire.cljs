(ns gensymbiosis.ui.page.wire
  "The canvas page's WebSocket to the server (/api/page/ws), for code going
  both ways. Code and data travel as EDN text inside JSON messages.

  Watching needs no token: the page gets the server's shared program and
  whatever code the server pushes. With the token it can also send code for
  the server to evaluate, share its program with every other page, report
  data to the server's reflex, and reset the server.

  Portals: anyone may drop motes into one (through!); adding, removing,
  linking, moving and rewriting portals needs the token."
  (:require [cljs.reader]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.ui.page.console :as console]
            [gensymbiosis.ui.page.cues :as cues]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.sound :as sound]))

(def adopted-key
  "Which shared program this browser last took on: {:epoch :version}."
  "gensymbiosis-page-adopted")

;; {:connected? bool :authed? bool :message str :version n}
(defonce !wire (atom {:connected? false :authed? false}))

(defonce ^:private !socket (atom nil))
(defonce ^:private !token (atom ""))
(defonce ^:private !next-id (atom 0))

(defn- ws-url []
  (str (if (= "https:" js/location.protocol) "wss:" "ws:")
       "//" js/location.host "/api/page/ws"))

(defn- send-json! [x]
  (let [^js ws @!socket]
    (when (and ws (= 1 (.-readyState ws)))
      (.send ws (js/JSON.stringify (clj->js x)))
      true)))

(defn- authed? [] (:authed? @!wire))

(defn- adopted []
  (try (some-> (.getItem js/localStorage adopted-key) cljs.reader/read-string)
       (catch :default _ nil)))

(defn- newer?
  "Should this page take on the server's program? Yes if it's from a
  different server run, or newer than the last one taken on here. So edits
  made here without the token survive a reload, until the shared program
  changes."
  [{:keys [epoch version]}]
  (let [a (adopted)]
    (or (not= epoch (:epoch a)) (> version (:version a)))))

(defn- on-program [m]
  (let [p {:epoch (get m "epoch") :version (get m "version")}]
    (swap! !wire assoc :version (:version p) :author (get m "author"))
    (when (newer? p)
      (try
        (engine/adopt! (cljs.reader/read-string (get m "cells")))
        (.setItem js/localStorage adopted-key (pr-str p))
        (catch :default e
          (console/add! :error (str "couldn't read the server's program: " (ex-message e))))))))

(defn- on-message [^js e]
  (let [m (js->clj (js/JSON.parse (.-data e)))]
    (case (get m "type")
      "program" (on-program m)
      "eval"    (let [code (get m "code")
                      {:keys [error]} (engine/eval-pushed! code)]
                  (console/add! :pushed code)
                  (when error (console/add! :error error)))
      "log"     (console/add! :log (get m "text"))
      "portals" (try
                  (engine/set-portals! {:portals (cljs.reader/read-string (get m "portals"))
                                        :auto?   (get m "auto")
                                        :kinds   (cljs.reader/read-string (get m "kinds"))})
                  (catch :default e
                    (console/add! :error (str "couldn't read the server's portals: " (ex-message e)))))
      "emerge"  (try
                  (engine/emerge! (get m "portal") (cljs.reader/read-string (get m "motes")))
                  (catch :default _ nil))
      "battle"  (try
                  (battlefield/receive! m)
                  (catch :default _ nil))
      "census"  (try
                  (engine/set-census! {:census  (cljs.reader/read-string (get m "census"))
                                       :history (cljs.reader/read-string (get m "history"))})
                  (catch :default _ nil))
      "environments" (try
                       (let [old @engine/!environments
                             new (cljs.reader/read-string (get m "view"))]
                         (engine/set-environments! new)
                         (sound/play! (cues/cues old new)))
                       (catch :default _ nil))
      "reset"   (do (engine/reset-here!)
                    (console/add! :note "the server reset every page"))
      "result"  (do (when (seq (get m "out")) (console/add! :out (get m "out")))
                    (if-let [err (get m "error")]
                      (console/add! :error err)
                      (console/add! :value (get m "value"))))
      "auth"    (let [ok (true? (get m "ok"))]
                  (swap! !wire assoc :authed? ok :message (get m "error")))
      "error"   (console/add! :error (get m "message"))
      nil)))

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
                                      (authenticate!)))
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

(defn eval!
  "Send `code` (text) for the server to evaluate. The result lands in the
  console."
  [code]
  (if (authed?)
    (do (console/add! :sent code)
        (send-json! {:type "eval" :id (swap! !next-id inc) :code code}))
    (console/add! :error "Enter the token at the top to send code to the server.")))

(defn- share! [cells]
  (when (authed?)
    (send-json! {:type "program" :cells (pr-str cells)})))

(defn- report! [data]
  (when (authed?)
    (send-json! {:type "report" :data (pr-str data)})))

(defn- reset-server! []
  (when (authed?)
    (send-json! {:type "reset"})))

(defn- through!
  "Motes fell into `portal` here. True if they're on their way."
  [portal motes]
  (send-json! {:type "through" :portal portal :motes (pr-str motes)}))

(defn- with-token [msg]
  (if (authed?)
    (send-json! msg)
    (do (console/add! :error "Enter the token at the top to change portals.") nil)))

(defn update-portal!
  "Change portal `id` on the server: {:x :y :ox :oy :to :source}."
  [id changes]
  (when (authed?)
    (send-json! {:type "portal-update" :id id :changes (pr-str changes)})))

(defn add-portal! [kind] (with-token {:type "portal-add" :kind kind}))

(defn remove-portal! [id] (with-token {:type "portal-remove" :id id}))

(defn set-auto! [on?] (with-token {:type "portals-auto" :on (boolean on?)}))

(defn show-on-canvas!
  "Ask the server to show environment `id` on every canvas (token only)."
  [id]
  (if (authed?)
    (send-json! {:type "canvas" :env id})
    (do (console/add! :error "Enter the token at the top to change what the canvas shows.") nil)))

(defn install!
  "Let the engine (and so the program) reach the server through this socket."
  []
  (reset! engine/!link {:eval eval! :report report! :share share! :reset reset-server!
                        :through through! :portal-update update-portal!}))

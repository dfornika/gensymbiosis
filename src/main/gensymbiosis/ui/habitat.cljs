(ns gensymbiosis.ui.habitat
  "The habitat panel: a WebSocket to the server's habitat, the view it
  renders, and the events that clicks on that view send back."
  (:require [clojure.string :as str]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.hiccup :as hiccup]
            [gensymbiosis.ui.util :refer [pretty]]
            [uix.core :as uix :refer [defui $]]))

(defn- ws-url []
  (str (if (= "https:" js/location.protocol) "wss:" "ws:")
       "//" js/location.host "/api/habitat/ws"))

(defn- send-json! [ws x]
  (when (and ws (= 1 (.-readyState ws)))
    (.send ws (js/JSON.stringify (clj->js x)))
    true))

(defn- authenticate!
  "Send the token as the socket's auth message. Outside the component, so
  the effects below can use it without listing it as a dependency."
  [ws token]
  (when (seq token)
    (send-json! ws {:type "auth" :token token})))

(defn use-habitat
  "Connect to the habitat and stay connected. Watching needs no token; the
  token (when there is one) is sent as the first message so events can go
  the other way."
  [token]
  (let [[snapshot set-snapshot!]   (uix/use-state nil)
        [connected? set-connected!] (uix/use-state false)
        [authed? set-authed!]       (uix/use-state false)
        [message set-message!]      (uix/use-state nil)
        ws-ref                      (uix/use-ref nil)
        token-ref                   (uix/use-ref token)
        authed-ref                  (uix/use-ref false)]
    (uix/use-effect
     (fn []
       (let [stopped? (atom false)]
         (letfn [(connect []
                   (let [ws (js/WebSocket. (ws-url))]
                     (reset! ws-ref ws)
                     (set! (.-onopen ws)
                           (fn [] (set-connected! true) (authenticate! ws @token-ref)))
                     (set! (.-onmessage ws)
                           (fn [e]
                             (let [m (js->clj (js/JSON.parse (.-data e)))]
                               (case (get m "type")
                                 "snapshot" (set-snapshot! m)
                                 "auth"     (let [ok (true? (get m "ok"))]
                                              (reset! authed-ref ok)
                                              (set-authed! ok)
                                              (set-message! (get m "error")))
                                 "error"    (set-message! (get m "message"))
                                 nil))))
                     (set! (.-onclose ws)
                           (fn []
                             (reset! authed-ref false)
                             (set-connected! false)
                             (set-authed! false)
                             (when-not @stopped? (js/setTimeout connect 1000))))))]
           (connect)
           (fn []
             (reset! stopped? true)
             (some-> @ws-ref .close)))))
     [])
    ;; A new token: authenticate the open socket with it.
    (uix/use-effect
     (fn []
       (reset! token-ref token)
       (authenticate! @ws-ref token)
       js/undefined)
     [token])
    {:snapshot snapshot
     :connected? connected?
     :authed? authed?
     :message message
     :send-event! (fn [event]
                    (cond
                      (not @authed-ref) (set-message! "Enter the token at the top to interact.")
                      (send-json! @ws-ref {:type "event" :event event}) (set-message! nil)
                      :else (set-message! "Not connected; trying again.")))}))

(defui habitat-panel [{:keys [token]}]
  (let [{:keys [snapshot connected? authed? message send-event!]} (use-habitat token)
        {:strs [view error genes world]} snapshot]
    ($ :section {:class "habitat"}
       ($ :h2 "Habitat")
       ($ :div {:class "muted"}
          (cond
            (not connected?) "○ connecting"
            authed? "● connected: click away, and changes to habitat-step or habitat-view show up here as they land"
            :else "● watching: enter the token at the top to interact"))
       (when error ($ :p {:class "bad"} error))
       (when message ($ :p {:class "bad"} message))
       ($ :div {:class "stage"}
          (if (some? view)
            (hiccup/element view send-event!)
            ($ :p {:class "muted"}
               (if (get genes "view")
                 "habitat-view returned nothing."
                 "Nothing here yet. Load a starter, or define habitat-view (and habitat-step)."))))
       ($ :details
          ($ :summary {:class "muted"} "World")
          ($ :pre (pretty world))))))

(defui starters-panel [{:keys [token]}]
  (let [[starters set-starters!] (uix/use-state [])
        [result set-result!]     (uix/use-state nil)
        [busy set-busy!]         (uix/use-state nil)
        load!                    (fn [starter-name]
                                   (set-busy! starter-name)
                                   (-> (api/load-starter! token starter-name)
                                       (.then (fn [{:keys [status body]}]
                                                (set-result! (assoc body :status status :starter starter-name))))
                                       (.catch (fn [e] (set-result! {:status 0 :error (.-message e)})))
                                       (.finally #(set-busy! nil))))]
    (uix/use-effect
     (fn []
       (-> (api/starters)
           (.then (fn [{:keys [body]}] (set-starters! (vec (:starters body))))))
       js/undefined)
     [])
    ($ :section
       ($ :h2 "Starters")
       ($ :ul {:class "plain starters"}
          (for [{starter-name :name :keys [title description habitat]} starters]
            ($ :li {:key starter-name}
               ($ :div {:class "row" :style {:margin-top 0 :justify-content "space-between"}}
                  ($ :strong title)
                  ($ :button {:class "quiet"
                              :aria-label (str "Load " title)
                              :disabled (or (str/blank? token) (some? busy))
                              :on-click #(load! starter-name)}
                     (if (= busy starter-name) "Loading..." "Load")))
               ($ :div {:class "muted"} description (when habitat " (habitat)")))))
       (when (str/blank? token)
         ($ :p {:class "muted"} "Enter the token at the top to load one."))
       (when-let [{:keys [status error starter results]} result]
         (if (= 200 status)
           ($ :p {:class "ok"} (str "Loaded " starter "."))
           ($ :div
              ($ :p {:class "bad"} (or error (str "status " status)))
              (for [{def-name :name e :error} results :when e]
                ($ :p {:key def-name :class "bad"} (str def-name ": " e)))))))))

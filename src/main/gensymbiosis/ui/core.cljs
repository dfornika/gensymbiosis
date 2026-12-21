(ns gensymbiosis.ui.core
  "The page: canvas, galaxy, lab, monitor, the cell dish and Storm, with the
  token box."
  (:require [clojure.string :as str]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.bench :as bench]
            [gensymbiosis.ui.eva :as eva]
            [gensymbiosis.ui.galaxy :as galaxy]
            [gensymbiosis.ui.lab :as lab]
            [gensymbiosis.ui.mode :as mode]
            [gensymbiosis.ui.monitor :as monitor]
            [gensymbiosis.ui.page :as page]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.storm :as storm]
            [gensymbiosis.ui.util :refer [on-text]]
            [uix.core :as uix :refer [defui $]]
            [uix.dom]))

(def token-key "gensymbiosis-token")

(defn use-token []
  (let [[token set-token!] (uix/use-state #(or (.getItem js/localStorage token-key) ""))]
    [token (fn [t]
             (.setItem js/localStorage token-key t)
             (set-token! t))]))

(defn use-live
  "Whether the page can reach the server, kept current by long polling
  /api/changes (which also answers at once whenever anything changes)."
  []
  (let [[live? set-live!] (uix/use-state false)]
    (uix/use-effect
     (fn []
       (let [stopped? (atom false)]
         (letfn [(poll [after]
                   (when-not @stopped?
                     (-> (api/changes after 20)
                         (.then (fn [{:keys [status body]}]
                                  (if (not= 200 status)
                                    (throw (js/Error. (str "status " status)))
                                    (do (set-live! true)
                                        ;; A restarted server's log is shorter, and its next
                                        ;; is below ours, so following next is right both ways.
                                        (poll (:next body))))))
                         (.catch (fn [_]
                                   (set-live! false)
                                   (js/setTimeout #(poll 0) 2000))))))]
           (poll 0))
         (fn [] (reset! stopped? true))))
     [])
    live?))

;; ---------------------------------------------------------------------------
;; Components

(def view-key "gensymbiosis-view")

(def views #{"canvas" "galaxy" "lab" "monitor" "cells" "storm"})

(defn use-token-check
  "Asks the server whether it takes `token`, a moment after typing stops.
  One of :blank, :checking, :accepted, :rejected, :off or :unknown."
  [token]
  (let [[state set-state!] (uix/use-state :blank)]
    (uix/use-effect
     (fn []
       (if (str/blank? token)
         (do (set-state! :blank) js/undefined)
         (let [stale? (atom false)
               timer  (js/setTimeout
                       (fn []
                         (-> (api/check-token token)
                             (.then (fn [{:keys [status body]}]
                                      (when-not @stale?
                                        (set-state! (cond
                                                      (not= 200 status)   :unknown
                                                      (:accepted body)    :accepted
                                                      (false? (:changes body)) :off
                                                      :else               :rejected)))))
                             (.catch (fn [_] (when-not @stale? (set-state! :unknown))))))
                       400)]
           (set-state! :checking)
           (fn [] (reset! stale? true) (js/clearTimeout timer)))))
     [token])
    state))

(def token-states
  {:blank    [nil "muted" "no token: you can watch, not change"]
   :checking [nil "muted" "checking..."]
   :accepted ["✓ accepted" "ok" "the server takes this token for changes"]
   :rejected ["✗ not accepted" "bad" "the server doesn't take this token"]
   :off      ["changes are off" "bad" "this server has changes turned off, whatever the token"]
   :unknown  ["can't check" "bad" "couldn't reach the server to check the token"]})

(defui token-box [{:keys [token set-token!]}]
  (let [[shown? set-shown!] (uix/use-state false)
        state               (use-token-check token)
        [label cls title]   (token-states state)]
    ($ :<>
       ($ :label {:style {:margin 0}} "Token")
       ($ :input {:type (if shown? "text" "password") :value token :aria-label "Token"
                  :placeholder "needed to change anything" :autoComplete "off" :spellCheck false
                  :style {:width "16rem"} :on-change (on-text set-token!)})
       ($ :button {:class "quiet" :aria-label (if shown? "Hide token" "Show token")
                   :aria-pressed shown? :title (if shown? "Hide the token" "Show the token as plain text")
                   :on-click #(set-shown! not)}
          (if shown? "Hide" "Show"))
       ($ :span {:class (str "token-status " cls) :role "status" :aria-label "Token status" :title title}
          (or label (when (= state :checking) "…"))))))

(defui user-box
  "Who's signed in, with sign out (a plain form, so the server's cookie
  and CSRF check do the work) and, for admins, the page that lets people in."
  [{:keys [user]}]
  ($ :<>
     ($ :span {:class "muted" :title (:email user)} (or (:name user) (:email user)))
     (when (:admin user)
       ($ :a {:href "/auth/admin" :class "button quiet"} "Admin"))
     ($ :form {:method "post" :action "/auth/sign-out" :style {:margin 0 :display "inline"}}
        ($ :input {:type "hidden" :name "csrf" :value (:csrf user)})
        ($ :button {:type "submit" :class "quiet"} "Sign out"))))

(defui header-bar [{:keys [live? token set-token! view set-view!]}]
  ($ :header
     ($ :h1 "gensymbiosis")
     ($ :nav {:class "views" :role "tablist"}
        (for [[v label] [["canvas" "Canvas"] ["galaxy" "Galaxy"] ["lab" "Lab"] ["monitor" "Monitor"] ["cells" "Cells"] ["storm" "Storm"]]]
          ($ :button {:key v :role "tab" :aria-selected (= v view)
                      :class (str "tab" (when (= v view) " selected"))
                      :on-click #(set-view! v)}
             label)))
     ($ :span {:class (if live? "ok" "bad")} (if live? "● live" "○ reconnecting"))
     (when (#{"lab" "monitor" "galaxy"} view) ($ eva/look-switch))
     ($ :span {:class "spacer"})
     (when-let [user (mode/user)]
       ($ user-box {:user user}))
     (when-not (mode/public?)
       ($ token-box {:token token :set-token! set-token!}))))

(defui app []
  (let [live?                    (use-live)
        [token set-token!]       (use-token)
        [view set-view-state!]   (uix/use-state #(or (views (.get (js/URLSearchParams. js/location.search) "view"))
                                                     (views (.getItem js/localStorage view-key))
                                                     "canvas"))
        set-view!                (uix/use-callback (fn [v]
                                                     (.setItem js/localStorage view-key v)
                                                     (set-view-state! v))
                                                   [])]
    (uix/use-effect
     (fn []
       ;; "Study in the Lab" on a robot's card opens the Lab.
       (add-watch lab/!study ::study (fn [_ _ _ o] (when o (set-view! "lab"))))
       ;; The canvas's "Galaxy" button opens the Galaxy.
       (add-watch engine/!open-galaxy ::galaxy (fn [_ _ _ id] (when id (set-view! "galaxy"))))
       #(do (remove-watch lab/!study ::study)
            (remove-watch engine/!open-galaxy ::galaxy)))
     [set-view!])
    ($ :<>
       ($ header-bar {:live? live? :token token :set-token! set-token! :view view :set-view! set-view!})
       (case view
         "galaxy"    ($ eva/frame-always ($ galaxy/galaxy-view {:go-canvas! #(set-view! "canvas")}))
         "lab"       ($ eva/frame ($ lab/lab-view {:token token}))
         "monitor"   ($ eva/frame ($ monitor/monitor-view {:token token}))
         "cells"     ($ bench/cells-page)
         "storm"     ($ storm/storm-page)
         ($ page/page {:token token})))))

;; ---------------------------------------------------------------------------
;; Entry points

(defonce root (delay (uix.dom/create-root (js/document.getElementById "app"))))

(defn render []
  (uix.dom/render-root ($ app) @root))

(defn ^:export init
  "Ask the server what kind it is, then draw. If it can't say, draw anyway
  as a local server would."
  []
  (-> (api/request "GET" "/api/mode")
      (.then (fn [{:keys [status body]}] (when (= 200 status) (mode/set-mode! body))))
      (.catch (fn [_]))
      (.finally render)))

(defn ^:dev/after-load reload! []
  (render))

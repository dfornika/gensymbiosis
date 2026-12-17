(ns gensymbiosis.ui.page
  "The canvas page: the program's world drawn with Pixi, its sliders, and
  the code view that shows (and changes) the program itself."
  (:require [gensymbiosis.ui.mode :as mode]
            [gensymbiosis.ui.page.code-view :as code-view]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.profile :as profile]
            [gensymbiosis.ui.page.environments :as environments]
            [gensymbiosis.ui.page.sound :as sound]
            [gensymbiosis.ui.page.stage :as stage]
            [gensymbiosis.ui.page.wire :as wire]
            [uix.core :as uix :refer [defui $]]))

(def open-key "gensymbiosis-code-open")
(def envs-key "gensymbiosis-environments-open")

(def error-boundary
  "Catches a render error below it (say, a control the program made that
  React can't draw) and offers a way back, instead of a blank page."
  (uix/create-error-boundary
   {:derive-error-state (fn [error] {:error error})
    :did-catch          (fn [error _info] (js/console.warn "page error boundary:" error))}
   (fn [[state set-state!] {:keys [children]}]
     (if-let [e (:error state)]
       ($ :div {:class "boundary bad" :role "alert"}
          ($ :p (str "Something on this page broke: " (ex-message e)))
          ($ :button {:on-click (fn []
                                  (engine/reset-page!)
                                  (set-state! {}))}
             "Reset to known good"))
       children))))

(defn- phone?
  "Is the screen phone-narrow? Panels start folded away there, so the
  robots aren't hidden under them."
  []
  (.-matches (js/matchMedia "(max-width: 700px)")))

(defui controls-panel []
  (let [{:keys [controls settings]} (code-view/use-ui)
        [open? set-open!] (uix/use-state #(not (phone?)))]
    ($ :details {:class "controls" :aria-label "Controls" :open open?
                 :on-toggle (fn [^js e] (set-open! (.. e -target -open)))}
       ($ :summary "Sliders")
       (for [{:keys [id label step] lo :min hi :max} controls
             :let [v (get settings id)]]
         ($ :label {:key (str id)}
            ($ :span (str (or label (name id)) " "
                          (cond (integer? v) v (number? v) (.toFixed v 2) :else "")))
            ($ :input {:type "range"
                       :aria-label (or label (name id))
                       :min (or lo 0) :max (or hi 1) :step (or step 0.01)
                       :value (if (number? v) v 0)
                       :on-change (fn [^js e]
                                    (engine/set-setting! id (js/parseFloat (.. e -target -value))))}))))))

(defui fps []
  (let [[n set-n!] (uix/use-state 0)]
    (uix/use-effect
     (fn []
       (let [id (js/setInterval #(set-n! @stage/!fps) 500)]
         #(js/clearInterval id)))
     [])
    ($ :span {:class "muted fps" :data-testid "fps"} (str n " fps"))))

(defui link-status []
  (let [{:keys [connected? authed? message version]} (code-view/use-atom wire/!wire)]
    ($ :span {:class "muted link" :data-testid "link"
              :title (str "The server's shared program is at version " version)}
       (cond
         (not connected?) "○ offline: this page runs on its own"
         authed? "● linked: edits go to every open page"
         (mode/public?) "● watching: your edits stay on this page"
         message "● watching: the server didn't take the token"
         :else "● watching: enter the token to share edits"))))

(defui toolbar [{:keys [code-open? set-code-open! envs-open? set-envs-open!]}]
  (let [[sound? set-sound!] (uix/use-state (sound/on?))
        [pixels? set-pixels!] (uix/use-state @stage/!pixels)]
    ($ :div {:class "page-toolbar"}
       ($ :button {:on-click #(set-code-open! (not code-open?)) :aria-pressed code-open?}
          (if code-open? "Hide code" "Code"))
       ($ :button {:class "quiet" :on-click #(set-envs-open! (not envs-open?)) :aria-pressed envs-open?}
          "Environments")
       ($ :button {:class "quiet"
                   :on-click (fn []
                               (if sound?
                                 (do (sound/stop!) (set-sound! false))
                                 (-> (sound/start!) (.then #(set-sound! true)))))}
          (if sound? "Sound off" "Sound on"))
       ($ :button {:class "quiet" :aria-pressed pixels?
                   :title "Draw the canvas in big pixels, or smooth"
                   :on-click (fn [] (stage/set-pixels! (not pixels?)) (set-pixels! (not pixels?)))}
          "Pixels")
       ($ :button {:class "quiet" :on-click engine/reset-page!} "Reset")
       ($ fps)
       ($ link-status))))

(defui night-veil
  "Night falls on the canvas when it falls in the world the canvas shows."
  []
  (let [view   (code-view/use-atom engine/!environments)
        night? (:night (some #(when (= (:canvas view) (:id %)) %) (:envs view)))]
    ($ :div {:class (str "night-veil" (when night? " on")) :aria-hidden true})))

(defui page [{:keys [token]}]
  (uix/use-effect
   (fn []
     (wire/install!)
     (wire/connect!)
     js/undefined)
   [])
  (uix/use-effect
   (fn [] (wire/set-token! token) js/undefined)
   [token])
  (let [[code-open? set-open!] (uix/use-state #(= "true" (.getItem js/localStorage open-key)))
        set-code-open! (fn [v]
                         (.setItem js/localStorage open-key (str v))
                         (set-open! v))
        ;; Open unless someone closed it here, or the screen is a phone's.
        [envs-open? set-envs!] (uix/use-state #(if-let [v (.getItem js/localStorage envs-key)]
                                                 (not= "false" v)
                                                 (not (phone?))))
        set-envs-open! (fn [v]
                         (.setItem js/localStorage envs-key (str v))
                         (set-envs! v))]
    ($ error-boundary
       ($ :div {:class "page"}
          ($ :div {:class "page-main"}
             ($ toolbar {:code-open? code-open? :set-code-open! set-code-open!
                         :envs-open? envs-open? :set-envs-open! set-envs-open!})
             ($ stage/stage)
             ($ night-veil)
             ($ profile/profile)
             (when envs-open? ($ environments/panel))
             ($ controls-panel))
          ($ code-view/code-view {:open? code-open? :on-close #(set-code-open! false)})))))

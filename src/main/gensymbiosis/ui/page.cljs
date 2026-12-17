(ns gensymbiosis.ui.page
  "The canvas page: the server's battlefield and the canvas's own motes
  and portals, drawn with Pixi, with the environments panel and a robot's
  profile beside it."
  (:require [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.mode :as mode]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.hooks :as hooks]
            [gensymbiosis.ui.page.profile :as profile]
            [gensymbiosis.ui.page.environments :as environments]
            [gensymbiosis.ui.page.sound :as sound]
            [gensymbiosis.ui.page.stage :as stage]
            [gensymbiosis.ui.page.wire :as wire]
            [uix.core :as uix :refer [defui $]]))

(def envs-key "gensymbiosis-environments-open")

(def error-boundary
  "Catches a render error below it and offers a way back, instead of a
  blank page."
  (uix/create-error-boundary
   {:derive-error-state (fn [error] {:error error})
    :did-catch          (fn [error _info] (js/console.warn "page error boundary:" error))}
   (fn [[state set-state!] {:keys [children]}]
     (if-let [e (:error state)]
       ($ :div {:class "boundary bad" :role "alert"}
          ($ :p (str "Something on this page broke: " (ex-message e)))
          ($ :button {:on-click (fn []
                                  (engine/reset-here!)
                                  (battlefield/reset-field!)
                                  (set-state! {}))}
             "Start the canvas again"))
       children))))

(defn- phone?
  "Is the screen phone-narrow? Panels start folded away there, so the
  robots aren't hidden under them."
  []
  (.-matches (js/matchMedia "(max-width: 700px)")))

(defui fps []
  (let [[n set-n!] (uix/use-state 0)]
    (uix/use-effect
     (fn []
       (let [id (js/setInterval #(set-n! @stage/!fps) 500)]
         #(js/clearInterval id)))
     [])
    ($ :span {:class "muted fps" :data-testid "fps"} (str n " fps"))))

(defui link-status []
  (let [{:keys [connected? authed? message]} (hooks/use-atom wire/!wire)]
    ($ :span {:class "muted link" :data-testid "link"}
       (cond
         (not connected?) "○ offline: this page runs on its own"
         authed? "● linked: you can move portals"
         (or (mode/public?) (nil? message)) "● watching"
         :else "● watching: the server didn't take the token"))))

(defui toolbar [{:keys [envs-open? set-envs-open!]}]
  (let [[sound? set-sound!] (uix/use-state (sound/on?))
        [pixels? set-pixels!] (uix/use-state @stage/!pixels)]
    ($ :div {:class "page-toolbar"}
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
       ($ fps)
       ($ link-status))))

(defn- hex [c] (str "#" (.padStart (.toString c 16) 6 "0")))

(defui world-switch
  "A row of buttons along the bottom of the canvas, one for each world:
  tap one to watch its battlefield. Big enough for a thumb, and it
  scrolls sideways when there are more worlds than fit."
  []
  (let [view    (hooks/use-atom engine/!environments)
        _       (hooks/use-atom engine/!looking)
        shown   (engine/shown-env)
        ids     (let [have (set (map :id (:envs view)))]
                  (concat (filter have places/ids) (sort (remove (set places/ids) have))))]
    (when (< 1 (count ids))
      ($ :nav {:class "world-switch" :aria-label "Watch a world"}
         (for [id ids
               :let [here? (= id shown)
                     colour (get-in places/by-id [id :colour])]]
           ($ :button {:key id :class (str "quiet" (when here? " here")) :aria-pressed here?
                       :data-testid "look-at" :data-env id
                       :title (str "Watch " (places/name-of id)
                                   (when (= id (:canvas view)) " (where the portals lead)"))
                       :on-click (fn []
                                   (reset! engine/!picked nil)
                                   (engine/look-at! id))}
              ($ :i {:aria-hidden true :style {:background (if colour (hex colour) "#888")}})
              (places/name-of id)))))))

(defui night-veil
  "Night falls on the canvas when it falls in the world the canvas shows."
  []
  (let [view   (hooks/use-atom engine/!environments)
        _      (hooks/use-atom engine/!looking)
        shown  (engine/shown-env)
        night? (:night (some #(when (= shown (:id %)) %) (:envs view)))]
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
  (let [;; Open unless someone closed it here, or the screen is a phone's.
        [envs-open? set-envs!] (uix/use-state #(if-let [v (.getItem js/localStorage envs-key)]
                                                 (not= "false" v)
                                                 (not (phone?))))
        set-envs-open! (fn [v]
                         (.setItem js/localStorage envs-key (str v))
                         (set-envs! v))]
    ($ error-boundary
       ($ :div {:class "page"}
          ($ :div {:class "page-main"}
             ($ toolbar {:envs-open? envs-open? :set-envs-open! set-envs-open!})
             ($ stage/stage)
             ($ night-veil)
             ($ world-switch)
             ($ profile/profile)
             (when envs-open? ($ environments/panel)))))))

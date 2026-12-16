(ns gensymbiosis.ui.page.profile
  "The card that opens when you click a robot on the canvas: a big
  portrait, its name (which you can change), its serial, parent and age,
  a few traits read from its genes, and how it's doing."
  (:require [clojure.string :as str]
            [gensymbiosis.life.names :as names]
            [gensymbiosis.life.sprites :as sprites]
            [gensymbiosis.ui.lab :as lab]
            [gensymbiosis.ui.names :as player-names]
            [gensymbiosis.ui.page.code-view :as code-view]
            [gensymbiosis.ui.page.engine :as engine]
            [uix.core :as uix :refer [defui $]]))

(def state-words {:S "healthy" :I "infected" :R "recovered"})

(defn- use-live-organism
  "The picked robot as the canvas has it, checked twice a second; keeps
  the last one seen once it's gone, with :gone true."
  [eid]
  (let [[o set-o!] (uix/use-state #(engine/picked-organism eid))]
    (uix/use-effect
     (fn []
       (let [id (js/setInterval
                 (fn [] (set-o! (fn [old] (if-let [now (engine/picked-organism eid)]
                                            now
                                            (some-> old (assoc :gone true))))))
                 500)]
         #(js/clearInterval id)))
     [eid])
    o))

(defui name-line [{:keys [organism]}]
  (let [_                    (code-view/use-atom player-names/!renamed)
        shown                (player-names/display-name organism)
        [editing? set-edit!] (uix/use-state false)
        [text set-text!]     (uix/use-state shown)
        save!                (fn []
                               (player-names/rename! organism text)
                               (set-edit! false))]
    (if editing?
      ($ :form {:class "profile-rename" :on-submit (fn [e] (.preventDefault e) (save!))}
         ($ :input {:value text :aria-label "New name" :auto-focus true :max-length 24
                    :on-change #(set-text! (.. % -target -value))})
         ($ :button {:type "submit" :class "small"} "Save")
         ($ :button {:type "button" :class "quiet small" :on-click #(set-edit! false)} "Cancel"))
      ($ :div {:class "profile-name"}
         ($ :h2 shown)
         ($ :button {:class "quiet small" :title "Give this robot a name of your own"
                     :on-click (fn [] (set-text! shown) (set-edit! true))}
            "Rename")
         (when (player-names/renamed? organism)
           ($ :span {:class "muted-light"} (str "born " (player-names/born-name organism))))))))

(defui card [{:keys [eid on-close]}]
  (let [o (use-live-organism eid)]
    (when o
      (let [s      (sprites/of o)
            st     (keyword (:state o))
            traits (names/traits (vec (:genome o)))]
        ($ :section {:class "profile-card" :role "dialog" :aria-label (str "Profile of " (player-names/display-name o))
                     :data-testid "profile"}
           ($ :button {:class "quiet small profile-close" :aria-label "Close" :on-click on-close} "×")
           ($ :div {:class "profile-top"}
              ($ :img {:class "profile-portrait" :alt "" :src (lab/sprite-url s)
                       :width (* 8 (:w s)) :height (* 8 (:h s))})
              ($ :div
                 ($ name-line {:organism o})
                 ($ :dl {:class "profile-facts"}
                    ($ :dt "Serial") ($ :dd (str (:id o)))
                    ($ :dt "Parent") ($ :dd (or (some-> (:parent o) str) "none known"))
                    ($ :dt "Age") ($ :dd (str (or (:age o) 0) " ticks"))
                    ($ :dt "Genome") ($ :dd (str (count (:genome o)) " bytes")))))
           ($ :p {:class "profile-mood"}
              (str (player-names/display-name o) " is " (get state-words st "healthy") " and "
                   (names/mood o) "."
                   (when (:gone o) " It has left the canvas.")))
           ($ :ul {:class "profile-traits" :aria-label "Traits"}
              (for [{:keys [word why]} traits]
                ($ :li {:key word :title why}
                   ($ :b word) ($ :span {:class "muted-light"} (str ": " why))))))))))

(defui profile
  "The open profile, if any."
  []
  (let [picked (code-view/use-atom engine/!picked)]
    (uix/use-effect
     (fn []
       (let [esc (fn [^js e] (when (= "Escape" (.-key e)) (reset! engine/!picked nil)))]
         (.addEventListener js/window "keydown" esc)
         #(.removeEventListener js/window "keydown" esc)))
     [])
    (when-let [eid (:eid picked)]
      ($ card {:key eid :eid eid :on-close #(reset! engine/!picked nil)}))))

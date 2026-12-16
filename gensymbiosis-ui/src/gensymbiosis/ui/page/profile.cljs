(ns gensymbiosis.ui.page.profile
  "The card that opens when you click a robot on the canvas: a big
  portrait, its name (which you can change), its serial, parent and age,
  a few traits read from its genes, and how it's doing."
  (:require [clojure.string :as str]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.names :as names]
            [gensymbiosis.life.sprites :as sprites]
            [gensymbiosis.life.thoughts :as thoughts]
            [gensymbiosis.ui.lab :as lab]
            [gensymbiosis.ui.names :as player-names]
            [gensymbiosis.ui.page.code-view :as code-view]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.sound :as sound]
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

(defn- glint
  "The sprite with its eyes and lights flashed white, for a note."
  [s]
  (cond-> s (= 6 (count (:palette s))) (update :palette assoc 4 0xffffff 5 0xffffff)))

(defui portrait
  "The robot's portrait. Poke it and it squishes down, springs back up and
  plays its genome: one note per instruction, as the ribosome reads it,
  with a playhead along its bytes and its eyes flashing on the notes."
  [{:keys [organism]}]
  (let [[pokes set-pokes!] (uix/use-state 0)
        [head set-head!]   (uix/use-state nil)
        frame              (uix/use-ref nil)
        genome             (vec (:genome organism))
        own-macros         (:macros organism)
        notes              (uix/use-memo #(when (dna/byte-genome? genome)
                                            (lab/score genome (merge dna/default-macros own-macros)))
                                         [genome own-macros])
        stop!              (fn []
                             (some-> @frame js/cancelAnimationFrame)
                             (reset! frame nil)
                             (set-head! nil))
        follow!            (fn [t0]
                             (let [end (+ 0.4 (reduce max 0 (map :t notes)))]
                               ((fn tick []
                                  (let [s (/ (- (js/performance.now) t0) 1000)]
                                    (if (> s end)
                                      (stop!)
                                      (do (set-head! (max 0 (dec (count (take-while #(<= (:t %) s) notes)))))
                                          (reset! frame (js/requestAnimationFrame tick)))))))))
        poke!              (fn []
                             (set-pokes! inc)
                             (if @frame
                               (do (sound/stop-score!) (stop!))
                               (when (seq notes)
                                 (set-head! 0)
                                 (-> (sound/play-score! notes stop!)
                                     (.then #(follow! (+ 50 (js/performance.now))))
                                     (.catch (fn [_] (stop!)))))))
        _                  (uix/use-effect (fn [] #(do (sound/stop-score!) (some-> @frame js/cancelAnimationFrame))) [])
        s                  (sprites/of organism)
        note               (when head (get notes head))
        shown              (if (and note (odd? head)) (glint s) s)
        n                  (max 1 (count genome))]
    ($ :button {:class "profile-poke" :title "Poke it" :aria-label "Poke it: it plays its genome"
                :data-testid "profile-poke" :on-click poke!}
       ($ :img {:key pokes :class (str "profile-portrait" (when (pos? pokes) " squish")) :alt ""
                :src (lab/sprite-url shown) :width (* 6 (:w s)) :height (* 6 (:h s))})
       ($ :span {:class "profile-track" :aria-hidden true}
          (when note
            ($ :span {:style {:left (str (* 100 (/ (:at note 0) n)) "%")
                              :width (str (max 2 (* 100 (/ (:n note 1) n))) "%")}})))
       ($ :span {:class "profile-reading" :data-testid "profile-reading"}
          (if note (str "byte " (:at note) " of " (count genome)) "")))))

(defui thought-line
  "What it's thinking, a new line every few seconds."
  [{:keys [organism traits]}]
  (let [[n set-n!] (uix/use-state 0)]
    (uix/use-effect
     (fn []
       (let [id (js/setInterval #(set-n! inc) 7000)]
         #(js/clearInterval id)))
     [])
    (when-let [t (thoughts/thought organism traits n)]
      ($ :p {:class "profile-thought" :data-testid "profile-thought"} (str "“" t "”")))))

(defui card [{:keys [eid on-close]}]
  (let [o (use-live-organism eid)]
    (when o
      (let [st     (keyword (:state o))
            traits (names/traits (vec (:genome o)))]
        ($ :section {:class "profile-card" :role "dialog" :aria-label (str "Profile of " (player-names/display-name o))
                     :data-testid "profile"}
           ($ :button {:class "quiet small profile-close" :aria-label "Close" :on-click on-close} "×")
           ($ :div {:class "profile-top"}
              ($ portrait {:organism o})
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
           ($ thought-line {:organism o :traits (map :word traits)})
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

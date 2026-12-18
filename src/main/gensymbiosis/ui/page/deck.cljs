(ns gensymbiosis.ui.page.deck
  "The Command Deck on the canvas page: a chip that says who holds it and
  who's taking it, news when it changes hands, and, for the side that
  holds it, a warning when an outbreak starts on any world
  (gensymbiosis.contest)."
  (:require [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.hooks :as hooks]
            [uix.core :as uix :refer [defui $]]))

(defn- hex [c] (str "#" (.padStart (.toString c 16) 6 "0")))

(defn colour-of [id] (if-let [c (get-in places/by-id [id :colour])] (hex c) "#888"))

(defn outbreaks
  "Worlds where an outbreak has just started, from the `old` environments
  view to the `new` one: at least three more robots ill, and a tenth of
  them."
  [old new]
  (let [before (into {} (map (juxt :id #(get-in % [:census :I] 0))) (:envs old))]
    (vec (for [e (:envs new)
               :let [was (get before (:id e))
                     now (get-in e [:census :I] 0)
                     hosts (max 1 (get-in e [:census :hosts] 1))]
               :when (and was (>= (- now was) (max 3 (* 0.1 hosts))))]
           (:id e)))))

(defn news
  "What to tell this page, going from the `old` environments view to the
  `new` one, playing for `side`: the deck changing hands, and, while
  `side` holds it, outbreaks starting. A list of {:text :tone}."
  [old new side]
  (let [was (get-in old [:deck :holder])
        now (get-in new [:deck :holder])]
    (vec (concat
          (when (and old now (not= was now))
            [{:text (str (places/name-of now) " took the Command Deck"
                         (cond (= now side) ": no fog for you, and outbreak warnings"
                               (= was side) " from you"))
              :tone (if (= now side) :good :news)}])
          (when (and side (= now side) (= was side))
            (for [id (outbreaks old new)]
              {:text (str "Outbreak starting on " (places/name-of id)) :tone :warn}))))))

(defui chip
  "Who holds the Command Deck, and who's taking it."
  [{:keys [deck side]}]
  (let [{:keys [holder claim progress take-s]} deck]
    (when (or holder claim)
      ($ :div {:class "deck-chip" :data-testid "deck-chip"
               :title "The Command Deck, in the middle of the station: stand there alone to take it"}
         ($ :span {:class "deck-label"} "Command Deck")
         (if holder
           ($ :b {:style {:color (colour-of holder)}}
              (str (places/name-of holder) (when (= holder side) " (you)")))
           ($ :span {:class "deck-none"} "nobody"))
         (when claim
           ($ :span {:class "deck-claim"}
              ($ :i {:style {:background (colour-of claim)
                             :width (str (js/Math.round (* 100 (/ (or progress 0) (max 1 take-s)))) "%")}})
              (str (places/name-of claim) " taking it")))))))

(defui deck
  "The chip, and news for a few seconds when there is some."
  []
  (let [view (hooks/use-atom engine/!environments)
        side (:side (hooks/use-atom engine/!side))
        prev (uix/use-ref nil)
        timer (uix/use-ref nil)
        [shown set-shown!] (uix/use-state nil)]
    ;; A new view comes every second: news stays up eight seconds, or
    ;; until there's newer news.
    (uix/use-effect
     (fn []
       (let [n (news @prev view side)]
         (reset! prev view)
         (when (seq n)
           (some-> @timer js/clearTimeout)
           (set-shown! n)
           (reset! timer (js/setTimeout #(set-shown! nil) 8000))))
       js/undefined)
     [view side])
    (uix/use-effect (fn [] #(some-> @timer js/clearTimeout)) [])
    ($ :<>
       ($ chip {:deck (:deck view) :side side})
       (when (seq shown)
         ($ :div {:class "deck-news" :role "status" :data-testid "deck-news"}
            (for [[i {:keys [text tone]}] (map-indexed vector shown)]
              ($ :p {:key i :class (name tone)} text)))))))

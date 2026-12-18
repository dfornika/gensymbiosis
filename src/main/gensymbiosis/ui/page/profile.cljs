(ns gensymbiosis.ui.page.profile
  "The card that opens when you click a robot on the canvas: a big
  portrait, its name (which you can change), its serial, parent and age,
  a few traits read from its genes, how it's doing, and its genes: which
  are on, what its weapons are, and whether a virus has broken one. The
  full Lab is a tap further."
  (:require [clojure.string :as str]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.names :as names]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.sprites :as sprites]
            [gensymbiosis.life.thoughts :as thoughts]
            [gensymbiosis.ui.lab :as lab]
            [gensymbiosis.ui.mecha :as mecha]
            [gensymbiosis.ui.names :as player-names]
            [gensymbiosis.ui.page.hooks :as hooks]
            [gensymbiosis.ui.page.battlefield :as battlefield]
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
  (let [_                    (hooks/use-atom player-names/!renamed)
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

(def role-looks
  "Each kind of gene on the strip: its colour and the word for it."
  (array-map :weapon     ["#ff5a5a" "weapon"]
             :armour     ["#9aa3b5" "armour"]
             :moving     ["#4fa8ff" "moving"]
             :sensing    ["#ffd84a" "sensing"]
             :program    ["#c48bff" "program"]
             :surface    ["#3fd6c0" "surface"]
             :immune     ["#7ee05a" "immunity"]
             :clock      ["#ff9a3c" "clock"]
             :body       ["#ff8ad8" "body"]
             :metabolism ["#a0805a" "metabolism"]))

(defn- plural [n word] (str n " " word (when (not= 1 n) "s")))

(defn weapon-line
  "What it fights with, and what a virus took away, in words."
  [{:keys [weapons lost]}]
  (let [{:keys [lasers claws]} weapons
        has   (remove nil? [(when (pos? lasers) (plural lasers "laser"))
                            (when (pos? claws) (plural claws "claw"))])
        took  (remove nil? [(when (pos? (get lost :dish 0)) (plural (:dish lost) "laser"))
                            (when (pos? (get lost :arm 0)) (plural (:arm lost) "claw"))])]
    [(if (seq has) (str "Fights with " (str/join " and " has) ".") "No weapons: it can only run.")
     (when (seq took) (str "A virus broke " (str/join " and " took) "."))]))

(defn- use-gene-card
  "Robot `id`'s gene card from the server, asked for again every couple of
  seconds while the profile is open."
  [id]
  (let [cards (hooks/use-atom battlefield/!cards)]
    (uix/use-effect
     (fn []
       (engine/ask-card! id)
       (let [t (js/setInterval #(engine/ask-card! id) 2000)]
         #(js/clearInterval t)))
     [id])
    (get cards id)))

(defui genes
  "The robot's genome as a strip of coloured genes (dim when switched
  off, hatched red where a virus wrote itself in), its weapons, and every
  gene in a list you can open."
  [{:keys [id gone]}]
  (let [c (use-gene-card id)]
    ($ :div {:class "profile-genes" :data-testid "profile-genes"}
       ($ :h3 "Genes")
       (if-not c
         ($ :p {:class "muted-light"}
            (if gone "It left before its genome could be read." "Reading its genome…"))
         (let [n      (max 1 (:length c))
               pct    #(str (* 100 (/ % n)) "%")
               roles  (distinct (map :role (:genes c)))
               broken (filter :virus (:genes c))
               [has took] (weapon-line c)]
           ($ :<>
              ($ :div {:class "gene-strip" :role "img"
                       :aria-label (str (plural (count (:genes c)) "gene") " in " (:length c) " bytes"
                                        (when (:virus c) ", with a virus written in"))}
                 (for [{:keys [at to role on]} (:genes c)]
                   ($ :span {:key at :class (when-not on "off")
                             :style {:left (pct at) :width (pct (max 1 (- to at)))
                                     :background (first (get role-looks role ["#888"]))}}))
                 (when-let [{:keys [at len]} (:virus c)]
                   ($ :span {:class "viral" :style {:left (pct at) :width (pct (max 1 len))}})))
              ($ :div {:class "gene-key"}
                 (for [r roles :let [[colour word] (get role-looks r ["#888" (name r)])]]
                   ($ :span {:key (name r)} ($ :i {:style {:background colour}}) word))
                 (when (:virus c) ($ :span ($ :i {:class "viral-key" :style {:background "#ff3c5a"}}) "virus")))
              ($ :p {:class "profile-weapons" :data-testid "profile-weapons"}
                 has
                 (when took ($ :<> " " ($ :span {:class "hit"} took))))
              (when (seq broken)
                ($ :p {:class "profile-weapons hit"}
                   (str "A virus has written itself into "
                        (if (= 1 (count broken)) "one gene" (str (count broken) " genes"))
                        ", so it no longer works.")))
              ($ :details
                 ($ :summary (str "Every gene (" (count (filter :on (:genes c))) " of " (count (:genes c)) " on)"))
                 ($ :ol {:class "gene-list"}
                    (for [{:keys [at role on makes virus]} (:genes c)]
                      ($ :li {:key at :class (cond virus "broken" (not on) "off")}
                         (str (second (get role-looks role ["" (name role)])) ": "
                              (str/join ", " makes)
                              (cond virus " (broken by a virus)" (not on) " (switched off)" :else ""))))))))))))

(def ^:private cost-looks
  "How each line of a robot's spending looks on its budget bar."
  [[:base "#8a8fb8" "living"] [:genes "#5ab4d6" "genes"] [:bytes "#4a7fb0" "genome"]
   [:expression "#9c7ad6" "enzymes"] [:cpu "#c08ad6" "thinking"] [:moving "#e0b050" "moving"]
   [:virions "#ff3c5a" "virus copies"] [:sickness "#c02848" "sickness"]])

(defn- r1 [x] (/ (js/Math.round (* 10 x)) 10))

(defn budget-words
  "A robot's energy budget (gensymbiosis.world/energy-budget) in a line of
  words: its net, and what that leads to."
  [{:keys [net starves_in_ticks can_divide_in_ticks old_age_in_ticks pays_share discount]}]
  (str (if (neg? net) "Losing " "Gaining ") (r1 (abs net)) " energy a tick"
       (cond starves_in_ticks (str ": starves in about " starves_in_ticks " ticks")
             can_divide_in_ticks (str ": can divide in about " can_divide_in_ticks " ticks")
             :else "")
       ". Old age in " old_age_in_ticks " ticks."
       (when discount (str " Pays " (js/Math.round (* 100 pays_share)) "% of its upkeep (" discount ")."))))

(defui budget
  "Where the robot's energy comes from and goes, a tick at a time: what it
  earns against what it spends, line by line."
  [{:keys [id]}]
  (let [{:keys [budget line]} (use-gene-card id)]
    ($ :<>
       (when line
         ($ :p {:class "profile-line" :data-testid "profile-line"}
            ($ :span {:class "badge"} "line") " " line))
       (when-let [{:keys [earns spends pays_share]} budget]
         (let [earn  (+ (:food earns 0) (:solving earns 0))
               paid  (for [[k colour word] cost-looks
                           :let [v (* pays_share (get spends k 0))]
                           :when (pos? v)]
                       [k colour word v])
               spend (reduce + (map last paid))
               top   (max earn spend 0.01)
               pct   #(str (* 100 (/ % top)) "%")]
           ($ :div {:class "profile-budget" :data-testid "profile-budget"}
              ($ :h3 "Energy")
              ($ :div {:class "budget-row"}
                 ($ :span {:class "budget-label"} "earns")
                 ($ :div {:class "budget-bar" :role "img" :aria-label (str "earns " (r1 earn) " a tick")}
                    ($ :span {:style {:width (pct earn) :background "#5ad68a"}}))
                 ($ :span {:class "budget-n"} (r1 earn)))
              ($ :div {:class "budget-row"}
                 ($ :span {:class "budget-label"} "spends")
                 ($ :div {:class "budget-bar" :role "img" :aria-label (str "spends " (r1 spend) " a tick")}
                    (for [[k colour word v] paid]
                      ($ :span {:key (name k) :title (str word ": " (r1 v)) :style {:width (pct v) :background colour}})))
                 ($ :span {:class "budget-n"} (r1 spend)))
              ($ :div {:class "gene-key"}
                 (for [[k colour word] paid]
                   ($ :span {:key (name k)} ($ :i {:style {:background colour}}) word)))
              ($ :p {:class "profile-weapons"} (budget-words budget))))))))

(defui pilot-line
  "Who drives this robot, if a player's agent does, and what it last
  said, signed (gensymbiosis.pilot)."
  [{:keys [id]}]
  (let [{:keys [pilot said]} (use-gene-card id)]
    ($ :<>
       (when pilot
         ($ :p {:class "profile-pilot" :data-testid "profile-pilot"}
            ($ :span {:class "badge"} "◆ driven")
            (str " by " pilot "'s agent")))
       (when said
         ($ :p {:class "profile-said" :data-testid "profile-said"}
            (str "“" (:text said) "”")
            ($ :span {:class "muted-light"} (str " (" (:by said) ")")))))))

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
                    (when (:faction o)
                      ($ :<> ($ :dt "From") ($ :dd (places/name-of (:faction o)))))
                    ($ :dt "Parent") ($ :dd (or (some-> (:parent o) str) "none known"))
                    ($ :dt "Age") ($ :dd (str (or (:age o) 0) " ticks"))
                    ($ :dt "Genome") ($ :dd (str (count (:genome o)) " bytes")))))
           ($ :div {:class "profile-mecha"}
              ($ mecha/portrait {:organism o :size 190}))
           ($ :p {:class "profile-mood"}
              (str (player-names/display-name o) " is " (get state-words st "healthy") " and "
                   (names/mood o) "."
                   (when (:gone o) " It has left the canvas.")))
           ($ pilot-line {:id eid})
           ($ thought-line {:organism o :traits (map :word traits)})
           ($ :ul {:class "profile-traits" :aria-label "Traits"}
              (for [{:keys [word why]} traits]
                ($ :li {:key word :title why}
                   ($ :b word) ($ :span {:class "muted-light"} (str ": " why)))))
           ($ budget {:id eid})
           ($ genes {:id eid :gone (:gone o)})
           (when (seq (:genome o))
             ($ :button {:class "quiet small profile-study" :data-testid "profile-study"
                         :on-click #(lab/study! o)}
                "Study in the Lab")))))))

(defui profile
  "The open profile, if any."
  []
  (let [picked (hooks/use-atom engine/!picked)]
    (uix/use-effect
     (fn []
       (let [esc (fn [^js e] (when (= "Escape" (.-key e)) (reset! engine/!picked nil)))]
         (.addEventListener js/window "keydown" esc)
         #(.removeEventListener js/window "keydown" esc)))
     [])
    (when-let [eid (:eid picked)]
      ($ card {:key eid :eid eid :on-close #(reset! engine/!picked nil)}))))

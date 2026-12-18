(ns gensymbiosis.ui.page
  "The canvas page: the server's battlefield under a drift of dust, drawn
  with Pixi, with the environments panel and a robot's profile beside
  it."
  (:require [clojure.string :as str]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.mode :as mode]
            [gensymbiosis.ui.page.battlefield :as battlefield]
            [gensymbiosis.ui.page.deck :as deck]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.flywheel :as flywheel]
            [gensymbiosis.ui.page.hooks :as hooks]
            [gensymbiosis.ui.page.profile :as profile]
            [gensymbiosis.ui.page.environments :as environments]
            [gensymbiosis.ui.page.sound :as sound]
            [gensymbiosis.ui.page.stage :as stage]
            [gensymbiosis.ui.page.strip :refer [strip-order store store-text]]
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
         authed? "● linked: you can choose the canvas"
         (or (mode/public?) (nil? message)) "● watching"
         :else "● watching: the server didn't take the token"))))

(defn- hex [c] (str "#" (.padStart (.toString c 16) 6 "0")))

(defn- side-colour [id]
  (if-let [c (get-in places/by-id [id :colour])] (hex c) "#888"))

(defui side-picker
  "Pick the faction you play for: one big button per world, with how many
  players each has, the emptiest marked. Or just watch."
  [{:keys [on-close]}]
  (let [{:keys [side sides suggest]} (hooks/use-atom engine/!side)]
    ($ :div {:class "side-picker" :role "dialog" :aria-label "Pick a side" :data-testid "side-picker"}
       ($ :h2 (if side "Change sides" "Pick a side"))
       ($ :p {:class "muted-light"}
          "You command the robots of one world. Friends can share a side.")
       ($ :div {:class "side-choices"}
          (for [{:keys [id players]} sides]
            ($ :button {:key id :class (str "quiet" (when (= id side) " here"))
                        :data-testid "pick-side" :data-env id :aria-pressed (= id side)
                        :on-click (fn [] (engine/pick-side! id) (on-close))}
               ($ :i {:aria-hidden true :style {:background (side-colour id)}})
               ($ :b (places/name-of id))
               ($ :span {:class "muted-light"}
                  (str (case players 0 "nobody yet" 1 "1 player" (str players " players"))
                       (when (and (= id suggest) (not= id side)) ", fewest"))))))
       ($ :button {:class "quiet" :data-testid "side-watch" :on-click on-close}
          (if side "Close" "Just watch for now")))))

(defui side-chip
  "Your side, in the toolbar: tap it to change. Nothing on a server where
  this page can't pick one."
  [{:keys [on-open]}]
  (let [{:keys [side can]} (hooks/use-atom engine/!side)]
    (when can
      ($ :button {:class "quiet side-chip" :data-testid "side-chip" :on-click on-open
                  :title "The world whose robots you command"}
         (if side
           ($ :<> ($ :i {:aria-hidden true :style {:background (side-colour side)}})
              (str "You: " (places/name-of side)))
           "Pick a side")))))

(defui toolbar [{:keys [envs-open? set-envs-open! open-sides!]}]
  (let [[sound? set-sound!] (uix/use-state (sound/on?))
        [pixels? set-pixels!] (uix/use-state @stage/!pixels)
        tactical?             (hooks/use-atom battlefield/!tactical)]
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
       ($ :button {:class "quiet" :aria-pressed (boolean tactical?) :data-testid "tactical"
                   :title "Draw the battle as a tactical display: each robot the outline of its mecha"
                   :on-click #(battlefield/set-tactical! (not tactical?))}
          "Tactical")
       ($ side-chip {:on-open open-sides!})
       ($ fps)
       ($ link-status))))

(defui world-count
  "How many robots of each side are on a world, as small coloured numbers,
  biggest side first (nothing when the census is hidden, as in the fog),
  and, on your own world, your side's store of energy."
  [{:keys [census energy]}]
  (let [fs (->> (:factions census) (filter (comp pos? val)) (sort-by (comp - val)))]
    (when (or (seq fs) energy)
      ($ :span {:class "world-count" :data-testid "world-count"
                :aria-label (str/join ", " (concat (for [[f n] fs] (str n " " (places/name-of f)))
                                                   (when energy [(str energy " energy in your store")])))}
         (for [[f n] fs]
           ($ :b {:key f :style {:color (hex (get-in places/by-id [f :colour] 0xbbbbbb))}} n))
         (when energy
           ($ :em {:class "world-energy" :data-testid "world-energy" :title "Your side's store: build, and charge and move gates, with it"}
              (str "⚡" energy)))))))

(defui world-switch
  "A row of buttons along the bottom of the canvas, one for each world:
  tap one to watch its battlefield. The station sits in the middle, a
  little bigger, with each planet on the side its gate opens on there,
  and each shows your side's energy. Big enough for a thumb, and it
  scrolls sideways when there are more worlds than fit."
  []
  (let [view    (hooks/use-atom engine/!environments)
        _       (hooks/use-atom engine/!looking)
        mine    (:side (hooks/use-atom engine/!side))
        shown   (engine/shown-env)
        by-id   (into {} (map (juxt :id identity)) (:envs view))
        ids     (strip-order (map :id (:envs view)))
        nav     (uix/use-ref nil)
        many?   (< 1 (count ids))]
    ;; The station is in the middle: on a narrow screen, start scrolled there.
    (uix/use-effect
     (fn []
       (when-let [n @nav]
         (set! (.-scrollLeft n) (/ (- (.-scrollWidth n) (.-clientWidth n)) 2)))
       js/undefined)
     [many?])
    (when many?
      ($ :nav {:class "world-switch" :aria-label "Watch a world" :ref nav}
         (for [id ids
               :let [here? (= id shown)
                     colour (get-in places/by-id [id :colour])
                     env    (by-id id)
                     ;; Your store, on your own world's button.
                     energy (when (= id mine)
                              (store-text (store (:envs view) mine) (get-in view [:store :cap])))]]
           ($ :button {:key id :class (str "quiet" (when here? " here") (when (= id mine) " mine")
                                           (when (= :station (get-in places/by-id [id :backdrop])) " station"))
                       :aria-pressed here?
                       :data-testid "look-at" :data-env id
                       :title (str "Watch " (places/name-of id)
                                   (when (= id mine) " (your side)")
                                   (when (= id (:canvas view)) " (on the canvas)"))
                       :on-click (fn []
                                   (reset! engine/!picked nil)
                                   (engine/look-at! id))}
              ($ :i {:aria-hidden true :style {:background (if colour (hex colour) "#888")}})
              (places/name-of id)
              ($ world-count {:census (:census env)
                              :energy energy})))))))

(def mode-buttons
  [[:hold "Hold" "Stay on the spot and fire at whatever comes in range"]
   [:guard "Guard" "Stay near the spot, chase off enemies, come back"]
   [:swarm "Swarm" "Go together, packed tight, fighting on the way"]
   [:hunt "Hunt" "Go after the nearest enemies anywhere"]])

(def build-buttons
  [[:turret "Turret" "Shoots enemy robots that come near"]
   [:wall "Wall" "Stops robots and lasers"]
   [:gate "Gate" "A new gate to a rival planet: pick the planet, then tap where your end goes. Its far end opens on that planet's edge, and only your side can use it. Drag either end to move it (10 energy)"]
   [:power "Charge gate" "Tap one of your gates to charge it: a gate uses up its charge (a full one lasts about 20 minutes). A gate you built is gone when it runs out, or when enemies shoot down either end; your gate to the station only closes"]
   [:remove "Remove" "Tap one of your builds to take it down"]])

(def energy-tip
  "This is your side's store. When your planet is full (40 of your robots), the robots there put what they'd have spent on young into it, a little each second, up to 250. Spinning tops it up. Building, charging gates and moving them all draw on it; your robots keep their own energy to live on.")

(def full-charge-minutes
  "How long a full gate charge lasts on a world with players
  (gensymbiosis.battle/gate-drain)."
  20)

(defn charge-left
  "How long your gates here stay open on their charge, in words: \"Marsh
  14 min, Dunes 20 min\", or nil."
  [gates]
  (when (seq gates)
    (str/join ", " (for [[to [power _ open?]] (sort-by first gates)]
                     (str (places/name-of to) " "
                          (if open? (str (max 1 (js/Math.round (* full-charge-minutes (/ power 100)))) " min") "closed"))))))

(defui build-bar
  "Building on your own world: pick a turret or a wall, then tap the
  ground; your side's store pays."
  []
  (let [{:keys [tool error ok at gate-to]} (hooks/use-atom engine/!build)
        _ (hooks/use-atom battlefield/!field)
        [tip? set-tip!] (uix/use-state false)
        envs (:envs (hooks/use-atom engine/!environments))
        energy (js/Math.round (or (store envs (:side @engine/!side)) 0))
        recent? (and at (< (- (js/Date.now) at) 4000))]
    ($ :<>
       ($ :button {:class "count quiet" :data-testid "build-energy" :aria-pressed tip?
                   :title "Your side's store of energy. Tap for how it fills."
                   :on-click #(set-tip! not)}
          (str "⚡ " energy))
       (for [[k label why] build-buttons
             :let [cost (engine/build-costs k)]]
         ($ :button {:key (name k) :class "quiet" :title why :aria-pressed (= k tool)
                     :data-testid "build-tool" :data-tool (name k)
                     :disabled (and cost (< energy cost))
                     :on-click #(swap! engine/!build assoc :tool k :error nil)}
            (if cost (str label " " cost) label)))
       (when (= :gate tool)
         (for [id (engine/rival-planets (engine/side-index))]
           ($ :button {:key id :class "quiet" :aria-pressed (= id gate-to)
                       :data-testid "gate-to" :data-to id
                       :title (str "Your new gate goes to " (places/name-of id))
                       :on-click #(swap! engine/!build assoc :gate-to id :error nil)}
              (str "→ " (places/name-of id)))))
       ($ :button {:class "quiet" :aria-label "Done building" :data-testid "build-done"
                   :on-click #(swap! engine/!build assoc :tool nil :error nil)}
          "✓")
       ($ :span {:class "muted-light hint" :data-testid "build-said"}
          (cond tip? energy-tip
                (and recent? (not ok) error) error
                (= :remove tool) "tap a build to take it down"
                (= :gate tool) (cond gate-to (str "tap where your gate to " (places/name-of gate-to) " goes")
                                     (empty? (engine/rival-planets (engine/side-index))) "you have a gate to every rival planet"
                                     :else "pick the planet it goes to")
                (= :power tool) (if-let [left (charge-left (battlefield/own-gates (engine/side-index)))]
                                  (str "tap a gate to charge it. Open for: " left)
                                  "tap one of your gates to charge it")
                tool "tap the ground to build"
                :else "pick what to build")))))

(defui squad-bar
  "Orders for your side's robots: pick some (all on screen, or a box
  drawn with a long press), then a mode, or tap the ground to send them."
  []
  (let [{:keys [side]} (hooks/use-atom engine/!side)
        picked (hooks/use-atom battlefield/!selected)
        {:keys [mode error]} (hooks/use-atom engine/!squad)
        [raiding? set-raiding!] (uix/use-state false)
        {:keys [tool]} (hooks/use-atom engine/!build)
        _ (hooks/use-atom engine/!looking)
        _ (hooks/use-atom engine/!environments)
        own? (engine/own-world?)
        spin-open? (:open? (hooks/use-atom engine/!spin))
        n (count picked)]
    (when side
      ($ :div {:class "squad-bar" :data-testid "squad-bar"}
         (cond
           (and own? tool)
           ($ build-bar)

           (zero? n)
           ($ :<>
              ($ :button {:class "quiet" :data-testid "squad-pick"
                          :title "Pick all your robots on screen"
                          :on-click #(stage/select-in-view!)}
                 "Squad")
              ($ :button {:class "quiet" :data-testid "flywheel-open"
                          :title "Spin the flywheel to top up your side's store"
                          :aria-pressed (boolean spin-open?)
                          :on-click #(swap! engine/!spin update :open? not)}
                 "Spin")
              (when own?
                ($ :button {:class "quiet" :data-testid "build-open"
                            :title "Build turrets and walls here, paid with your robots' energy"
                            :on-click #(do (reset! battlefield/!selected #{})
                                           (swap! engine/!build assoc :tool :turret :error nil))}
                   "Build"))
              ($ :span {:class "muted-light hint"} "or long-press and drag"))

           :else
           ($ :<>
              ($ :span {:class "count" :data-testid "squad-count"} (str n " picked"))
              (if raiding?
                (for [[to _] (sort-by first (battlefield/own-gates (engine/side-index)))]
                  ($ :button {:key to :class "quiet" :data-testid "raid-to" :data-to to
                              :title (str "Through your gate to " (places/name-of to) ", to hunt there")
                              :on-click #(do (engine/raid! to) (set-raiding! false))}
                     (str "→ " (places/name-of to))))
                (for [[k label why] mode-buttons]
                  ($ :button {:key (name k) :class "quiet" :title why :aria-pressed (= k mode)
                              :data-testid "squad-mode" :data-mode (name k)
                              :on-click #(engine/order! k)}
                     label)))
              (when (and (not own?) (battlefield/home-gate? (engine/side-index) side))
                ($ :button {:class "quiet" :data-testid "squad-home"
                            :title "March them back home through your gate"
                            :on-click #(engine/raid! side)}
                   "Home"))
              (when (and own? (seq (battlefield/own-gates (engine/side-index))))
                ($ :button {:class "quiet" :data-testid "squad-raid" :aria-pressed raiding?
                            :title "Send them through one of your gates to hunt on the far side"
                            :on-click #(set-raiding! not)}
                   "Raid"))
              ($ :button {:class "quiet" :title "Let them go back to doing as they please"
                          :data-testid "squad-free" :on-click #(engine/order! :free)}
                 "Let go")
              ($ :button {:class "quiet" :title "Unpick them (they keep their orders)"
                          :aria-label "Done" :on-click #(reset! battlefield/!selected #{})}
                 "✓")
              ($ :span {:class "muted-light hint"}
                 (cond raiding? "which gate?"
                       error error
                       :else "tap the ground to send them"))))))))

(defui gate-said
  "What the server said about moving one of your gates, for a few
  seconds."
  []
  (let [{:keys [kind ok error at]} (hooks/use-atom engine/!build)
        [now set-now!] (uix/use-state 0)]
    (uix/use-effect (fn [] (let [t (js/setTimeout #(set-now! (js/Date.now)) 3500)] #(js/clearTimeout t))) [at])
    (when (and (= "move" kind) at (> 3000 (- (max now (js/Date.now)) at)))
      ($ :div {:class "deck-news" :role "status" :data-testid "gate-said"}
         ($ :p {:class (if ok "good" "warn")} (if ok "Gate moved" (or error "Couldn't move that gate")))))))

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
                         (set-envs! v))
        {:keys [side can]} (hooks/use-atom engine/!side)
        spin-open? (:open? (hooks/use-atom engine/!spin))
        ;; Asked once a visit while there's no side: :open, :closed or nil.
        [sides-ui set-sides-ui!] (uix/use-state nil)
        picker? (or (= :open sides-ui) (and can (nil? side) (nil? sides-ui)))]
    ($ error-boundary
       ($ :div {:class "page"}
          ($ :div {:class "page-main"}
             ($ toolbar {:envs-open? envs-open? :set-envs-open! set-envs-open!
                         :open-sides! #(set-sides-ui! :open)})
             ($ stage/stage)
             ($ night-veil)
             ($ world-switch)
             ($ deck/deck)
             ($ gate-said)
             ($ squad-bar)
             (when (and side spin-open?)
               ($ flywheel/panel {:on-close #(swap! engine/!spin assoc :open? false)}))
             ($ profile/profile)
             (when picker? ($ side-picker {:on-close #(set-sides-ui! :closed)}))
             (when envs-open? ($ environments/panel)))))))

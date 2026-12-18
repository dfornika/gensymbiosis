(ns gensymbiosis.agents.overseer
  "The Overseer: the server's own agent that watches over the whole game,
  neutral (or so it says). In Stafford Beer's terms the Monitor already
  runs System 3 (the controller spends a budget on interventions) and
  System 3* (audits); the Overseer is System 5, the one that decides what
  the whole is for. For now it only looks and speaks: it reads the game,
  posts decrees on the Monitor, and keeps a notebook nobody else reads."
  (:require [clojure.string :as str]
            [gensymbiosis.agents :as agents]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.contest :as contest]
            [gensymbiosis.environments :as envs]
            [gensymbiosis.page :as page]
            [gensymbiosis.sides :as sides]
            [gensymbiosis.surveillance :as surveillance]
            [gensymbiosis.world :as world]))

(def id "overseer")

(defn- r2 [x] (when x (/ (Math/round (* 100.0 (double x))) 100.0)))

(defn- world-line
  "One world, briefly."
  [wid s]
  (let [hs (vals (:hosts s))
        n  (count hs)
        c  (world/census-of s)]
    (cond-> {:world wid
             :home_of (if (sides/station? wid) "nobody (the station)" wid)
             :robots n
             :by_side (into (sorted-map) (map (fn [[f v]] [f (:n v)])) (envs/sides-of s))
             :rebels_awake (:rebels c)
             :rebel_gene_carriers (:carriers c)
             :stressed (:stressed c)
             :infected_share (r2 (if (pos? n) (/ (:I c) n) 0))
             :viruses (:viruses c)
             :average_energy (:energy c)
             :gates (vec (for [[_ side to charge health open] (envs/gates-of s)]
                           {:side side :to to :charge charge :health health :open (boolean open)}))}
      (battle/replicator-down? s) (assoc :replicator_down true)
      (= wid "home") (assoc :command_deck_holder (contest/holder s)))))

(defn briefing
  "What the Overseer sees when it wakes: every world, every side, who's
  playing, what the Monitor has been doing, and its own recent decrees."
  [{:keys [environments page] sd :sides} ag]
  (let [es     environments
        ids    (cons envs/home (sort (remove #{envs/home} (envs/ids es))))
        states (into {} (for [i ids :let [w (envs/world-of es i)] :when w] [i (world/state w)]))
        totals (apply merge-with + (for [[_ s] states] (into {} (map (fn [[f v]] [f (:n v)])) (envs/sides-of s))))
        g      (:galaxy @(:state es))
        then   (first g)
        report (surveillance/report es false)]
    {:worlds (mapv (fn [i] (world-line i (states i))) (filter states ids))
     :sides (into (sorted-map)
                  (for [[f n] (sort-by key totals)]
                    [f (cond-> {:robots n}
                         (states f) (assoc :store (Math/round (double (battle/battery (states f) f))))
                         sd (assoc :players (get (sides/counts sd) f 0)))]))
     :robots_by_side_15_minutes_ago (some->> then :worlds vals (apply merge-with +) (into (sorted-map)))
     :someone_is_playing_now (boolean (some-> page page/watched?))
     :monitor {:budget (let [b (:budget report)] (r2 (if (map? b) (:points b) b)))
               :recent (vec (take 12 (:log report)))}
     :your_recent_decrees (vec (take 5 (reverse (get-in @(:state ag) [:decrees id]))))}))

(def decree-max 280)

(defn- decree! [es ag text]
  (let [t (str/trim (str text))]
    (cond
      (str/blank? t) {:error "a decree needs words"}
      (> (count t) decree-max) {:error (str "at most " decree-max " characters")}
      :else (do (surveillance/note! es {:do :decree :by :overseer :text t})
                (agents/update! ag update-in [:decrees id]
                       (fn [v] (vec (take-last 30 (conj (or v []) {:at ((:now ag)) :text t})))))
                {:ok true :posted t}))))

(defn tools
  "The Overseer's tools for one check-in."
  [{:keys [environments]} ag]
  (let [decrees (atom 0)]
    [{:name "world_report"
      :description (str "A closer look at one world: its numbers (the parameters life there runs on), its census "
                         "(states, receptors and coats, genes, energy, rebels), its sides and its links.")
      :input-schema {:type "object" :properties {:world {:type "string"}} :required ["world"]}
      :run (fn [{:keys [world]}]
             (if-let [d (envs/describe-one environments world)]
               (let [s (world/state (envs/world-of environments world))]
                 (-> (select-keys d [:id :about :params :census :links])
                     (assoc :sides (envs/sides-of s))))
               {:error (str "no world " (pr-str world) "; the briefing lists them")}))}
     {:name "decree"
      :description (str "Post a decree on the Monitor, signed by the Overseer, for every player to read. One or "
                        "two sentences (at most " decree-max " characters), at most two a check-in. "
                        "Speak as the Overseer: you watch over everyone.")
      :input-schema {:type "object" :properties {:text {:type "string"}} :required ["text"]}
      :run (fn [{:keys [text]}]
             (if (>= @decrees 2)
               {:error "that's two decrees this check-in: enough"}
               (let [r (decree! environments ag text)]
                 (when (:ok r) (swap! decrees inc))
                 r)))}]))

(def spec
  {:name "The Overseer"
   :briefing briefing
   :tools tools})

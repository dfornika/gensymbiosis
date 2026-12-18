(ns gensymbiosis.pilot
  "Pilots: an AI agent acting for a signed-in player drives a few of that
  player's own side's robots, through MCP tools on the public server
  (gensymbiosis.mcp). It can look around through a robot it drives (only
  what the player's side can see), give it orders, and write a line of
  its inner monologue, signed with the player's name. One driver per
  robot; up to `max-driven` robots per player. An order lasts until the
  next one; a pilot that says nothing for a few minutes lets go, and its
  robots go back to their own ways (gensymbiosis.battle/pilot-quiet-steps).
  Nothing here runs code.

  Each tool takes the robot's id; the robot may be on any world."
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.http.limits :as limits]
            [gensymbiosis.sides :as sides]
            [gensymbiosis.sight :as sight]
            [gensymbiosis.world :as world]))

(def max-driven "Robots one player's agents can drive at once." 6)

(def max-enemies "Enemies `pilot_look` lists, nearest first; it counts the rest." 12)

(def max-wait "The longest `pilot_wait` waits, in seconds." 20)

(def field-limit
  "How many robots one player's agents may field in a while: :robots in
  :window-ms."
  {:robots 6 :window-ms (* 5 60 1000)})

(defonce ^:private fielded (atom {}))

(def limits
  "How often one player's agents may call the pilot tools."
  {:calls 60 :window-ms 60000 :in-flight 2})

(defn limiter [] (limits/rate-limiter limits))

(def tools
  [{:name "pilot_robots"
    :description (str "Your side's robots on one world (default: your side's home world): id, name, where "
                      "(x and y from 0 to 1), health and energy, its weapons, its current order, and who "
                      "drives it. Also says which side you're on, which robots you drive now, and in lost "
                      "the ones you drove that are gone, with how and when. Each world remembers its last "
                      world/dead-size " robots to die or leave: on a busy world that's some minutes.")
    :inputSchema {:type "object"
                  :properties {:env {:type "string" :description "Which world; see `environments`."}}}
    :annotations {:readOnlyHint true}}
   {:name "pilot_inhabit"
    :description (str "Take the wheel of one of your side's robots, so you can look through it, give it "
                      "orders and speak for it. Other players see it marked as driven by you, and it gets "
                      "command plating: more armour, slow repair, and it ages at half speed while you drive. "
                      "One driver per robot; up to " max-driven " robots at a time. Give its id, or give x and "
                      "y (and env) instead to take the strongest free robot of yours near that spot. If you "
                      "say nothing for a few minutes you let go, and it goes back to its own ways.")
    :inputSchema {:type "object"
                  :properties {:id  {:type "string" :description "The robot's id, like h123."}
                               :x   {:type "number" :minimum 0 :maximum 1}
                               :y   {:type "number" :minimum 0 :maximum 1}
                               :env {:type "string" :description "Which world, with x and y (default: your side's)."}}}}
   {:name "pilot_release"
    :description "Let go of a robot you drive. Its last order goes too."
    :inputSchema {:type "object"
                  :properties {:id {:type "string"}}
                  :required ["id"]}}
   {:name "pilot_look"
    :description (str "Look through a robot you drive: its own state, what it seems to be doing now "
                      "(doing), what has happened to it since you last looked or waited (since_last_look: "
                      "hits taken and by whom (damage_taken is a share of full health, counted before its repairs), robots it destroyed, children born, gates it came through), "
                      "its side's robots near it, the enemies and enemy builds your side can see on that "
                      "world right now, your side's builds, and the gates (where they lead, power and "
                      "health, open or shut). It lists the nearest " max-enemies " enemies and counts the "
                      "rest in more_enemies. Positions run from 0 to 1 across and down the world; distances "
                      "are in the same units.")
    :inputSchema {:type "object"
                  :properties {:id {:type "string"}}
                  :required ["id"]}
    :annotations {:readOnlyHint true}}
   {:name "pilot_order"
    :description (str "Give a robot you drive an order; it keeps it until your next one. mode: hold (stay "
                      "and fire at what comes in range), guard (stay near the spot, chase off what comes "
                      "close), swarm (go to the spot with friends), hunt (go after enemies), retreat (fall back "
                      "to the spot, or where your side comes in on that world, keeping away from enemies; it "
                      "still fires at what comes in range), raid (walk to your side's own gate to the world "
                      "named in to, go through, and hunt on the far side; you keep driving it there; with to your "
                      "own planet, from another world, it marches home through your gate). x and "
                      "y: the spot (0-1; default where it is). target: an enemy robot's id to go after (from "
                      "`pilot_look`). fire: false to hold fire. to: with raid, the world to raid; "
                      "`pilot_look` lists your side's open gates (yours: true).")
    :inputSchema {:type "object"
                  :properties {:id     {:type "string"}
                               :mode   {:type "string" :enum ["hold" "guard" "swarm" "hunt" "retreat" "raid"]}
                               :to     {:type "string" :description "With raid: the world to raid, like dunes."}
                               :x      {:type "number" :minimum 0 :maximum 1}
                               :y      {:type "number" :minimum 0 :maximum 1}
                               :target {:type "string"}
                               :fire   {:type "boolean"}}
                  :required ["id"]}}
   {:name "pilot_wait"
    :description (str "Wait (up to " max-wait " seconds, default 10) until something happens to a robot you "
                      "drive: it's hit, destroys an enemy, has a child, comes through a gate, reaches the spot "
                      "of its order, or is lost. Then it returns what happened to each of them, as "
                      "since_last_look in `pilot_look` does (and clears it), with where each one is and what "
                      "it's doing. Use it instead of looking again and again.")
    :inputSchema {:type "object"
                  :properties {:seconds {:type "number" :minimum 1 :maximum max-wait}}}
    :annotations {:readOnlyHint true}}
   {:name "field_guide"
    :description (str "The rules of life and battle, with this server's live numbers: how a robot earns and "
                      "spends energy each tick, when it divides and dies of old age, what each body part does in "
                      "a fight, what being driven or fielded changes, and each world's own numbers (food band, "
                      "lifespan, upkeep). Read it before designing a robot. `pilot_look` and `organism` show any "
                      "robot's budget under these rules.")
    :inputSchema {:type "object" :properties {}}
    :annotations {:readOnlyHint true}}
   {:name "pilot_lineage"
    :description (str "How a line you founded with `pilot_field` is doing, and how evolution has changed it: "
                      "births, deaths and why, the deepest generation, who's alive where, and for each "
                      "generation alive how many still carry the founder's exact genome and which of its "
                      "proteins (parts, receptors, enzymes, programs) have been lost or gained, with the "
                      "commonest variants. Natural selection reviewing your design. Give the line's name, or "
                      "leave it out to list the lines your player has founded.")
    :inputSchema {:type "object"
                  :properties {:line {:type "string" :description "The line's name, like Lancers."}}}
    :annotations {:readOnlyHint true}}
   {:name "pilot_field"
    :description (str "Field robots of your own design on your side's planet: 1 to 3 new robots with the "
                      "genome you give (hex, or EDN assembly, as `express`, `sandbox` and `disassemble` take it), "
                      "paid with " (long battle/field-cost) " of your side's energy each (its battery first, then "
                      "its robots', as building is). They found a line with the name you give, which their "
                      "young carry on. Fielded robots come factory-calibrated: they pay a quarter of the "
                      "usual upkeep, their children a half, grandchildren three quarters, and so on, as the "
                      "calibration halves at each birth (upkeep and line_generation in the robot data), and you take the wheel of the first one if you have a hand free. Try a "
                      "design in `sandbox` first: a robot that can't feed itself starves once you let go. "
                      "Each player can field " (:robots field-limit) " robots every "
                      (quot (:window-ms field-limit) 60000) " minutes.")
    :inputSchema {:type "object"
                  :properties {:genome {:type "string" :description "Hex bytes, or EDN assembly."}
                               :n      {:type "integer" :minimum 1 :maximum 3 :description "How many (default 1)."}
                               :line   {:type "string" :description "A name for the line they found, like Lancers."}}
                  :required ["genome"]}}
   {:name "pilot_say"
    :description (str "Write a line of the robot's inner monologue (at most " battle/max-said " characters). "
                      "It shows on the robot's card for everyone, signed with your player's name.")
    :inputSchema {:type "object"
                  :properties {:id   {:type "string"}
                               :text {:type "string"}}
                  :required ["id" "text"]}}])

(def tool-names (into #{} (map :name) tools))

(def instructions
  (str " You can also drive robots for your player: `pilot_robots` lists your side's robots, `pilot_inhabit` takes "
       "the wheel of one, `pilot_look` sees through it (only what your side can see), `pilot_order` tells it where to go "
       "and what to do (retreat pulls it back out of a losing fight; raid takes it through your side's gate to fight "
       "on a rival's world, and you keep driving it there), `pilot_wait` waits until something happens to them, "
       "`field_guide` gives the rules and each world's numbers, "
       "`pilot_lineage` shows how a line you founded has fared and evolved, "
       "`pilot_field` puts robots of a genome you designed (try it in `sandbox` first) on your side's planet as "
       "a new line, "
       "and `pilot_say` writes a line of its monologue "
       "that everyone can read on its card, signed with your player's name. Speak kindly: other players read it. "
       "A robot takes its parent's side wherever it's born, so a line can carry your side onto a rival's world; "
       "but a child born on another side's world may join that side instead (a small chance for each antenna "
       "its parent has, as it picks up the local broadcasts). Once born, a robot never changes side. "
       "A robot you drive gets command plating: more armour, slow repair, half-speed ageing, and it runs lean and "
       "can't starve while you drive it, though it can still be destroyed. "
       "When one you drive dies, the tools say how, and you take the wheel of its newest "
       "living offspring if it has one. Each player gets " (:calls limits) " pilot calls a minute and "
       (:in-flight limits) " at a time, so make them one after another rather than all at once; over that, "
       "the call fails and you can try again a few seconds later. New options (like a new `pilot_order` mode) "
       "can appear while the server runs: if one is refused before it reaches the server, reconnect to get the "
       "tools afresh."))

;; ---------------------------------------------------------------------------

(defn- r3 [v] (/ (Math/round (* 1000.0 (double v))) 1000.0))

(defn- first-name
  "What other players see as the driver: the first word of the account's
  name."
  [{:keys [name]}]
  (or (some-> name str/trim (str/split #"\s+") first not-empty) "a player"))

(defn- find-robot
  "[world-id world robot] for robot `id`, on whichever world it's on."
  [es id]
  (when (string? id)
    (some (fn [env]
            (let [w (environments/world-of es env)]
              (when-let [h (some-> w world/state :hosts (get id))]
                [env w h])))
          (environments/ids es))))

(defn- robot-data [env h]
  (let [{:keys [lasers arms max-hp]} (battle/kit-of h)
        [x y] (:pos h [0.5 0.5])
        o (:order h)]
    (cond-> {:id (:id h) :name (:name h) :world env :faction (:faction h)
             :x (r3 x) :y (r3 y)
             :health (r3 (/ (max 0.0 (double (:hp h max-hp))) max-hp))
             :energy (Math/round (double (:energy h 0)))
             :lasers lasers :claws arms
             :infected (= :I (:state h))}
      o            (assoc :order (cond-> {:mode (some-> (:mode o) name)}
                                   (:to o)         (assoc :x (r3 (first (:to o))) :y (r3 (second (:to o))))
                                   (:target o)     (assoc :target (:target o))
                                   (false? (:fire o)) (assoc :fire false)))
      (:pilot h)   (assoc :driver (get-in h [:pilot :name]))
      (:line h)    (assoc :line (:line h) :line_generation (:line-gen h 0)
                          :upkeep (r3 (battle/calibrated-upkeep h)))
      (:said h)    (assoc :said (get-in h [:said :text])))))

(defn- news-data
  "A robot's news (gensymbiosis.battle/news) as it's shown, or nil when
  nothing has happened."
  [h news]
  (when (seq news)
    (let [{:keys [max-hp]} (battle/kit-of h)
          {:keys [hits damage hit-by kills births arrived turned-back]} news]
      (cond-> {}
        hits    (assoc :hits hits :damage_taken (r3 (/ (double (or damage 0)) max-hp))
                       :hit_by (vec (sort hit-by)))
        kills   (assoc :destroyed kills)
        births  (assoc :children births)
        arrived (assoc :came_through_gate (str "from " (:from arrived) " to " (:world arrived)))
        turned-back (assoc :turned_back (str "at the gate to " (:world turned-back) ": " (:why turned-back)))))))

(declare dist)

(defn- doing
  "What robot `h` in world state `s` seems to be doing, in a few words,
  for its pilot. `foes` are the enemies it can see, nearest first."
  [s h foes]
  (let [p (:pos h)
        o (:order h)
        foe (first foes)
        fd  (when foe (dist p (:pos foe)))
        {:keys [range]} (battle/kit-of h)]
    (cond
      (:exit h)
      (str (cond (:raid h) "raiding: marching" (:march h) "marching" :else "walking") " to its side's gate to " (:exit h) ", "
           (r3 (dist p (battle/end-spot s (:exit h) (:faction h)))) " away")
      (and foe (< fd (* 1.5 range)) (not (false? (:fire o))) (not= :retreat (:mode o)))
      (str "fighting " (:name foe) " (" (:id foe) "), " (r3 fd) " away")
      (and (= :retreat (:mode o)) foe (< fd 0.3))
      (str "falling back from " (:name foe) " (" (:id foe) "), " (r3 fd) " away")
      (= :hunt (:mode o)) (if-let [t (:target o)] (str "hunting " t) "hunting: no enemy in sight")
      (and o (:to o) (< (dist p (:to o)) 0.04))
      (str "at the spot of its " (name (:mode o)) " order")
      (and o (:to o))
      (str "on its way to the spot of its " (name (:mode o)) " order, " (r3 (dist p (:to o))) " away")
      o (str "following its " (name (:mode o)) " order")
      :else "left to its own ways")))

(defn- far-end-open?
  "Is side `side`'s end of the gate from world `from` open on world `to`?
  Its far end can be shot shut while the near end looks fine. True when
  `to` isn't a world here (nothing to say)."
  [es from to side]
  (if-let [dst (environments/world-of es (str to))]
    (battle/end-open? (world/state dst) from side)
    true))

(defn- driven-by [es sub]
  (for [env (environments/ids es)
        :let [w (environments/world-of es env)]
        h (vals (:hosts (world/state w)))
        :when (= sub (get-in h [:pilot :sub]))]
    [env h]))

(defn- dist [[x1 y1] [x2 y2]] (Math/hypot (- x2 x1) (- y2 y1)))

(declare gone)

(defn- lost
  "Robots player `sub` drove that are gone now, newest first, with what
  became of them."
  [es sub]
  (->> (environments/ids es)
       (mapcat #(get-in (world/state (environments/world-of es %)) [:lost sub]))
       (map :id) distinct
       (remove #(find-robot es %))
       (keep #(gone es %))
       (sort-by :seconds_ago)
       (take 12)
       vec))

(defn- seconds-since [w ticks]
  (Math/round (/ (* (double ticks) (:tick-ms (world/params w) 500)) 1000.0)))

(defn- gone
  "What became of robot `id`, which is on no world now, from the worlds'
  records of the dead: {:id :name :world :cause :seconds_ago}, or nil. A
  robot that left one world and died on the next is told by its death."
  [es id]
  (let [notes (for [env (environments/ids es)
                    :let [w (environments/world-of es env) s (world/state w)
                          d (get-in s [:dead id])]
                    :when d]
                {:id id :name (:name d) :world env :cause (:cause d)
                 :seconds_ago (seconds-since w (- (:tick s 0) (:died d 0)))})]
    (or (first (remove #(str/starts-with? (str (:cause %)) "left for") notes))
        (first notes))))

(defn- no-record
  "What `gone` says of a robot no world remembers."
  [id]
  {:id id :cause nil
   :reason (str "no record: each world remembers only its last " world/dead-size " robots to die or "
                "leave, so it may have gone a while ago, or the id may be mistyped")})

(defn- gone-line [{:keys [id name world cause seconds_ago]}]
  (str (or name id) " (" id ") is gone: " cause " on " world ", about " seconds_ago " seconds ago."))

(defn- drove? [es sub id]
  (some (fn [env] (some #(= id (:id %)) (get-in (world/state (environments/world-of es env)) [:lost sub])))
        (environments/ids es)))

(defn- heir
  "The newest living offspring of robot `id` (children first, then
  grandchildren, and so on) on `side`, that nobody else drives: [env host],
  or nil."
  [es side sub id]
  (let [alive (for [env (environments/ids es)
                    h (vals (:hosts (world/state (environments/world-of es env))))
                    :when (and (:pos h) (= side (:faction h)))]
                [env h])
        kids  (group-by (comp :parent second) alive)]
    (loop [ids #{id} depth 0]
      (when (and (seq ids) (< depth 8))
        (let [gen  (mapcat kids ids)
              free (filter (fn [[_ h]] (or (nil? (:pilot h)) (= sub (get-in h [:pilot :sub])))) gen)]
          (if (seq free)
            (apply min-key (comp #(:age % 0) second) free)
            (recur (set (map (comp :id second) gen)) (inc depth))))))))

(def ^:private why-not
  {"robot" "there's no robot with that id"
   "side"  "that robot isn't on your side"
   "taken" "someone else is driving that robot"
   "pilot" "you aren't driving that robot; `pilot_inhabit` it first"})

(defn- fail [msg] {:data {:error msg} :error? true})

(def near-radius "How far from the spot `pilot_inhabit` looks for a robot." 0.2)

(defn- strongest-near
  "The id of the strongest robot on `side` within `near-radius` of [x y]
  on world `env` that nobody else drives, or nil."
  [es side sub env x y]
  (when-let [w (environments/world-of es env)]
    (some->> (vals (:hosts (world/state w)))
             (filter #(and (:pos %) (= side (:faction %))
                           (or (nil? (:pilot %)) (= sub (get-in % [:pilot :sub])))
                           (< (dist [x y] (:pos %)) near-radius)))
             seq
             (apply max-key (fn [h] (let [{:keys [lasers arms max-hp]} (battle/kit-of h)]
                                      (+ (double (:hp h max-hp)) (* 12 lasers) (* 8 arms)))))
             :id)))

(declare call-one*)

(def ^:private per-robot #{"pilot_inhabit" "pilot_release" "pilot_look" "pilot_order" "pilot_say"})

(declare wait-for-news)

(defn- call*
  "A pilot tool, with what became of a robot that's gone: its death note,
  and for a robot the player drove, the wheel passes to its newest living
  offspring and the tool runs on that one instead."
  [{:keys [environments] :as ctx} player side tool args]
  (let [es environments
        id (:id args)]
    (if-not (and (per-robot tool) (string? id) (nil? (find-robot es id)))
      (call-one* ctx player side tool args)
      (let [note (gone es id)
            line (if note (gone-line note) (why-not "robot"))
            sub  (:sub player)]
        (cond
          (= tool "pilot_release") {:data {:ok true :note line}}
          (and note (not= tool "pilot_inhabit") (drove? es sub id))
          (if-let [[env h] (heir es side sub id)]
            (let [w   (environments/world-of es env)
                  why (when-not (= sub (get-in h [:pilot :sub])) (world/inhabit! w (:id h) side player))]
              (if why
                (fail (str line " Its offspring " (:name h) " (" (:id h) ") couldn't take you: " (why-not why why)))
                (update (call-one* ctx player side tool (assoc args :id (:id h))) :data assoc
                        :note (str line " You now drive its offspring " (:name h) " (" (:id h) ") on " env
                                   ", which is newest of its living line.")
                        :now_driving (:id h))))
            {:data {:error (str line " None of its line is alive on your side.") :gone note} :error? true})
          :else {:data {:error line :gone (or note (no-record id))} :error? true})))))

(defn- proteins-of [h] (set (map pr-str (:proteins h))))

(defn- shares
  "How common each of `ks` is among `sets` (proteins each robot makes):
  [[k share] ...], commonest first, those at least `least` common and at
  most `most` of them."
  [sets ks least most]
  (let [n (max 1 (count sets))]
    (->> (for [k ks :let [c (count (filter #(contains? % k) sets))] :when (pos? c)]
           [k (/ (Math/round (* 100.0 (/ c n))) 100.0)])
         (filter #(>= (second %) least))
         (sort-by (comp - second))
         (take most)
         (into (array-map)))))

(defn- headline
  "In words, what selection has done to the design by the latest
  generation with a few robots alive."
  [gens]
  (when-let [{:keys [generation lost gained alive]} (last (filter #(>= (:alive %) 3) gens))]
    (let [pc   #(str (Math/round (* 100.0 %)) "%")
          gone (filter #(>= (val %) 0.5) lost)
          new  (filter #(>= (val %) 0.5) gained)]
      (str "Generation " generation " (" alive " alive): "
           (if (seq gone)
             (str (str/join ", " (map (fn [[k v]] (str k " lost by " (pc v))) gone)))
             "the founder's design is mostly intact")
           (when (seq new)
             (str "; most have gained " (str/join ", " (map (fn [[k v]] (str k " (" (pc v) ")")) new))))
           "."))))

(defn lineage
  "Line `line` across every world in `es`: what was fielded and born, how
  its robots died, who's alive where, and how their genomes have drifted
  from the founder's, generation by generation."
  [es line]
  (let [recs    (keep (fn [e] (some-> (world/line-record (environments/world-of es e) line) (assoc :world e)))
                      (environments/ids es))
        founder (some :founder recs)
        fprots  (set (map pr-str (some :founder-proteins recs)))
        living  (mapcat (fn [r] (map #(assoc % :world (:world r)) (:living r))) recs)
        same?   #(= founder (vec (:genome %)))
        diff    (fn [hs]
                  (let [sets (map proteins-of hs)]
                    {:lost   (shares (map #(set/difference fprots %) sets) fprots 0 99)
                     ;; Only what's caught on: one-off mutations are noise.
                     :gained (shares (map #(set/difference % fprots) sets) (reduce set/union #{} sets) 0.2 8)}))
        gens    (vec (for [[g hs] (sort-by key (group-by #(:line-gen % 0) living))]
                       (merge {:generation g :alive (count hs)
                               :upkeep_share (/ (Math/round (* 100.0 (battle/calibrated-upkeep {:line-gen g}))) 100.0)
                               :mean_energy (/ (Math/round (* 10.0 (/ (reduce + (map :energy hs)) (count hs)))) 10.0)
                               :mean_length (Math/round (double (/ (reduce + (map #(count (:genome %)) hs)) (count hs))))
                               :founders_genome (count (filter same? hs))}
                              (when founder (diff hs)))))]
    (when (seq recs)
      {:line line
       :fielded (reduce + (keep :fielded recs))
       :births (reduce + (keep :births recs))
       :deaths (apply merge-with + (keep :deaths recs))
       :deepest_generation (reduce max 0 (concat (keep :deepest recs) (map #(:line-gen % 0) living)))
       :alive (count living)
       :alive_by_world (frequencies (map :world living))
       :founder (when founder {:length (count founder) :proteins (sort fprots)})
       :headline (when founder (headline gens))
       :generations gens
       :variants (when founder
                   (vec (for [[_ hs] (take 3 (sort-by (comp - count val) (group-by (comp vec :genome) (remove same? living))))
                              :let [ps (proteins-of (first hs))]]
                          {:alive (count hs)
                           :generations (vec (sort (distinct (map #(:line-gen % 0) hs))))
                           :lost (vec (sort (set/difference fprots ps)))
                           :gained (vec (sort (set/difference ps fprots)))
                           :example (:id (first hs))})))
       :members (vec (for [h (take 12 (sort-by (juxt #(:line-gen % 0) :id) living))]
                       (cond-> {:id (:id h) :name (:name h) :world (:world h) :generation (:line-gen h 0)
                                :energy (Math/round (double (:energy h)))}
                         (:pilot h) (assoc :driver (get-in h [:pilot :name])))))})))

(defn- lines-of
  "The names of the lines player `player` founded, in any world of `es`."
  [es player]
  (let [mark (str " (" (:name player) ")")]
    (sort (distinct (for [e (environments/ids es)
                          l (keys (:lines (world/state (environments/world-of es e))))
                          :when (str/ends-with? l mark)]
                      l)))))

(defn field-guide
  "The rules a robot lives and fights by, with the live numbers of every
  world in `es`."
  [es]
  {:time "A tick is half a second; a battle step is a tenth of a second."
   :energy {:earning (str "Each tick a robot takes a batch of numbers (batch, usually 8) and runs them through its "
                          "enzymes in order. Each number that comes out inside the world's food band [food_low, "
                          "food_high) is worth food_value energy, times 1 + receptor_bonus for each receptor (up "
                          "to two). A rest motor skips eating. Robots of the rebel side eat three quarters.")
            :spending (str "Each tick it pays upkeep: metabolism (half when resting), plus gene_cost per protein, "
                           "byte_cost per byte of genome, step_cost per enzyme step, cpu_cost per CPU step, "
                           "move_cost if it moved, virion_cost per virus copy it sheds while infected, and "
                           "infected_cost each tick a virus is in it (unless it tolerates it). Every "
                           "body part is a protein, so every part costs upkeep forever.")
            :limits "A robot holds at most max_energy, and starves at 0."
            :dividing (str "At divide_at energy (or the threshold its reproduce gene sets) it splits: the child is "
                           "born beside it, on the same world, of the same side, with half the energy and a copy "
                           "of the genome with about `mutation` random changes (sometimes mixed with another "
                           "robot's genome).")
            :ageing "A robot dies of old age at max_age ticks."}
   :battle {:hit_points "20, plus 15 per tank."
            :parts {:dish "a laser: 5 damage a shot per dish, about once a second, at the nearest enemy in range"
                    :antenna "laser range 35% longer (range 0.16 of the world, 0.216 with one)"
                    :arm "a claw: 1.2 damage a step per arm to an enemy within reach (0.035)"
                    :panel "armour: a quarter less damage each, at most 60%"
                    :tank "15 more hit points"
                    :wheel "speed x1.5" :legs "speed x1.3" :tread "speed x1.15"}
            :sides "Robots fight robots of other sides. A robot takes its parent's side wherever it's born."}
   :pilots {:driven (str "A robot your agent drives gets command plating: " (long (* 100 battle/plating))
                         "% more armour (to at most " (long (* 100 battle/plated-armour)) "%), mends "
                         battle/plated-mend " hit points a step, ages at half speed, pays "
                         battle/pilot-thrift " of its upkeep, and can't fall below " battle/pilot-floor " energy.")
            :fielded (str "`pilot_field` makes robots of your design for " (long battle/field-cost)
                          " of your side's energy each. They found a line and come factory-calibrated: a founder "
                          "pays a quarter of its upkeep, and each birth down the line halves the calibration "
                          "(children a half, grandchildren three quarters...).")
            :limits (str "Up to " max-driven " robots driven at once; " (:robots field-limit) " fielded every "
                         (quot (:window-ms field-limit) 60000) " minutes.")}
   :worlds (into {}
                 (for [e (environments/ids es)
                       :let [p (world/params (environments/world-of es e))]]
                   [e (into {} (for [k [:batch :food-low :food-high :food-value :receptor-bonus :metabolism
                                        :gene-cost :byte-cost :step-cost :cpu-cost :move-cost :virion-cost :infected-cost
                                        :divide-at :max-energy :max-age :mutation :max-hosts]
                                     :when (contains? p k)]
                                 [(keyword (str/replace (name k) "-" "_")) (get p k)]))]))})

(defn- call-one* [{:keys [environments sides]} player side tool args]
  (let [es environments
        id (:id args)]
    (case tool
      "pilot_robots"
      (let [env (or (:env args) side)
            w   (environments/world-of es (str env))]
        (if-not w
          (fail (str "no world " (pr-str env)))
          (let [mine (->> (vals (:hosts (world/state w)))
                          (filter #(and (= side (:faction %)) (:pos %)))
                          (sort-by :id)
                          (take 60))]
            {:data {:side side :world env
                    :driving (mapv (fn [[e h]] {:id (:id h) :world e}) (driven-by es (:sub player)))
                    :robots (mapv #(robot-data env %) mine)
                    :lost (lost es (:sub player))}})))

      "pilot_inhabit"
      (let [{:keys [x y]} args
            spot? (and (nil? id) (some? x))
            near  (when (and spot? (number? x) (number? y) (<= 0 x 1) (<= 0 y 1))
                    (strongest-near es side (:sub player) (str (or (:env args) side)) (double x) (double y)))
            id    (or id near)
            [env w h] (find-robot es id)
            n (count (driven-by es (:sub player)))]
        (cond
          (and (nil? id) (not spot?)) (fail "give a robot's id, or x and y for the strongest of yours near there")
          (and spot? (nil? near) (not (and (number? x) (number? y) (<= 0 x 1) (<= 0 y 1))))
          (fail "x and y go together, each from 0 to 1")
          (and spot? (nil? near))
          (fail (str "none of your side's free robots is within " near-radius " of that spot on "
                     (or (:env args) side) "; see `pilot_robots`"))
          (nil? h) (fail (why-not "robot"))
          (and (>= n max-driven) (not= (:sub player) (get-in h [:pilot :sub])))
          (fail (str "you already drive " max-driven " robots; `pilot_release` one first"))
          :else (if-let [why (world/inhabit! w id side player)]
                  (fail (if (= why "side")
                          (str (why-not why) ": " (:name h) " is " (:faction h) "'s, on " env)
                          (why-not why why)))
                  {:data {:ok true :robot (robot-data env (get-in (world/state w) [:hosts id]))}})))

      "pilot_release"
      (if-let [[_ w _] (find-robot es id)]
        (do (world/let-go! w id (:sub player)) {:data {:ok true}})
        (fail (why-not "robot")))

      "pilot_look"
      (let [[env w h] (find-robot es id)]
        (cond
          (nil? h) (fail (why-not "robot"))
          (not= (:sub player) (get-in h [:pilot :sub])) (fail (why-not "pilot"))
          :else
          (let [_     (world/touch-pilot! w id (:sub player))
                news  (world/take-news! w id (:sub player))
                s     (world/state w)
                ;; Fog only on rival planets, as on the page.
                sees? (if (or (= side (:faction s "home")) (sides/station? (:faction s "home")))
                        (constantly true)
                        (sight/in-sight s side))
                p     (:pos h)
                near  (fn [xs] (->> xs (sort-by #(dist p (:pos %))) (take 30)))
                foes  (sort-by #(dist p (:pos %)) (filter #(and (not= side (:faction %)) (sees? (:pos %)))
                                                          (filter :pos (vals (:hosts s)))))
                hs    (filter :pos (vals (:hosts s)))
                gates (for [b (vals (:builds s)) :when (= :gate (:kind b))]
                        (cond-> {:to (:to b) :side (:faction b) :x (r3 (first (:pos b))) :y (r3 (second (:pos b)))
                                 :health (Math/round (* 100.0 (/ (max 0.0 (:hp b 0)) (:hp (battle/build-kinds :gate)))))
                                 :open (battle/end-open? s (:to b) (:faction b))
                                 :yours (= side (:faction b))}
                          (not (:far b)) (assoc :power (Math/round (* 100.0 (/ (:power b 0) (:full battle/gate-power)))))
                          ;; Your own gate: whether you can come out of it on the far side.
                          (= side (:faction b)) (assoc :far_end_open (far-end-open? es env (:to b) side))))
                build (fn [b] {:id (:id b) :kind (name (:kind b)) :faction (:faction b)
                               :x (r3 (first (:pos b))) :y (r3 (second (:pos b)))
                               :distance (r3 (dist p (:pos b)))})
                bs    (remove #(= :gate (:kind %)) (vals (:builds s)))]
            {:data {:world env :frame (:frame s 0)
                    :robot (robot-data env h)
                    :budget (world/energy-budget (:params s) h)
                    :doing (doing s h foes)
                    :since_last_look (or (news-data h news) "nothing new")
                    :friends (mapv #(assoc (robot-data env %) :distance (r3 (dist p (:pos %))))
                                   (near (filter #(and (= side (:faction %)) (not= id (:id %))
                                                       (< (dist p (:pos %)) 0.3))
                                                 hs)))
                    :enemies (mapv #(-> (robot-data env %)
                                        (select-keys [:id :name :faction :x :y :health :lasers :claws :driver])
                                        (assoc :distance (r3 (dist p (:pos %)))))
                                   (take max-enemies foes))
                    :more_enemies (max 0 (- (count foes) max-enemies))
                    :builds (mapv build (near (filter #(or (= side (:faction %)) (sees? (:pos %))) bs)))
                    :gates (vec gates)}})))

      "pilot_order"
      (let [[_ w h] (find-robot es id)
            mode (some-> (:mode args) str keyword)
            {:keys [x y target fire]} args]
        (cond
          (nil? h) (fail (why-not "robot"))
          (and mode (not (or (= mode :raid) (battle/modes mode))))
          (fail (str "no mode " (pr-str (:mode args)) "; use hold, guard, swarm, hunt, retreat or raid"))
          (and (some? x) (not (and (number? x) (number? y) (<= 0 x 1) (<= 0 y 1))))
          (fail "x and y go together, each from 0 to 1")
          (and (some? target) (not (string? target))) (fail "target is a robot's id")
          (and (some? fire) (not (boolean? fire))) (fail "fire is true or false")
          (= mode :raid)
          (let [to (:to args)]
            (cond
              (not= (:sub player) (get-in h [:pilot :sub])) (fail (why-not "pilot"))
              (not (string? to)) (fail "raid needs to: the world to raid, like dunes")
              (not (far-end-open? es (first (find-robot es id)) to side))
              (fail (str "your side's end of the gate on " to " is shut (shot down): robots sent now would be "
                         "turned back. It opens again about a minute after it falls, at half health."))
              :else
              (let [{:keys [n]} (world/raid! w [id] side to)]
                (world/touch-pilot! w id (:sub player))
                (if (pos? n)
                  {:data {:ok true
                          :note (if (= (str to) (str side))
                                  (str (:name h) " is marching home through your side's gate; you keep driving "
                                       "it. `pilot_wait` tells you when it comes out.")
                                  (str (:name h) " is off to your side's gate to " to "; it goes through and "
                                       "hunts there, and you keep driving it. `pilot_wait` tells you when it "
                                       "comes out."))
                          :robot (robot-data (first (find-robot es id)) (get-in (world/state w) [:hosts id]))}}
                  (fail (str "your side has no open gate to " to " on " (first (find-robot es id))
                             "; `pilot_look` lists the gates (yours: true is your side's own)"))))))
          :else (if-let [why (world/pilot-order! w id (:sub player)
                                                 {:mode mode :to (when (number? x) [(double x) (double y)])
                                                  :target target :fire fire})]
                  (fail (why-not why why))
                  {:data {:ok true :robot (robot-data (first (find-robot es id))
                                                      (get-in (world/state w) [:hosts id]))}})))

      "pilot_wait"
      (let [secs (:seconds args)]
        (if (and (some? secs) (not (and (number? secs) (<= 1 secs max-wait))))
          (fail (str "seconds is from 1 to " max-wait))
          {:data (wait-for-news es (:sub player) side (double (or secs 10)))}))

      "field_guide"
      {:data (field-guide es)}

      "pilot_lineage"
      (let [mine  (lines-of es player)
            given (some-> (:line args) str str/trim not-empty)
            line  (when given
                    (or (some #{given} mine)
                        (some #(when (str/starts-with? % (str given " (")) %) mine)
                        given))]
        (cond
          line (if-let [d (lineage es line)]
                 {:data d}
                 (fail (str "there's no line " (pr-str line) " here"
                            (when (seq mine) (str "; yours are " (str/join ", " mine))))))
          (empty? mine) {:data {:lines [] :note "You haven't founded a line yet: design a robot and `pilot_field` it."}}
          :else {:data {:lines (vec (for [l mine :let [d (lineage es l)]]
                                      (select-keys d [:line :alive :fielded :births :deepest_generation :alive_by_world])))}}))

      "pilot_field"
      (let [{:keys [genome n line]} args
            n     (or n 1)
            now   (System/currentTimeMillis)
            sub   (:sub player)
            {:keys [robots window-ms]} field-limit
            recent (filter #(> % (- now window-ms)) (get @fielded sub))
            line  (if (and (string? line) (not (str/blank? line)))
                    (let [t (str/trim (str/replace line #"\s+" " "))] (subs t 0 (min 24 (count t))))
                    (str (:name player) "'s line"))
            line  (str line " (" (:name player) ")")
            w     (environments/world-of es side)]
        (cond
          (not (string? genome)) (fail "genome is hex bytes or EDN assembly, as text")
          (not (and (integer? n) (<= 1 n 3))) (fail "n is 1, 2 or 3")
          (nil? w) (fail (str "your side's planet, " side ", isn't here"))
          (> (+ (count recent) n) robots)
          (fail (str "you've fielded " (count recent) " robots in the last " (quot window-ms 60000)
                     " minutes; each player can field " robots " in that time"))
          :else
          (let [{:keys [ids error]} (world/field! w side genome n line)]
            (if error
              (fail (case error
                      "world" (str "you can only field robots on your side's own planet, " side)
                      "energy" (str "your side can't afford " n " (" (long (* n battle/field-cost))
                                    " energy): its battery and its robots' energy are too low")
                      error))
              (do (swap! fielded update sub #(into (vec (filter (fn [t] (> t (- now window-ms))) %))
                                                   (repeat n now)))
                  (let [take? (< (count (driven-by es sub)) max-driven)
                        why   (when take? (world/inhabit! w (first ids) side player))
                        s     (world/state w)]
                    {:data (cond-> {:ok true :world side :line line
                                    :robots (mapv #(robot-data side (get-in s [:hosts %])) ids)}
                             (and take? (nil? why)) (assoc :now_driving (first ids)
                                                           :note (str "You drive " (get-in s [:hosts (first ids) :name])
                                                                      ", the first of the " line " line."))
                             (not take?) (assoc :note (str "You already drive " max-driven
                                                           " robots, so these are left to their own ways.")))}))))))

      "pilot_say"
      (let [[_ w h] (find-robot es id)]
        (cond
          (nil? h) (fail (why-not "robot"))
          (not (string? (:text args))) (fail "text is a string")
          (str/blank? (:text args)) (fail "say something")
          :else (if-let [why (world/say! w id (:sub player) (:text args))]
                  (fail (why-not why why))
                  {:data {:ok true :said (get-in (world/state w) [:hosts id :said :text])}}))))))

(defn- at-spot?
  "Has robot `h` reached the spot of its order? Never for a hunt, which
  goes where the enemies are."
  [h]
  (let [to (when-not (= :hunt (get-in h [:order :mode])) (get-in h [:order :to]))]
    (boolean (and to (:pos h) (< (dist (:pos h) to) 0.04)))))

(defn- report
  "Where driven robot `h` on world `env` is and what it's doing, with its
  news (taken, so it's cleared)."
  [es sub side env h]
  (let [w    (environments/world-of es env)
        news (world/take-news! w (:id h) sub)
        s    (world/state w)
        h    (get-in s [:hosts (:id h)] h)
        sees? (if (or (= side (:faction s "home")) (sides/station? (:faction s "home")))
                (constantly true)
                (sight/in-sight s side))
        foes (->> (vals (:hosts s))
                  (filter #(and (:pos %) (not= side (:faction %)) (sees? (:pos %))))
                  (sort-by #(dist (:pos h) (:pos %))))]
    (cond-> (assoc (robot-data env h) :doing (doing s h foes))
      (seq news) (assoc :news (news-data h news)))))

(defn- in-transit
  "Robots player `sub` drives that are going through a gate right now
  (between worlds for a moment): [[from robot] ...]."
  [es sub]
  (for [env (environments/ids es)
        h (:departures (world/state (environments/world-of es env)))
        :when (= sub (get-in h [:pilot :sub]))]
    [env h]))

(def gather-ms
  "Once something happens, how long `pilot_wait` keeps gathering before it
  answers, so a fight comes back as one report rather than a shot at a
  time."
  1000)

(defn wait-for-news
  "Wait up to `secs` seconds until something happens to one of the robots
  player `sub` drives (news, a robot gone or handed on, or one reaching
  its order's spot), checking a few times a second, then gather for
  `gather-ms` more. -> what happened."
  [es sub side secs]
  (let [start   (System/currentTimeMillis)
        until   (+ start (long (* 1000 secs)))
        first-at (volatile! nil)
        ids     (fn [] (set (map (comp :id second) (concat (driven-by es sub) (in-transit es sub)))))
        spots   (fn [] (set (keep (fn [[_ h]] (when (at-spot? h) (:id h))) (driven-by es sub))))
        before  (ids)
        there   (spots)
        lost0   (set (map :id (lost es sub)))]
    (loop []
      (let [now     (System/currentTimeMillis)
            driven  (driven-by es sub)
            moving  (in-transit es sub)
            newsy?  (some (fn [[_ h]] (seq (get-in h [:pilot :news]))) driven)
            ;; A robot going through a gate is still yours: wait for it to
            ;; come out rather than counting it gone.
            changed (not= before (set (map (comp :id second) (concat driven moving))))
            arrived (seq (remove there (spots)))
            _       (when (and (or newsy? changed arrived) (nil? @first-at)) (vreset! first-at now))
            settled (and @first-at (or (>= (- now @first-at) gather-ms) changed))]
        (if (or settled (>= now until) (empty? before))
          (let [gone (vec (remove #(lost0 (:id %)) (lost es sub)))]
            (cond-> {:waited_seconds (r3 (/ (- now start) 1000.0))
                     :what (cond (empty? before) "you aren't driving any robots"
                                 (or @first-at newsy? changed arrived) "something happened"
                                 :else "nothing happened")
                     :robots (into (mapv (fn [[env h]] (report es sub side env h)) driven)
                                   (map (fn [[env h]] {:id (:id h) :name (:name h) :world env
                                                       :doing (str "going through the gate to " (:exit h))}))
                                   moving)}
              (seq gone) (assoc :lost gone)
              arrived (assoc :reached_spot (vec arrived))))
          (do (Thread/sleep 250) (recur)))))))

(defn call
  "Run pilot tool `tool` for the player whose account is on `ctx`
  (:account, from the access token), with :environments and :sides, and
  :pilot-limiter to keep each player to `limits`. -> {:data :error?}"
  [{:keys [account sides environments pilot-limiter] :as ctx} tool args]
  (let [sub (:sub account)]
    (cond
      (nil? environments) (fail "no worlds here")
      (or (nil? sub) (nil? sides)) (fail "driving robots needs a signed-in player's access token")
      :else
      (let [side (sides/side-of sides {:sub sub})]
        (if-not side
          (fail "your player hasn't picked a side yet: they pick one on the canvas")
          (let [go #(call* ctx {:sub sub :name (first-name account)} side tool args)]
            (if-not pilot-limiter
              (go)
              (if (limits/try-acquire! pilot-limiter sub (System/currentTimeMillis))
                (try (go) (finally (limits/release! pilot-limiter sub)))
                (fail (str "too many pilot calls: each player gets " (:calls limits) " a minute and "
                           (:in-flight limits) " at a time. Wait a few seconds and try again, one call "
                           "after another rather than all at once."))))))))))

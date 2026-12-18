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
  (:require [clojure.string :as str]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.http.limits :as limits]
            [gensymbiosis.sides :as sides]
            [gensymbiosis.sight :as sight]
            [gensymbiosis.world :as world]))

(def max-driven "Robots one player's agents can drive at once." 6)

(def max-enemies "Enemies `pilot_look` lists, nearest first; it counts the rest." 12)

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
    :description (str "Look through a robot you drive: its own state, its side's robots near it, the "
                      "enemies and enemy builds your side can see on that world right now, your side's "
                      "builds, and the gates (where they lead, power and health, open or shut). It lists "
                      "the nearest " max-enemies " enemies and counts the rest in more_enemies. Positions "
                      "run from 0 to 1 across and down the world; distances are in the same units.")
    :inputSchema {:type "object"
                  :properties {:id {:type "string"}}
                  :required ["id"]}
    :annotations {:readOnlyHint true}}
   {:name "pilot_order"
    :description (str "Give a robot you drive an order; it keeps it until your next one. mode: hold (stay "
                      "and fire at what comes in range), guard (stay near the spot, chase off what comes "
                      "close), swarm (go to the spot with friends), hunt (go after enemies), retreat (fall back "
                      "to the spot, or where your side comes in on that world, keeping away from enemies; it "
                      "still fires at what comes in range). x and y: the "
                      "spot (0-1; default where it is). target: an enemy robot's id to go after (from "
                      "`pilot_look`). fire: false to hold fire.")
    :inputSchema {:type "object"
                  :properties {:id     {:type "string"}
                               :mode   {:type "string" :enum ["hold" "guard" "swarm" "hunt" "retreat"]}
                               :x      {:type "number" :minimum 0 :maximum 1}
                               :y      {:type "number" :minimum 0 :maximum 1}
                               :target {:type "string"}
                               :fire   {:type "boolean"}}
                  :required ["id"]}}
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
       "and what to do (retreat pulls it back out of a losing fight), and `pilot_say` writes a line of its monologue "
       "that everyone can read on its card, signed with your player's name. Speak kindly: other players read it. "
       "A robot takes its parent's side wherever it's born, so a line can carry your side onto a rival's world; "
       "but a child born on another side's world may join that side instead (a small chance for each antenna "
       "its parent has, as it picks up the local broadcasts). Once born, a robot never changes side. "
       "Robots are short-lived: when one you drive dies, the tools say how, and you take the wheel of its newest "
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
      (:said h)    (assoc :said (get-in h [:said :text])))))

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
                          (not (:far b)) (assoc :power (Math/round (* 100.0 (/ (:power b 0) (:full battle/gate-power)))))))
                build (fn [b] {:id (:id b) :kind (name (:kind b)) :faction (:faction b)
                               :x (r3 (first (:pos b))) :y (r3 (second (:pos b)))
                               :distance (r3 (dist p (:pos b)))})
                bs    (remove #(= :gate (:kind %)) (vals (:builds s)))]
            {:data {:world env :frame (:frame s 0)
                    :robot (robot-data env h)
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
          (and mode (not (battle/modes mode))) (fail (str "no mode " (pr-str (:mode args)) "; use hold, guard, swarm, hunt or retreat"))
          (and (some? x) (not (and (number? x) (number? y) (<= 0 x 1) (<= 0 y 1))))
          (fail "x and y go together, each from 0 to 1")
          (and (some? target) (not (string? target))) (fail "target is a robot's id")
          (and (some? fire) (not (boolean? fire))) (fail "fire is true or false")
          :else (if-let [why (world/pilot-order! w id (:sub player)
                                                 {:mode mode :to (when (number? x) [(double x) (double y)])
                                                  :target target :fire fire})]
                  (fail (why-not why why))
                  {:data {:ok true :robot (robot-data (first (find-robot es id))
                                                      (get-in (world/state w) [:hosts id]))}})))

      "pilot_say"
      (let [[_ w h] (find-robot es id)]
        (cond
          (nil? h) (fail (why-not "robot"))
          (not (string? (:text args))) (fail "text is a string")
          (str/blank? (:text args)) (fail "say something")
          :else (if-let [why (world/say! w id (:sub player) (:text args))]
                  (fail (why-not why why))
                  {:data {:ok true :said (get-in (world/state w) [:hosts id :said :text])}}))))))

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

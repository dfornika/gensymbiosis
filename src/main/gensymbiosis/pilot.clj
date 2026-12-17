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

(def limits
  "How often one player's agents may call the pilot tools."
  {:calls 60 :window-ms 60000 :in-flight 2})

(defn limiter [] (limits/rate-limiter limits))

(def tools
  [{:name "pilot_robots"
    :description (str "Your side's robots on one world (default: your side's home world): id, name, where "
                      "(x and y from 0 to 1), health and energy, its weapons, its current order, and who "
                      "drives it. Also says which side you're on and which robots you drive now.")
    :inputSchema {:type "object"
                  :properties {:env {:type "string" :description "Which world; see `environments`."}}}
    :annotations {:readOnlyHint true}}
   {:name "pilot_inhabit"
    :description (str "Take the wheel of one of your side's robots, so you can look through it, give it "
                      "orders and speak for it. Other players see it marked as driven by you. One driver "
                      "per robot; up to " max-driven " robots at a time. If you say nothing for a few "
                      "minutes you let go, and it goes back to its own ways.")
    :inputSchema {:type "object"
                  :properties {:id {:type "string" :description "The robot's id, like h123."}}
                  :required ["id"]}}
   {:name "pilot_release"
    :description "Let go of a robot you drive. Its last order goes too."
    :inputSchema {:type "object"
                  :properties {:id {:type "string"}}
                  :required ["id"]}}
   {:name "pilot_look"
    :description (str "Look through a robot you drive: its own state, its side's robots near it, the "
                      "enemies and enemy builds your side can see on that world right now, your side's "
                      "builds, and the gates (where they lead, power and health, open or shut). Positions "
                      "run from 0 to 1 across and down the world; distances are in the same units.")
    :inputSchema {:type "object"
                  :properties {:id {:type "string"}}
                  :required ["id"]}
    :annotations {:readOnlyHint true}}
   {:name "pilot_order"
    :description (str "Give a robot you drive an order; it keeps it until your next one. mode: hold (stay "
                      "and fire at what comes in range), guard (stay near the spot, chase off what comes "
                      "close), swarm (go to the spot with friends), hunt (go after enemies). x and y: the "
                      "spot (0-1; default where it is). target: an enemy robot's id to go after (from "
                      "`pilot_look`). fire: false to hold fire.")
    :inputSchema {:type "object"
                  :properties {:id     {:type "string"}
                               :mode   {:type "string" :enum ["hold" "guard" "swarm" "hunt"]}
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
       "and what to do, and `pilot_say` writes a line of its monologue that everyone can read on its card, signed "
       "with your player's name. Speak kindly: other players read it."))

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

(def ^:private why-not
  {"robot" "there's no robot with that id"
   "side"  "that robot isn't on your side"
   "taken" "someone else is driving that robot"
   "pilot" "you aren't driving that robot; `pilot_inhabit` it first"})

(defn- fail [msg] {:data {:error msg} :error? true})

(defn- call* [{:keys [environments sides]} player side tool args]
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
                    :robots (mapv #(robot-data env %) mine)}})))

      "pilot_inhabit"
      (let [[env w h] (find-robot es id)
            n (count (driven-by es (:sub player)))]
        (cond
          (nil? h) (fail (why-not "robot"))
          (and (>= n max-driven) (not= (:sub player) (get-in h [:pilot :sub])))
          (fail (str "you already drive " max-driven " robots; `pilot_release` one first"))
          :else (if-let [why (world/inhabit! w id side player)]
                  (fail (why-not why why))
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
                hs    (filter :pos (vals (:hosts s)))
                gates (for [b (vals (:builds s)) :when (= :gate (:kind b))]
                        {:to (:to b) :x (r3 (first (:pos b))) :y (r3 (second (:pos b)))
                         :power (Math/round (* 100.0 (/ (:power b 0) (:full battle/gate-power))))
                         :health (Math/round (* 100.0 (/ (:hp b 0) (:hp (battle/build-kinds :gate)))))
                         :open (battle/gate-open? s (:to b))})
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
                                   (near (filter #(and (not= side (:faction %)) (sees? (:pos %))) hs)))
                    :builds (mapv build (near (filter #(or (= side (:faction %)) (sees? (:pos %))) bs)))
                    :gates (vec gates)}})))

      "pilot_order"
      (let [[_ w h] (find-robot es id)
            mode (some-> (:mode args) str keyword)
            {:keys [x y target fire]} args]
        (cond
          (nil? h) (fail (why-not "robot"))
          (and mode (not (battle/modes mode))) (fail (str "no mode " (pr-str (:mode args)) "; use hold, guard, swarm or hunt"))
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
                (fail "too many pilot calls; slow down a little")))))))))

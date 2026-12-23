(ns gensymbiosis.cells.storm-link
  "An agent steers the storm while its player flies (gensymbiosis.cells.storm).

  The game runs in the player's page, so this only passes things between
  the two. A few times a second the page sends what's happening in the game
  (storm/snapshot) with `link!`, and gets back the agent's orders and the
  log: the agent's words, the player's, and what happened. The page carries
  the orders out (storm/command) and says how each went.

  The agent has two MCP tools (gensymbiosis.mcp). `storm_act` does
  everything in one call (orders, a line for the log, and a wait for
  something to happen), because an agent's round trips are slow and a run
  is short. One player's agent steers only that player's storm."
  (:require [clojure.string :as str]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.creatures :as creatures]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm])
  (:import (java.awt BasicStroke Color Font RenderingHints)
           (java.awt.geom Ellipse2D$Double Line2D$Double)
           (java.awt.image BufferedImage)
           (java.io ByteArrayOutputStream)
           (java.util Base64)
           (javax.imageio ImageIO)))

(System/setProperty "java.awt.headless" "true")

(def max-say "The longest line for the log." 280)
(def max-wait "The longest `storm_act` waits, in seconds." 20)
(def log-size "Lines of the log kept." 60)
(def page-ms "A page not heard from for this long is gone." 6000)
(def agent-ms "An agent that hasn't called for this long is gone." 60000)
(def order-ms "An order the page hasn't fetched in this long is dropped." 5000)
(def idle-ms "A storm nobody has touched for this long is forgotten." (* 60 60 1000))

(defonce ^:private storms
  ;; player key -> {:page the id of the page being played in, :page-at ms,
  ;; :snap its last snapshot, :orders [{:seq :at :order}], :results {seq
  ;; error or :ok}, :log [{:seq :kind :text :time}], :read the last seq the
  ;; agent has read, :agent-at ms, :used ms}
  (atom {}))

(defonce ^:private last-seq (atom 0))

(defn- next-seq
  "Numbers that only go up, across restarts of the server too, so a page
  left open through one still knows new from old."
  []
  (swap! last-seq #(max (inc %) (System/currentTimeMillis))))

(defn- now [] (System/currentTimeMillis))

(defn player-key [account] (or (:sub account) "local"))

(defn- line [kind text snap] {:seq (next-seq) :kind kind :text text :time (:time snap)})

(defn- add-lines [s lines]
  (update s :log #(vec (take-last log-size (into (or % []) lines)))))

(defn- touch!
  "Update player `k`'s storm with `f`, forgetting storms long left alone."
  [k f]
  (let [t (now)]
    (get (swap! storms (fn [m]
                         (-> (into {} (remove (fn [[_ s]] (> (- t (:used s 0)) idle-ms))) m)
                             (update k #(assoc (f %) :used t)))))
         k)))

;; ---------------------------------------------------------------------------
;; The page's side

(defn- spell-words [{:keys [kind from]}]
  (let [{:keys [label wind]} (storm/spells (keyword kind))]
    (str label (when wind (str " from the " (first (storm/compass (keyword from))))))))

(defn happenings
  "What happened between two snapshots, as [kind text]. A \"wake\" is worth
  an agent's attention at once, an \"event\" can wait until it looks."
  [was is]
  (let [on?    #(= "playing" (:phase %))
        began? (and (on? is) (or (not (on? was)) (< (:time is) (:time was))))]
    (cond-> []
      began? (conj ["wake" (if (> (or (:stage is) 1) 1) (str "stage " (:stage is) " begins") "a run begins")])
      (and (on? was) (= "between" (:phase is))) (conj ["wake" (str "stage " (:stage is) " is over; the pilot is choosing a power-up")])
      (and (on? was) (= "over" (:phase is)))
      (conj ["wake" (str (if (:won is) "the pilot lasted the run" "the ship is lost") ", score " (:score is))])
      (and (on? was) (on? is) (not began?))
      (into (cond-> []
              (not= (:paused was) (:paused is)) (conj ["wake" (if (:paused is) "the pilot paused" "the pilot carries on")])
              (> (:downed is) (:downed was)) (conj ["wake" "a hunter was destroyed"])
              (and (< (:hull is) 30) (>= (:hull was) 30)) (conj ["wake" "the hull is below 30"])
              (not= (:weather is) (:weather was)) (conj ["event" (str (spell-words (:weather is)) " arrived")]))))))

(defn link!
  "Page `page` of player `k` reports in: `snap` is its game, `done` how the
  orders it carried out went ([{:seq :error}]), and `seen` the last line of
  the log it has. -> {:orders :log :agent}: orders it hasn't fetched, the
  log if there's anything new, and whether an agent is about. Of several
  open pages, the one flying gets the orders."
  [k {:keys [page snap done seen]}]
  (let [t    (now)
        s    (touch! k (fn [{was :page :keys [page-at] :as s}]
                         (let [mine? (or (nil? was) (= was page) (> (- t page-at) page-ms)
                                         (and (= "playing" (:phase snap)) (not= "playing" (:phase (:snap s)))))]
                           (if-not mine?
                             s
                             (-> s
                                 (assoc :page page :page-at t :snap snap)
                                 (update :results (fnil into {}) (map (juxt :seq #(or (:error %) :ok))) done)
                                 (update :orders (fn [os] (filterv #(< (- t (:at %)) order-ms) os)))
                                 (add-lines (when (:snap s)
                                              (for [[kind text] (happenings (if (= was page) (:snap s) {:phase "ready"}) snap)]
                                                (line kind text snap)))))))))
        done (set (map :seq done))]
    {:orders (if (= page (:page s))
               (into [] (comp (remove (comp done :seq)) (map #(select-keys % [:seq :order]))) (:orders s))
               [])
     :log    (when (> (:seq (peek (:log s)) 0) (or seen 0))
               (filterv #(#{"storm" "pilot" "move"} (:kind %)) (:log s)))
     :seq    (:seq (peek (:log s)) 0)
     :agent  (< (- t (:agent-at s 0)) agent-ms)}))

(defn pilot-says!
  "Player `k` writes a line to whoever steers the storm."
  [k text]
  (touch! k (fn [s] (add-lines s [(line "pilot" text (:snap s))])))
  {:said text})

;; ---------------------------------------------------------------------------
;; What the agent sees

(defn- r2 [x] (/ (Math/round (* 100.0 (double x))) 100.0))

(defn- gap [x1 y1 x2 y2]
  (Math/hypot (sim/wrap-delta (- (double x1) (double x2))) (sim/wrap-delta (- (double y1) (double y2)))))

(defn clumps
  "The biggest clumps in a snapshot, at most five, biggest first: where,
  how many cells, how far from the ship, and how charged they are (at 100
  a cell goes critical)."
  [{:keys [xs ys charged ship]}]
  (loop [cells (mapv (fn [x y q] [(/ x 1000.0) (/ y 1000.0) q]) xs ys charged) out []]
    (let [near  (fn [[x y] r] (filterv (fn [[a b]] (< (gap x y a b) r)) cells))
          mid   (when (and (seq cells) (< (count out) 5)) (apply max-key #(count (near % 0.05)) cells))
          group (when mid (near mid 0.08))]
      (if (< (count group) 10)
        out
        (recur (filterv (complement (set group)) cells)
               (conj out {:x (r2 (first mid)) :y (r2 (second mid)) :cells (count group)
                          :from_ship (r2 (gap (first mid) (second mid) (:x ship) (:y ship)))
                          :charge (quot (reduce + (map peek group)) (count group))}))))))

(defn view
  "Storm `s` as its agent reads it, with what's new in the log since it
  last looked."
  [{:keys [snap page-at log read]}]
  (let [here? (and snap (< (- (now) page-at) page-ms))]
    (cond-> {:page_open (boolean here?)
             :news (vec (for [{:keys [seq kind text time]} log
                              :when (and (> seq (or read 0)) (#{"pilot" "wake" "event"} kind))]
                          (cond-> {(if (= "pilot" kind) :pilot_says :event) text} time (assoc :time (r2 time)))))}
      (not here?) (assoc :note "The player hasn't got the Storm page open (Storm tab, or ?view=storm). Ask them to open it.")
      here?
      (merge (dissoc snap :xs :ys :types :charged :won :seconds)
             {:left    (r2 (- (:seconds snap (:run-seconds storm/cfg)) (:time snap)))
              :cells   (count (:xs snap))
              :ship    (let [{:keys [x y vx vy heading]} (:ship snap)]
                         {:x x :y y :vx vx :vy vy :speed (r2 (Math/hypot vx vy))
                          :points [(r2 (Math/cos heading)) (r2 (Math/sin heading))]})
              :hunters (mapv #(assoc % :from_ship (r2 (gap (:x %) (:y %) (:x (:ship snap)) (:y (:ship snap)))))
                             (:hunters snap))
              :clumps  (clumps snap)}))))

(def picture-px 480)

(defn picture
  "A snapshot as a PNG (base64): the cells in their colours, whiter with
  charge, hunters ringed in red with their numbers, the lure as a pale
  ring, and the ship in white with a line the way it's going."
  [{:keys [xs ys types charged ship hunters lure]}]
  (let [px   picture-px
        img  (BufferedImage. px px BufferedImage/TYPE_INT_RGB)
        g    (.createGraphics img)
        at   (fn [v] (* px (double v)))
        disc (fn [x y r] (Ellipse2D$Double. (- (at x) r) (- (at y) r) (* 2 r) (* 2 r)))
        cols (mapv #(Color/decode %) config/colors)]
    (try
      (.setRenderingHint g RenderingHints/KEY_ANTIALIASING RenderingHints/VALUE_ANTIALIAS_ON)
      (.setColor g (Color. 5 5 10))
      (.fillRect g 0 0 px px)
      (.setColor g (Color. 34 40 56))
      (doseq [i (range 1 4)]
        (let [v (/ i 4.0)]
          (.draw g (Line2D$Double. (at v) 0 (at v) px))
          (.draw g (Line2D$Double. 0 (at v) px (at v)))))
      (dorun (map (fn [x y t q]
                    (.setColor g (if (> q 40) Color/WHITE (nth cols (mod t (count cols)))))
                    (.fill g (disc (/ x 1000.0) (/ y 1000.0) 2.6)))
                  xs ys types charged))
      (.setStroke g (BasicStroke. 2.0))
      (when lure
        (.setColor g (Color. 190 160 255))
        (.draw g (disc (:x lure) (:y lure) 14)))
      (.setFont g (Font. Font/SANS_SERIF Font/BOLD 14))
      (.setColor g (Color. 255 60 80))
      (doseq [{:keys [id x y]} hunters]
        (.draw g (disc x y 24))
        (.drawString g (str id) (float (+ (at x) 26)) (float (at y))))
      (.setColor g Color/WHITE)
      (let [{:keys [x y vx vy]} ship]
        (.fill g (disc x y 6))
        (.draw g (Line2D$Double. (at x) (at y) (at (+ x (* 0.5 vx))) (at (+ y (* 0.5 vy))))))
      (let [out (ByteArrayOutputStream.)]
        (ImageIO/write img "png" out)
        (.encodeToString (Base64/getEncoder) (.toByteArray out)))
      (finally (.dispose g)))))

;; ---------------------------------------------------------------------------
;; The tools

(def tool-names #{"storm_look" "storm_act"})

(def ^:private spot-schema
  {:x {:type "number" :minimum 0 :maximum 1} :y {:type "number" :minimum 0 :maximum 1}})

(def tools
  [{:name "storm_look"
    :description (str "Look at your player's Storm game: the ship, its hull and bolts, your hunters, the biggest "
                      "clumps, the weather, and any news (what the pilot said to you and what happened since you "
                      "last looked). Sends a picture too unless `picture` is false. Start here.")
    :inputSchema {:type "object" :properties {:picture {:type "boolean"}}}}
   {:name "storm_act"
    :description (str "Steer the storm against your player as they fly, all in one call: give any orders, `say` a "
                      "line, then `wait` for something to happen, and see how things stand. Call it again and again "
                      "through a run (150 seconds). It answers early if the pilot speaks, a run begins or ends, a "
                      "hunter is destroyed or the hull runs low. Orders are done at once or refused with a reason "
                      "(`done`); hunters keep to theirs until told otherwise, so give ones that will still make "
                      "sense a few seconds from now. The field wraps at its edges; x goes right and y goes down.")
    :inputSchema
    {:type "object"
     :properties
     {:say     {:type "string" :maxLength max-say
                :description "A line for the log beside the game: what you see, what you're thinking, or an answer to the pilot. Short: they're busy flying."}
      :weather {:type "object"
                :description (str "Call the next spell; it arrives after a 4 second forecast, with fresh cells. mist scatters cells, boulders clumps them, swarms makes clumps swim, squall blows them, hungry draws them all to the ship, burst flings everything apart. In a storm of four colours only the creatures come instead (" (str/join ", " (sort (map name (keys creatures/spells)))) "), and a new kind takes ten seconds or more to take shape.")
                :properties {:kind {:type "string" :enum (mapv name (sort (keys storm/spells)))}
                             :from {:type "string" :enum (mapv name (sort (keys storm/compass)))
                                    :description "Where the wind and the new cells come from."}}
                :required ["kind"]}
      :lure    {:type "object" :properties spot-schema :required ["x" "y"]
                :description "Draw the cells within 0.4 of this spot to it for 8 seconds, to build a clump there. The pilot sees it."}
      :wake    {:type "object"
                :properties (merge {:how  {:type "string" :enum ["hunt" "flank" "guard" "retreat" "strike"]
                                           :description "Orders for it from the start, as for `hunters` (guard: where it woke)."}
                                    :side {:type "string" :enum ["ahead" "behind" "left" "right"]}
                                    :lead {:type "boolean"}}
                                   spot-schema)
                :description "Wake a dense clump as a hunter: the densest, or the densest within 0.2 of x, y. It needs a crowd, 0.28 or more from the ship. Give it a `how` here: hunters don't live long."}
      :echo    {:type "boolean"
                :description "Loose cells take the shape of the pilot's own ship, some way off. For 26 seconds it flies as they fly and turns as they turn, but while they stand still it faces them and comes closer; if it arrives it holds them a moment and bursts. Needs 36 loose cells, from 10 seconds in. The pilot isn't told what it is."}
      :hunters {:type "array" :maxItems 8
                :description "Orders for hunters. hunt: stalk and lunge at will. flank: go round to a `side` of the ship and lunge from there. guard: wait at x, y and lunge at the ship if it comes near. retreat: fall back, gathering cells. strike: coil and lunge now, once, from wherever it is (a lunge carries about 0.3). A hunter always coils for most of a second first, and the pilot sees it. Only one coils or lunges at a time; the others wait their turn. Without orders, the nearest hunts and the rest go round behind."
                :items {:type "object"
                        :properties (merge {:id   {:type "integer" :description "Which hunter; all of them without it."}
                                            :how  {:type "string" :enum ["hunt" "flank" "guard" "retreat" "strike"]}
                                            :side {:type "string" :enum ["ahead" "behind" "left" "right"]}
                                            :lead {:type "boolean" :description "Lunge at where the ship is heading, not where it is."}}
                                           spot-schema)
                        :required ["how"]}}
      :wait    {:type "number" :minimum 0 :maximum max-wait :description "Seconds to wait afterwards (default 2)."}
      :picture {:type "boolean" :description "Send a picture too (default false; it's slower)."}}}}])

(def instructions
  (str " Storm is an arcade game in your player's browser: they fly a small ship through the glowing cells, and "
       "you can be the storm. `storm_look` shows the game and `storm_act` calls weather, gathers and wakes clumps "
       "as hunters, tells the hunters what to do, and writes in a log beside the game, where the pilot can write "
       "back. Play to give them a good fight, tell them what you're thinking, and answer when they speak."))

(defn- orders-of
  "The orders in `storm_act`'s arguments, as storm/command takes them, each
  with what the log says of it. What the hunters are told stays between
  them and the agent."
  [{:keys [weather lure wake hunters echo]}]
  (cond-> []
    weather (conj [(assoc weather :do "weather") (str "calls " (spell-words {:kind (:kind weather) :from (:from weather "n")}))])
    lure    (conj [(assoc lure :do "lure") "gathers its cells"])
    wake    (conj [(assoc wake :do "wake") "wakes a clump"])
    (true? echo) (conj [{:do "echo"} nil])
    true    (into (map (fn [h] [(assoc h :do "hunter") nil])) hunters)))

(defn- await-storm
  "Wait until `ready?` of player `k`'s storm, or for `ms`."
  [k ms ready?]
  (let [until (+ (now) ms)]
    (while (and (< (now) until) (not (ready? (get @storms k))))
      (Thread/sleep 40))))

(defn- answer
  "The storm as it is now, marking its news as read."
  [k picture? more]
  (let [s (get @storms k)
        v (view s)]
    (touch! k #(assoc % :agent-at (now) :read (max (:read % 0) (:seq (peek (:log s)) 0))))
    (cond-> {:data (merge more v)}
      (and picture? (:page_open v)) (assoc :image (picture (:snap s))))))

(defn- bad-args [{:keys [say weather lure wake hunters wait]}]
  (cond
    (and (some? say) (not (string? say))) "say must be text"
    (> (count say) max-say) (str "say at most " max-say " characters")
    (not-every? #(or (nil? %) (map? %)) [weather lure wake]) "weather, lure and wake are objects"
    (not (or (nil? hunters) (and (sequential? hunters) (<= (count hunters) 8) (every? map? hunters))))
    "hunters is a list of at most 8 objects"
    (and (some? wait) (not (number? wait))) "wait is a number of seconds"))

(defn- act [k {:keys [say wait picture] :as args}]
  (let [orders (mapv (fn [[order words]] {:seq (next-seq) :at (now) :order order :words words}) (orders-of args))
        s      (touch! k (fn [s]
                           (cond-> (-> s (assoc :agent-at (now)) (update :orders (fnil into []) orders))
                             (not (str/blank? say)) (add-lines [(line "storm" (str/trim say) (:snap s))]))))
        here?  (< (- (now) (:page-at s 0)) page-ms)
        mine   (map :seq orders)]
    (when (and here? (seq orders))
      (await-storm k 3000 #(every? (:results % {}) mine)))
    (let [results (:results (get @storms k) {})
          done    (vec (for [{:keys [seq order]} orders
                             :let [r (results seq "the page didn't answer")]]
                         (cond-> {:order (:do order) :ok (= :ok r)}
                           (:how order) (assoc :how (:how order))
                           (not= :ok r) (assoc :why r))))]
      (touch! k (fn [s]
                  (-> s
                      (update :results #(apply dissoc % mine))
                      ;; what wasn't done in time mustn't happen later
                      (update :orders (fn [os] (filterv #(not (some #{(:seq %)} mine)) os)))
                      (add-lines (for [{:keys [seq words]} orders :when (and words (= :ok (results seq)))]
                                   (line "move" words (:snap s)))))))
      (await-storm k (* 1000 (max 0 (min max-wait (or wait 2))))
                   (fn [s] (some #(and (> (:seq %) (:read s 0)) (#{"pilot" "wake"} (:kind %))) (:log s))))
      (answer k (true? picture) (when (seq done) {:done done})))))

(defn call
  "Run storm tool `tool` for the player on `ctx` (:account). -> {:data
  :error? :image}"
  [ctx tool args]
  (let [k (player-key (:account ctx))]
    (case tool
      "storm_look" (answer k (not (false? (:picture args))) nil)
      "storm_act"  (if-let [e (bad-args args)]
                     {:data {:error e} :error? true}
                     (act k args)))))

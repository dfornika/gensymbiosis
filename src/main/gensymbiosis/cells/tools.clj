(ns gensymbiosis.cells.tools
  "The cells bench for an agent: MCP tools (gensymbiosis.mcp) that run a
  learning bench (gensymbiosis.cells.bench) on the server, one dish for each
  player, under the same rules as the bench on the page: the same goals,
  locked levers, energy costs, scents, add and transmute.

  The one difference is time. On the page the dish runs on its own; here
  it only moves when the agent calls `cells_run`, so it can take as long
  as it likes to think. A run is capped at `max-run-seconds` of dish time,
  and only `max-runs` dishes run at once on the whole server, so the live
  worlds keep their CPU.

  `cells_look` and `cells_run` send a picture of the dish (a PNG drawn here
  with Java2D) along with the numbers."
  (:require [clojure.string :as str]
            [gensymbiosis.cells.bench :as rules]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.sim :as sim])
  (:import (java.awt AlphaComposite BasicStroke Color RenderingHints)
           (java.awt.geom Ellipse2D$Double Line2D$Double)
           (java.awt.image BufferedImage)
           (java.io ByteArrayOutputStream)
           (java.util Base64)
           (java.util.concurrent Semaphore TimeUnit)
           (javax.imageio ImageIO)))

(System/setProperty "java.awt.headless" "true")

(def max-run-seconds "The most dish time one `cells_run` runs." 30)

(def max-runs "Dishes that may run at once on the whole server." 1)

(def max-dishes "Dishes kept at once; the one used longest ago goes first." 24)

(def idle-ms "A dish nobody has touched for this long is thrown away." (* 60 60 1000))

(def picture-px "Width and height of the dish picture." 512)

(def max-say "The longest line `cells_say` takes." 280)

(defonce ^:private dishes
  ;; player key -> {:bench b :used ms}; each entry is its own lock
  (atom {}))

(defonce ^:private runs (Semaphore. max-runs true))

(def max-paced "Dishes that may run at a clock's pace at once (for watchers)." 4)

(defonce ^:private paced (Semaphore. max-paced true))

(defn- cfg [] config/bench)

;; ---------------------------------------------------------------------------
;; Levers by name

(def ^:private lever-help
  "row N (how much type N is drawn to everyone), column N (how much everyone is drawn to type N), self N (how much type N likes its own kind), drive (0 stay together, 1 chase food), cohesion (own kind over the others), spread (everyone keeps apart), chase (each type chases the next round the cycle 1→2→3→1, which sets groups moving), cell N M (one square: how much N is drawn to M). N and M are cell types 1, 2 or 3.")

(defn parse-lever
  "A lever from its name, like \"row 2\", \"column 1\", \"self 3\", \"drive\",
  \"cohesion\", \"spread\", \"chase\" or \"cell 1 2\"; nil if it isn't one."
  [s]
  (let [s (-> (str s) str/lower-case str/trim (str/replace #"[_\-]" " "))
        n #(dec (parse-long %))]
    (condp re-matches s
      #"(row|rows)\s*([1-3])"            :>> (fn [[_ _ i]] [:row (n i)])
      #"(col|cols|column|columns)\s*([1-3])" :>> (fn [[_ _ j]] [:col (n j)])
      #"self\s*([1-3])"                  :>> (fn [[_ i]] [:self (n i)])
      #"cell\s*([1-3])\s*,?\s*([1-3])"   :>> (fn [[_ i j]] [:cell (n i) (n j)])
      #"drive"                           [:drive]
      #"cohesion"                        [:cohesion]
      #"spread"                          [:spread]
      #"chase"                           [:chase]
      nil)))

(defn lever-name [[kind a b]]
  (case kind
    :row (str "row " (inc a)) :col (str "column " (inc a)) :self (str "self " (inc a))
    :cell (str "cell " (inc a) " " (inc b))
    (name kind)))

(def ^:private all-levers
  (concat [[:drive] [:cohesion] [:spread] [:chase]]
          (for [i (range 3)] [:row i]) (for [i (range 3)] [:col i]) (for [i (range 3)] [:self i])
          (for [i (range 3) j (range 3)] [:cell i j])))

;; ---------------------------------------------------------------------------
;; What the agent sees

(defn- r2 [x] (when (number? x) (/ (Math/round (* 100.0 (double x))) 100.0)))
(defn- r3 [x] (when (number? x) (/ (Math/round (* 1000.0 (double x))) 1000.0)))

(def ^:private goal-reading
  "For each goal, the gauge it's judged on and the target."
  {:stick  ["order" :order #(:stick-order %)]
   :food   ["at_food" :at-food #(:food-share %)]
   :split  ["big_colonies" :split (constantly 2)]
   :spin   ["spin" :spin #(:spin-min %)]
   :travel ["drift" :drift #(:travel-speed %)]})

(defn- goal-data [c b]
  (when-let [g (get gauges/goals (:goal b))]
    (let [[label k target] (goal-reading (:id g))
          r (:reading b)]
      (cond-> {:number (inc (:goal b)) :name (:name g) :aim (:hint g)
               :held_seconds (r2 (:held b)) :hold_seconds (* (:hold g) (:goal-hold-scale c))
               :judged_on label :target (r3 (target c))}
        r (assoc :now (let [v (get r k)] (if (number? v) (r3 v) v)))
        (gauges/not-yet g r c) (assoc :not_yet (gauges/not-yet g r c))
        (= :spin (:id g)) (assoc :also "a colony of 15+ cells, turning at least 0.004 dish widths a second, with under 20% of it on the wall")
        (= :travel (:id g)) (assoc :also "the moving colony must hold a fifth of your cells")))))

(defn- gauge-data [r]
  (when r
    {:cells (:n r) :per_type (:per-type r)
     :order (r3 (:order r)) :colonies (:colonies r) :clumping (r3 (:clumping r))
     :biggest_share (r3 (:biggest r)) :big_colonies (:split r)
     :at_food (r3 (:at-food r)) :speed (r3 (:speed r))
     :spin (r3 (:spin r)) :turn (r3 (:turn r)) :drift (r3 (:drift r)) :variety (:variety r)
     :spinning (boolean (:spinning r)) :travelling (boolean (:travelling r))}))

(defn- colony-data [c w]
  (->> (sim/colonies w c)
       (take 8)
       (mapv (fn [{:keys [n cx cy vx vy rim spin turn types]}]
               {:cells n :x (r3 cx) :y (r3 cy) :vx (r3 vx) :vy (r3 vy)
                :spin (r2 spin) :turn (r3 turn) :on_wall (r2 rim)
                :types (into (sorted-map) (map (fn [[t k]] [(inc t) k])) types)}))))

(defn- food-data [c w]
  (let [{:keys [xs ys stock rad]} (:food w)]
    (vec (for [f (range (:food-sources c))
               :let [patch? (sim/patch? w c f)]
               :when (or patch? (pos? (aget ^doubles stock f)))]
           (cond-> {:x (r3 (aget ^doubles xs f)) :y (r3 (aget ^doubles ys f))
                    :stock (Math/round (aget ^doubles stock f))
                    :eat_within (r3 (aget ^doubles rad f))}
             patch? (assoc :patch true
                           :counts_as_on_within (r3 (* 1.5 (aget ^doubles rad f)))))))))

(defn- state
  "Everything about the bench an agent needs to decide its next move."
  [b]
  (let [c (cfg)
        w (:world b)
        g (:genome b)
        open (filter #(rules/lever-open? (:unlocked b) %) all-levers)]
    (cond-> {:time (r2 (rules/clock b))
             :mode (name (:mode b))
             :goal (or (goal-data c b) "every goal is done")
             :goals_done (min (:goal b) (count gauges/goals))
             :energy {:store (r2 (:store b)) :max (:store-max c) :refill_per_second (:store-regen c)}
             :levers (into (sorted-map) (map (fn [l] [(lever-name l) (r3 (rules/read-any g l))])) open)
             :locked (vec (for [l [[:cohesion] [:spread] [:chase] [:cell 0 0]]
                                :when (not (rules/lever-open? (:unlocked b) l))]
                            (if (= :cell (first l)) "cell N M" (lever-name l))))
             :matrix (mapv #(mapv r3 %) (:within g))
             :gauges (gauge-data (:reading b))
             :colonies (colony-data c w)
             :cells_centre (mapv r3 (sim/cells-centre w))
             :food (food-data c w)
             :scents (mapv (fn [[x y s]] {:x (r3 x) :y (r3 y) :strength (r2 s)})
                           (rules/live-scents c (:scents b) (rules/clock b)))
             :scent_drops_ready (rules/scents-ready c b)
             :add {:left (rules/tool-left c b :add) :cost (:add-cost c)}
             :transmute {:left (rules/tool-left c b :turn) :cost (:turn-cost c)}}
      (:undo b) (assoc :undo_until (r2 (+ (get-in b [:undo :t]) (:refund-window c))))
      (some? (:divergence b)) (assoc :divergence_from_old_run (r3 (:divergence b)))
      (get-in b [:settle :done]) (assoc :settled_after (r2 (get-in b [:settle :done])))
      (get-in b [:settle :none]) (assoc :settled_after "no visible change")
      (= :lost (:mode b)) (assoc :lost "a cell type died out: rewind (cells_rewind) or start a new dish (cells_new)"))))

;; ---------------------------------------------------------------------------
;; The picture

(defn- hex->color [^String h a]
  (let [v (Long/parseLong (subs h 1) 16)]
    (Color. (int (bit-and (bit-shift-right v 16) 255)) (int (bit-and (bit-shift-right v 8) 255))
            (int (bit-and v 255)) (int a))))

(defn picture
  "The dish as a PNG, base64: the rim, faint lines every 0.1 of the world
  (brighter at 0.5) so places can be read off, food in green (a planted
  patch with a dashed ring where \"on the food\" starts), scents as pale
  rings, the old run's cells as grey dots after a rewind, and the cells in
  their colours (types 1, 2, 3: yellow, orange, pink)."
  [b]
  (let [c   (cfg)
        px  picture-px
        img (BufferedImage. px px BufferedImage/TYPE_INT_RGB)
        g   (.createGraphics img)
        w   (:world b)
        at  (fn [v] (* px (double v)))
        dot (fn [x y r] (.fill g (Ellipse2D$Double. (- (at x) r) (- (at y) r) (* 2 r) (* 2 r))))
        ring (fn [x y r] (.draw g (Ellipse2D$Double. (- (at x) r) (- (at y) r) (* 2 r) (* 2 r))))]
    (try
      (.setRenderingHint g RenderingHints/KEY_ANTIALIASING RenderingHints/VALUE_ANTIALIAS_ON)
      (.setColor g (Color. 5 5 10))
      (.fillRect g 0 0 px px)
      ;; the grid
      (doseq [i (range 1 10)]
        (let [v (/ i 10.0)]
          (.setColor g (if (= i 5) (Color. 60 70 90) (Color. 28 32 44)))
          (.setStroke g (BasicStroke. 1.0))
          (.draw g (Line2D$Double. (at v) 0 (at v) px))
          (.draw g (Line2D$Double. 0 (at v) px (at v)))))
      ;; the rim
      (.setColor g (Color. 120 140 170 110))
      (.setStroke g (BasicStroke. 1.5))
      (ring 0.5 0.5 (at (:dish-radius c)))
      ;; food
      (let [{:keys [xs ys stock rad]} (:food w)]
        (dotimes [f (:food-sources c)]
          (let [x (aget ^doubles xs f) y (aget ^doubles ys f)
                r (aget ^doubles rad f)
                patch? (sim/patch? w c f)
                full (min 1.0 (/ (aget ^doubles stock f) (if patch? (:patch-stock c) (:food-stock c))))]
            (when (or patch? (pos? full))
              (.setColor g (Color. 157 255 122 (int (+ 40 (* 120 full)))))
              (dot x y (at (* r (+ 0.6 (* 0.6 full)))))
              (when patch?
                (.setColor g (Color. 157 255 122 150))
                (.setStroke g (BasicStroke. 1.5 BasicStroke/CAP_BUTT BasicStroke/JOIN_MITER 10.0
                                            (float-array [6.0 6.0]) 0.0))
                (ring x y (at (* 1.5 r))))))))
      ;; scents
      (.setStroke g (BasicStroke. 1.5))
      (doseq [[x y s] (rules/live-scents c (:scents b) (rules/clock b))]
        (.setColor g (Color. 220 240 255 (int (* 200 s))))
        (ring x y (at (:scent-sense c)))
        (dot x y 3.0))
      ;; the old run, after a rewind
      (when-let [gh (:snap (first (:ghost b)))]
        (.setColor g (Color. 150 150 160 90))
        (let [{:keys [xs ys]} gh n (aget ^ints (:n gh) 0)]
          (dotimes [i n] (dot (aget ^doubles xs i) (aget ^doubles ys i) 1.6))))
      ;; the cells
      (.setComposite g (AlphaComposite/getInstance AlphaComposite/SRC_OVER 0.85))
      (let [{:keys [xs ys types]} w
            cols (mapv #(hex->color % 255) config/colors)]
        (dotimes [i (sim/live-count w)]
          (.setColor g (nth cols (aget ^ints types i)))
          (dot (aget ^doubles xs i) (aget ^doubles ys i) 2.4)))
      (let [out (ByteArrayOutputStream.)]
        (ImageIO/write img "png" out)
        (.encodeToString (Base64/getEncoder) (.toByteArray out)))
      (finally (.dispose g)))))

;; ---------------------------------------------------------------------------
;; Dishes

;; Watching: each dish publishes a view (where its cells are, the goal, and a
;; log of the agent's moves and words) that the Cells tab's watch mode reads
;; (gensymbiosis.http.cells-api) without waiting for the dish's lock.

(defonce ^:private views
  ;; dish id -> {:key :player :view :log :viewers {viewer-key ms} :updated ms}
  (atom {}))

(def watch-window-ms "A viewer counts as watching this long after their last look." 5000)

(def log-size "Moves and words a dish's log keeps." 40)

(def ^:dynamic ^:private *id* nil)

(defn- player-key [ctx] (or (get-in ctx [:account :sub]) "local"))

(defn- player-name [ctx]
  (if-let [n (not-empty (str/trim (str (get-in ctx [:account :name]))))]
    (first (str/split n #"\s+"))
    "an agent"))

(defn- r4 [x] (/ (Math/round (* 10000.0 (double x))) 10000.0))

(def frames-kept "Frames of each dish kept for watchers to play back (about 8 s of dish time)." 200)

(def ^:private scale "Positions in a frame are whole numbers: 0..1 times this." 10000.0)

(defn- packed [^doubles a n] (mapv #(Math/round (* scale (aget a %))) (range n)))

(defn frame-of
  "Dish `b` at this moment, as a watcher's page draws it: where the cells
  and food are (positions as whole numbers out of 10000), the scents, and
  how old the food patch is. Small enough to send many a second."
  [b]
  (let [c (cfg)
        w (:world b)
        n (sim/live-count w)
        {:keys [xs ys types]} w
        food (:food w)
        m (:food-sources c)]
    {:t     (r4 (rules/clock b))
     :n     n
     :xs    (packed xs n)
     :ys    (packed ys n)
     :types (mapv #(aget ^ints types %) (range n))
     :food  {:xs (packed (:xs food) m) :ys (packed (:ys food) m)
             :stock (mapv #(r2 (aget ^doubles (:stock food) %)) (range m))
             :rad (mapv #(r4 (aget ^doubles (:rad food) %)) (range m))}
     :scents (mapv (fn [[x y st]] [(r4 x) (r4 y) (r2 st)]) (rules/live-scents c (:scents b) (rules/clock b)))
     :patch_age (when-let [p (:patch-at b)] (r2 (- (rules/clock b) p)))}))

(defn view-of
  "What a watcher reads beside the dish: its clock, goal and counts."
  [b]
  (let [c (cfg)
        g (get gauges/goals (:goal b))]
    {:time (r2 (rules/clock b))
     :mode (name (:mode b))
     :goal (when g {:name (:name g) :short (:short g)
                    :held (r2 (:held b)) :hold (* (:hold g) (:goal-hold-scale c))
                    :not_yet (gauges/not-yet g (:reading b) c)})
     :goals_done (min (:goal b) (count gauges/goals))
     :goals (mapv :name gauges/goals)
     :energy (r2 (:store b))
     :per_type (:per-type (:reading b))
     :n (sim/live-count (:world b))}))

(defn- add-frame
  "Dish entry `e` with frame `f` added as number `sq`: it takes the place
  of the last one if that is from the same moment (a move between runs).
  :trimmed is the newest number dropped off the front for room, so a
  watcher who has seen up to it has missed nothing."
  [e f sq]
  (let [fs (or (:frames e) [])
        fs (if (and (seq fs) (= (:t (peek fs)) (:t f))) (pop fs) fs)
        fs (conj fs (assoc f :seq sq))
        over (- (count fs) frames-kept)]
    (if (pos? over)
      (assoc e :frames (into [] (drop over) fs) :trimmed (:seq (nth fs (dec over))))
      (assoc e :frames fs))))

(defn- publish! [id b]
  (when id
    (let [v (view-of b)
          f (frame-of b)]
      (swap! views #(if (contains? % id)
                      (update % id (fn [e] (let [sq (inc (:seq e 0))]
                                             (-> (add-frame e f sq)
                                                 (assoc :view v :seq sq :updated (System/currentTimeMillis))))))
                      %)))))

(defn- log!
  "Note a line in dish `id`'s log at dish time `t`; `spot`, an [x y] the
  move was made at, if it was made somewhere."
  ([id kind text t] (log! id kind text t nil))
  ([id kind text t spot]
   (when (and id text)
     (swap! views #(if (contains? % id)
                     (update-in % [id :log]
                                (fn [l] (vec (take-last log-size
                                                        (conj (or l [])
                                                              (cond-> {:kind kind :text text :time (r4 t) :at (System/currentTimeMillis)}
                                                                spot (assoc :x (r4 (first spot)) :y (r4 (second spot)))))))))
                     %)))))

(defn- watchers [id now]
  (count (filter #(< (- now %) watch-window-ms) (vals (get-in @views [id :viewers])))))

(defn dishes-list
  "The dishes being played, most recently active first."
  []
  (let [now (System/currentTimeMillis)]
    (->> @views
         (keep (fn [[id {:keys [player view updated]}]]
                 (when view
                   {:id id :player player :time (:time view) :goals_done (:goals_done view)
                    :goal (get-in view [:goal :name]) :active_seconds_ago (quot (- now updated) 1000)
                    :watchers (watchers id now)})))
         (sort-by :active_seconds_ago)
         vec)))

(defn dish-view
  "Dish `id` for `viewer`, who now counts as watching it: its clock, goal,
  counts and log, and the frames after number `after` (just the latest
  frame without it, or if those are gone). nil if there's no such dish."
  ([id viewer] (dish-view id viewer nil))
  ([id viewer after]
   (let [now (System/currentTimeMillis)
         e   (get (swap! views #(if (contains? % id) (assoc-in % [id :viewers viewer] now) %)) id)]
     (when e
       (let [fs     (:frames e)
             fresh  (when (and after (seq fs) (>= after (:trimmed e 0)))
                      (filterv #(> (:seq %) after) fs))]
         (assoc (:view e) :id id :player (:player e) :log (:log e) :watchers (watchers id now)
                :active_seconds_ago (quot (- now (:updated e)) 1000)
                :frames (or fresh (if (seq fs) [(peek fs)] []))))))))

(defn- prune!
  "Forget idle dishes, and the oldest ones past `max-dishes`."
  [now]
  (let [ds (swap! dishes (fn [ds]
                           (let [live (into {} (remove (fn [[_ d]] (> (- now (:used @d)) idle-ms))) ds)]
                             (if (<= (count live) max-dishes)
                               live
                               (into {} (take-last max-dishes (sort-by (comp :used deref val) live)))))))
        ids (set (map (comp :id deref) (vals ds)))]
    (swap! views #(into {} (filter (fn [[id _]] (ids id))) %))))

(defn- dish
  "The player's dish (a volatile of {:bench :used :id}), made if they have none."
  [k player]
  (let [now (System/currentTimeMillis)]
    (or (get @dishes k)
        (let [id (subs (str (java.util.UUID/randomUUID)) 0 8)
              d  (get (swap! dishes #(if (contains? % k) % (assoc % k (volatile! {:bench (rules/fresh (cfg)) :used now :id id}))))
                      k)]
          (when (= id (:id @d))
            (swap! views assoc id {:key k :player player :log [] :viewers {}})
            (publish! id (:bench @d)))
          (prune! now)
          d))))

(defn- fail [msg] {:data {:error msg} :error? true})

(def publish-every "Steps between the frames a run keeps while someone watches (2: 25 a second of dish time)." 2)

(def unwatched-every "Steps between the frames a run keeps while nobody watches." 10)

(def herd-every
  "Seconds of dish time between a herd's scent drops: about as fast as the
  drops come back (3 held, each back 2 seconds after it's used)."
  0.5)

(defn- run
  "Run bench `b` for `secs` of dish time (stopping early when a goal is
  reached if `stop?`), noting the gauges once a second. With `herd` (a few
  [x y] targets), a scent is dropped ahead of a straying colony every
  `herd-every` seconds (rules/herd). With `pace?`, at the speed of a clock,
  for people watching; either way the dish's view is published every few
  frames. -> [b events trace]"
  [b secs stop? pace? herd]
  (let [c     (cfg)
        herd-n (max 1 (long (Math/round (/ herd-every (* (:dt c) (:steps-per-frame c))))))
        id    *id*
        frame (* (:dt c) (:steps-per-frame c))
        n     (long (Math/ceil (/ secs frame)))
        goal0 (:goal b)
        t0    (rules/clock b)
        ms0   (System/currentTimeMillis)]
    (loop [b b i 0 events [] trace [] next-note (inc (Math/floor t0))]
      (when (zero? (mod i (if pace? publish-every unwatched-every)))
        (publish! id b)
        (when pace?
          (let [ahead (- (* 1000.0 (- (rules/clock b) t0)) (- (System/currentTimeMillis) ms0))]
            (when (pos? ahead) (Thread/sleep (long ahead))))))
      (if (or (>= i n) (not= :live (:mode b)) (and stop? (> (:goal b) goal0)))
        [b events trace]
        (let [b'  (rules/advance c (if (and (seq herd) (zero? (mod i herd-n))) (rules/herd c b herd) b))
              ev  (cond-> []
                    (and (:just-done b') (not= (:just-done b') (:just-done b)))
                    (conj {:time (r2 (second (:just-done b'))) :reached (first (:just-done b'))
                           :unlocked (vec (for [u (:unlocks (get gauges/goals (dec (:goal b'))))
                                                :when (not= u :spread)]
                                            (case u :cohesion "cohesion and spread" :chase "chase"
                                                  :cells "single squares (cell N M)" (name u))))})
                    (and (= :lost (:mode b')) (not= :lost (:mode b)))
                    (conj {:time (r2 (rules/clock b')) :lost "a cell type died out"}))
              _   (doseq [e ev]
                    (log! id "event" (if (:reached e) (str "reached " (:reached e)) "a cell type died out") (:time e)))
              t   (rules/clock b')
              r   (:reading b')
              note? (and r (>= t next-note))]
          (recur b' (inc i) (into events ev)
                 (cond-> trace
                   note? (conj [(r2 t) (r3 (:order r)) (r3 (:at-food r)) (:colonies r) (:split r)
                                (r3 (:spin r)) (r3 (:turn r)) (r3 (:drift r)) (:n r)]))
                 (if note? (+ next-note 1.0) next-note)))))))

(defn- with-dish
  "Run `f` on the player's bench under its lock; `f` returns {:bench :data
  :note} or {:error}, where :note is a line for the dish's log (what was
  done, for watchers). Answers with the bench's state (and a picture if
  `picture?`)."
  [ctx picture? f]
  (let [d  (dish (player-key ctx) (player-name ctx))
        id (:id @d)]
    (locking d
      (let [{:keys [bench data error note spot]} (binding [*id* id] (f (:bench @d)))]
        (vswap! d assoc :used (System/currentTimeMillis))
        (if error
          (fail error)
          (do (vreset! d (assoc @d :bench bench))
              (log! id "move" note (rules/clock bench) spot)
              (publish! id bench)
              (cond-> {:data (merge data {:dish (assoc (state bench) :watchers (watchers id (System/currentTimeMillis)))})}
                picture? (assoc :image (picture bench)))))))))

(defn- point [{:keys [x y]}]
  (when (and (number? x) (number? y))
    [(double x) (double y)]))

(defn- in-dish? [[x y]]
  (<= (Math/hypot (- x 0.5) (- y 0.5)) (:dish-radius (cfg))))

(defn- cell-type [t]
  (when (and (integer? t) (<= 1 t 3)) (dec t)))

(defn- picture? [args] (not (false? (:picture args))))

;; ---------------------------------------------------------------------------
;; The tools

(def tool-names
  #{"cells_new" "cells_look" "cells_levers" "cells_undo" "cells_scent" "cells_add" "cells_transmute"
    "cells_run" "cells_rewind" "cells_say"})

(def ^:private picture-schema
  {:type "boolean" :description "Send a picture of the dish too (default true)."})

(def ^:private xy-schema
  {:x {:type "number" :description "0..1, left to right. The dish is the circle of radius 0.47 round (0.5, 0.5)."}
   :y {:type "number" :description "0..1, top to bottom."}})

(def tools
  [{:name "cells_new"
    :description (str "Start a fresh dish on the cells bench (throwing away the one you had): 300 cells of three "
                      "types, barely sticky, so they start as a mist, and the first goal. The same `seed` makes "
                      "the same dish. Shows the dish as `cells_look` does.")
    :inputSchema {:type "object"
                  :properties {:seed {:type "integer" :minimum 1 :description "Optional: repeat a dish exactly."}
                               :picture picture-schema}}}
   {:name "cells_look"
    :description (str "Look at your dish on the cells bench without changing it: the goal and how close you are, "
                      "your energy, the levers you can move and their values, the 3×3 attraction matrix (row i, "
                      "column j: how much type i is drawn to type j, -1..1), the gauges, the biggest colonies, "
                      "food, scents, and a picture. Coordinates run 0..1 across and down.")
    :inputSchema {:type "object" :properties {:picture picture-schema}}}
   {:name "cells_levers"
    :description (str "Move levers on your cells' genome, several at once, paying energy for each change (small "
                      "changes are nearly free, big jumps cost more than their size; the store refills 1 a "
                      "second, up to 100). The cells take a few seconds to follow, and an untended genome slowly "
                      "drifts. Levers: " lever-help " Each goal you reach unlocks more: cohesion and spread with "
                      "Stick together, chase with Reach the food. Nothing happens until you `cells_run`; give "
                      "`run_seconds` to run straight after.")
    :inputSchema {:type "object"
                  :properties {:set {:type "object"
                                     :description "Lever name -> value, e.g. {\"cohesion\": 0.6, \"row 2\": -0.2}. -1..1 (drive 0..1)."
                                     :additionalProperties {:type "number"}}
                               :run_seconds {:type "number" :minimum 0 :maximum max-run-seconds}
                               :picture picture-schema}
                  :required ["set"]}}
   {:name "cells_undo"
    :description "Take back your last lever change, with a refund, within 5 seconds of dish time of making it."
    :inputSchema {:type "object" :properties {:picture picture-schema}}}
   {:name "cells_scent"
    :description (str "Drop a scent on the dish: every cell within 0.25 drifts toward it, whatever its genome, "
                      "for about 8 seconds as it fades. Free, but you hold 3 drops and each comes back 2 seconds "
                      "after you use it. Run the dish to see the cells move.")
    :inputSchema {:type "object" :properties (assoc xy-schema :picture picture-schema) :required ["x" "y"]}}
   {:name "cells_add"
    :description "Drop 8 new cells of one type around a spot (within 0.04). 5 uses a dish, 15 energy each."
    :inputSchema {:type "object"
                  :properties (assoc xy-schema
                                     :type {:type "integer" :minimum 1 :maximum 3 :description "Cell type 1, 2 or 3."}
                                     :picture picture-schema)
                  :required ["x" "y" "type"]}}
   {:name "cells_transmute"
    :description "Turn up to 8 cells within 0.08 of a spot, nearest first, into one type. 5 uses a dish, 10 energy each."
    :inputSchema {:type "object"
                  :properties (assoc xy-schema
                                     :type {:type "integer" :minimum 1 :maximum 3 :description "Cell type 1, 2 or 3."}
                                     :picture picture-schema)
                  :required ["x" "y" "type"]}}
   {:name "cells_run"
    :description (str "Let your dish run for `seconds` of dish time (at most " max-run-seconds "), then look at it. "
                      "While people are watching (`watchers`), it runs at real time so they can follow; "
                      "otherwise much faster. "
                      "A goal is met by holding its reading past the target for a few seconds; with "
                      "`until_goal` the run stops as soon as one is reached. Answers with what happened (goals "
                      "reached, a type dying out) and a trace, one row a second: [time order at_food colonies "
                      "big_colonies spin turn drift cells]. "
                      "With `herd` (one to three points), the run herds the cells there as it goes: every half "
                      "second it drops a scent just ahead of the biggest colony not yet near its nearest point, "
                      "on the side toward it, using your ordinary scent drops. Cells only feel each other within "
                      "0.075, so clumps stop growing at fifty or sixty cells: herding is how to make big colonies "
                      "(one point to gather them, two to split them into two piles, the patch to feed them, and the far "
                      "side of the dish to set a gathered colony travelling: a herd that has arrived sits still).")
    :inputSchema {:type "object"
                  :properties {:seconds {:type "number" :minimum 0.1 :maximum max-run-seconds}
                               :until_goal {:type "boolean"}
                               :herd {:type "array" :maxItems 3
                                      :description "Points to herd the cells toward, e.g. [{\"x\": 0.33, \"y\": 0.5}, {\"x\": 0.67, \"y\": 0.5}]."
                                      :items {:type "object" :properties xy-schema :required ["x" "y"]}}
                               :picture picture-schema}
                  :required ["seconds"]}}
   {:name "cells_rewind"
    :description (str "Go back in time: the dish keeps its last 10 seconds. It resumes from `seconds` ago, and "
                      "the changes you made since are replayed at the same moments, so it runs exactly as "
                      "before, unless `noise` is on, which moves every cell a hair's breadth first (the butterfly "
                      "effect: how far does it go?). Changes you make after rewinding replace the old ones. "
                      "The old run shows as grey dots, and `divergence_from_old_run` says how far apart they are.")
    :inputSchema {:type "object"
                  :properties {:seconds {:type "number" :minimum 0 :maximum 10}
                               :noise {:type "boolean"}
                               :picture picture-schema}
                  :required ["seconds"]}}
   {:name "cells_say"
    :description (str "Say what you're trying, for the people watching your dish on the Cells tab (Watch): "
                      "a line in the dish's log, beside your moves, signed with your player's first name. "
                      "Speak kindly: anyone signed in can watch. At most " max-say " characters.")
    :inputSchema {:type "object"
                  :properties {:text {:type "string" :maxLength max-say}
                               :picture {:type "boolean" :description "Send a picture of the dish too (default false)."}}
                  :required ["text"]}}])

(def instructions
  (str " The cells bench is a newer game: one consortium of glowing cells (three types) alone in a dish, with "
       "a ladder of goals (stick together, reach the food, split in two, spin a colony, travel as a group). "
       "You steer by tuning how the types attract each other, with coarse levers that cost energy, by dropping "
       "scents, and by adding or transmuting cells; the effects are slow, nonlinear and often surprising. Each "
       "player has their own dish on the server, which only moves when you call `cells_run`. People signed in "
       "can watch it live on the Cells tab (Watch): while anyone is (`watchers` in the dish's state), runs go "
       "at real time, and `cells_say` puts a line beside your moves for them. Start with `cells_look` (or "
       "`cells_new`)."))

(defn- run-locked
  "Run `b`, logging that it ran. With someone watching, at the speed of a
  clock, in one of `max-paced` slots (a paced run uses little CPU);
  otherwise flat out, in one of `max-runs`. ::busy if no slot comes free."
  ([b secs stop?] (run-locked b secs stop? nil))
  ([b secs stop? herd]
   (let [id    *id*
         pace? (pos? (watchers id (System/currentTimeMillis)))
         ^Semaphore slots (if pace? paced runs)]
     (if (.tryAcquire slots 20 TimeUnit/SECONDS)
       (try
         (log! id "run" (str (if (seq herd) "herds the cells for " "runs the dish for ") (r2 secs) " s"
                             (when (seq herd)
                               (str " toward " (str/join " and " (for [[x y] herd] (str "(" (r2 x) ", " (r2 y) ")")))))
                             (when stop? ", or until a goal"))
               (rules/clock b))
         (run b secs stop? pace? herd)
         (finally (.release slots)))
       ::busy))))

(defn- run-result [[b events trace]]
  {:bench b
   :data (cond-> {:ran_to (r2 (rules/clock b))
                  :trace_columns ["time" "order" "at_food" "colonies" "big_colonies" "spin" "turn" "drift" "cells"]
                  :trace trace}
           (seq events) (assoc :events events))})

(defn call
  "Run cells tool `tool` for the player on `ctx` (:account). -> {:data
  :error? :image}"
  [ctx tool args]
  (let [c (cfg)
        pic? (picture? args)]
    (case tool
      "cells_new"
      (let [seed (:seed args)]
        (if (and (some? seed) (not (and (integer? seed) (pos? seed))))
          (fail "seed must be a positive whole number")
          (with-dish ctx pic? (fn [_] {:bench (rules/fresh c seed) :data {:new_dish true}
                                       :note "starts a new dish"}))))

      "cells_look"
      (with-dish ctx pic? (fn [b] {:bench b}))

      "cells_levers"
      (let [set-arg (:set args)
            parsed  (when (map? set-arg)
                      (for [[k v] set-arg] [(name k) (parse-lever (name k)) v]))
            bad     (seq (for [[k l v] parsed :when (or (nil? l) (not (number? v)))] k))
            secs    (:run_seconds args)]
        (cond
          (not (seq parsed)) (fail (str "set needs at least one lever, like {\"row 1\": 0.3}. Levers: " lever-help))
          bad (fail (str "not a lever (or not a number): " (str/join ", " bad) ". Levers: " lever-help))
          (and (some? secs) (not (and (number? secs) (<= 0 secs max-run-seconds))))
          (fail (str "run_seconds must be 0.." max-run-seconds))
          :else
          (with-dish ctx pic?
            (fn [b]
              (let [locked (seq (for [[k l _] parsed :when (not (rules/lever-open? (:unlocked b) l))] k))
                    moves  (into {} (for [[_ l v] parsed] [l (double v)]))
                    [_ cost] (rules/moved c (:genome b) moves)
                    b'     (when-not locked (rules/pull-levers c b moves))]
                (cond
                  locked {:error (str "locked: " (str/join ", " locked) ". Cohesion and spread unlock with "
                                      "Stick together, chase with Reach the food.")}
                  (not= :live (:mode b)) {:error (str "the dish isn't running (" (name (:mode b)) "): "
                                                      "rewind or start a new dish")}
                  (nil? b') {:error (str "not enough energy: that costs " (r2 cost) " and you have "
                                         (r2 (:store b)) " (it refills 1 a second while the dish runs)")}
                  :else
                  (let [_ (log! *id* "move" (str "sets " (str/join ", " (for [[k l v] parsed] (str (lever-name l) " to " (r2 v)))))
                                (rules/clock b))]
                    (if-not (and secs (pos? secs))
                      {:bench b' :data {:paid (r2 cost)}}
                      (let [r (run-locked b' secs false)]
                        (if (= ::busy r)
                          {:bench b' :data {:paid (r2 cost) :note "the levers are set, but the server is busy running another dish: call cells_run in a moment"}}
                          (update (run-result r) :data assoc :paid (r2 cost))))))))))))

      "cells_undo"
      (with-dish ctx pic?
        (fn [b] (if-let [b' (rules/undo c b)]
                  {:bench b' :data {:undone true} :note "takes back the last change"}
                  {:error "nothing to undo: only the last lever change, within 5 seconds of dish time"})))

      "cells_scent"
      (if-let [pt (point args)]
        (if-not (in-dish? pt)
          (fail "that's outside the dish: it's the circle of radius 0.47 round (0.5, 0.5)")
          (with-dish ctx pic?
            (fn [b] (cond
                      (not= :live (:mode b)) {:error "the dish isn't running: rewind or start a new dish"}
                      (zero? (rules/scents-ready c b)) {:error "no scent drop ready: each comes back 2 seconds after you use it, so run the dish a little"}
                      :else {:bench (rules/scent c b pt) :data {:scent (mapv r3 pt)} :spot pt
                             :note (str "drops a scent at (" (r2 (first pt)) ", " (r2 (second pt)) ")")}))))
        (fail "x and y are needed, 0..1"))

      ("cells_add" "cells_transmute")
      (let [pt   (point args)
            ty   (cell-type (:type args))
            tool (if (= tool "cells_add") :add :turn)]
        (cond
          (nil? pt) (fail "x and y are needed, 0..1")
          (nil? ty) (fail "type must be 1, 2 or 3")
          (not (in-dish? pt)) (fail "that's outside the dish: it's the circle of radius 0.47 round (0.5, 0.5)")
          :else
          (with-dish ctx pic?
            (fn [b]
              (let [before (sim/live-count (:world b))
                    b'     (rules/use-tool c (assoc b :tool [tool ty]) pt)]
                (cond
                  b' {:bench b' :spot pt :data (cond-> {:type (inc ty) :at (mapv r3 pt)}
                                                 (= tool :add) (assoc :added (- (sim/live-count (:world b')) before)))
                      :note (str (if (= tool :add) "adds cells of type " "turns cells into type ") (inc ty)
                                 " at (" (r2 (first pt)) ", " (r2 (second pt)) ")")}
                  (not= :live (:mode b)) {:error "the dish isn't running: rewind or start a new dish"}
                  (not (pos? (rules/tool-left c b tool))) {:error (str "no " (name tool) " uses left on this dish")}
                  :else {:error (str "not enough energy: it costs " (rules/tool-cost c tool) " and you have "
                                     (r2 (:store b)))}))))))

      "cells_run"
      (let [secs (:seconds args)
            hs   (:herd args)
            herd (when (sequential? hs) (mapv #(when (map? %) (point %)) hs))]
        (cond
          (not (and (number? secs) (< 0 secs) (<= secs max-run-seconds)))
          (fail (str "seconds must be more than 0 and at most " max-run-seconds))
          (and (some? hs) (not (and (sequential? hs) (<= 1 (count hs) 3) (every? some? herd))))
          (fail "herd is one to three points, like [{\"x\": 0.33, \"y\": 0.5}]")
          (and herd (not (every? in-dish? herd)))
          (fail "a herd point is outside the dish: it's the circle of radius 0.47 round (0.5, 0.5)")
          :else
          (with-dish ctx pic?
            (fn [b]
              (if-not (= :live (:mode b))
                {:error (str "the dish isn't running (" (name (:mode b)) "): rewind or start a new dish")}
                (let [r (run-locked b secs (true? (:until_goal args)) herd)]
                  (if (= ::busy r)
                    {:error "the server is busy running another dish: try again in a few seconds"}
                    (run-result r))))))))

      "cells_rewind"
      (let [secs (:seconds args)]
        (if-not (and (number? secs) (<= 0 secs 10))
          (fail "seconds must be 0..10")
          (with-dish ctx pic?
            (fn [b]
              (let [fs (:frames b)]
                (if (empty? fs)
                  {:error "nothing to rewind to yet: run the dish first"}
                  (let [target (- (rules/clock b) secs)
                        i      (or (last (keep-indexed (fn [i f] (when (<= (:t f) (+ target 1e-9)) i)) fs)) 0)
                        b'     (rules/resume c (assoc b :mode :scrub :scrub i :noise? (true? (:noise args))))]
                    {:bench b' :data {:rewound_to (r2 (rules/clock b')) :noise (true? (:noise args))}
                     :note (str "rewinds to " (r2 (rules/clock b')) " s" (when (:noise args) ", nudging every cell a hair"))})))))))

      "cells_say"
      (let [text (str/trim (str (:text args)))]
        (cond
          (str/blank? text) (fail "text is needed")
          (> (count text) max-say) (fail (str "at most " max-say " characters"))
          :else (with-dish ctx (true? (:picture args))
                  (fn [b] (log! *id* "say" text (rules/clock b)) {:bench b :data {:said text}}))))

      ::unknown)))

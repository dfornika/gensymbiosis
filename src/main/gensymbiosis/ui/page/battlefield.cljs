(ns gensymbiosis.ui.page.battlefield
  "The server's robots, drawn: where they are comes from the server five
  times a second (gensymbiosis.battle/snapshot), and this page moves each
  one smoothly from where it was to where it is, in compiled code rather
  than the editable canvas program. Lasers, sparks and burning wrecks are
  drawn here too, from what the snapshot says happened.

  Zoomed in, each robot is its pixel sprite (built once from its genome,
  and again only when its parts or state change), with a mark in its
  faction's colour under its feet. Zoomed out, or in a big crowd, each is
  a dot in its faction's colour.

  The Tactical look draws the same battle as a display: the floor dimmed
  under a grid, each robot as the outline of its mecha
  (gensymbiosis.life.mecha) in its faction's colour, and target brackets
  on the picked and the infected."
  (:require ["pixi.js" :as pixi]
            [cljs.reader]
            [gensymbiosis.life.mecha :as mecha]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.sprites :as sprites]
            [gensymbiosis.ui.page.sound :as sound]
            [gensymbiosis.ui.page.textures :as textures]))

;; {:robots {id {:x0 :y0 :x1 :y1 :flags}} :looks {id look} :at ms
;;  :every ms :gates {id [x y]}}
(defonce !field (atom {:robots {} :looks {} :at 0 :every 200 :gates {}}))

;; Effects, each with :born (ms): shots, sparks (particles) and wrecks.
(defonce !fx (atom {:shots [] :sparks [] :wrecks []}))

;; The robots of your side you've picked to give orders to (ids).
(defonce !selected (atom #{}))

(def faction-names
  "By faction number, as gensymbiosis.battle/factions has them."
  places/ids)

(def faction-colours
  "Each faction's colour (gensymbiosis.life.places), then colours for
  factions that have none."
  (vec (take 8 (concat (map :colour places/places) places/other-colours (repeat 0xffffff)))))

(defn- faction-colour [i] (nth faction-colours (bit-and i 7)))

(defn- now [] (js/performance.now))

(defn- id-of [n] (str "h" n))

(def pilot-colour "Robots a player's agent drives glow this colour." 0x6ef3ff)

(defn piloted?
  "Is this robot driven by a player's agent (gensymbiosis.pilot)?"
  [flags]
  (pos? (bit-and flags 2048)))

(defn- flag-state [flags] (case (bit-and flags 3) 1 :I 2 :R :S))
(defn- flag-faction [flags] (bit-and (bit-shift-right flags 3) 7))

(defn- as-vec [x] (if (array? x) (js->clj x) (vec x)))

(defn receive!
  "A battle message from the server (decoded JSON as a Clojure map with
  string keys)."
  [m]
  (let [t      (now)
        flat   (as-vec (get m "robots"))
        looks  (try (cljs.reader/read-string (get m "looks")) (catch :default _ []))
        ;; Gates and builds come in thousandths, like the robots: here
        ;; they're kept as fractions of the world (0-1).
        gates  (into {} (map (fn [[k [x y]]] [k [(/ x 1000) (/ y 1000)]]))
                     (try (cljs.reader/read-string (get m "gates")) (catch :default _ {})))
        builds (mapv (fn [b] (let [[n x y & more] (as-vec b)] (into [n (/ x 1000) (/ y 1000)] more)))
                     (as-vec (get m "builds")))]
    (swap! !field
           (fn [{:keys [robots at] :as f}]
             (let [every (max 100 (min 500 (- t at)))
                   next  (persistent!
                          (reduce (fn [acc [n x y flags]]
                                    (let [id  (id-of n)
                                          x   (/ x 1000) y (/ y 1000)
                                          old (get robots id)
                                          ;; Where it is on screen now, so it
                                          ;; carries on from there.
                                          k   (if old (min 1 (/ (- t at) (:every f 200))) 1)
                                          ox  (if old (+ (:x0 old) (* k (- (:x1 old) (:x0 old)))) x)
                                          oy  (if old (+ (:y0 old) (* k (- (:y1 old) (:y0 old)))) y)]
                                      (assoc! acc id {:x0 ox :y0 oy :x1 x :y1 y :flags flags
                                                      :born (or (:born old) t)})))
                                  (transient {}) (partition 4 flat)))
                   ls    (reduce (fn [ls l] (assoc ls (:id l) l)) (:looks f) looks)]
               (assoc f :robots next :at t :every every :gates gates :env (get m "env")
                      :pilots (into {} (map (fn [[n nm]] [(id-of n) nm])) (partition 2 (as-vec (get m "pilots"))))
                      :builds builds
                      :gate-state (try (cljs.reader/read-string (get m "gate-state")) (catch :default _ {}))
                      :energy (get m "energy")
                      :rep-down (some-> (get m "rep-down") as-vec)
                      :battery (get m "battery")
                      :fog (get m "fog") :cols (get m "cols") :rows (get m "rows")
                      :looks (select-keys ls (keys next))))))
    ;; Picked robots that are gone (or out of sight) are no longer picked.
    (let [here (:robots @!field)]
      (when (some #(not (contains? here %)) @!selected)
        (swap! !selected #(into #{} (filter (fn [id] (contains? here id))) %))))
    (swap! !fx
           (fn [fx]
             (-> fx
                 (update :shots into (map (fn [s] (let [[x1 y1 x2 y2] (as-vec s)]
                                                    {:x1 (/ x1 1000) :y1 (/ y1 1000) :x2 (/ x2 1000) :y2 (/ y2 1000)
                                                     :born (+ t (rand-int 150))})))
                         (as-vec (get m "shots")))
                 (update :sparks into (mapcat (fn [s] (let [[x y] (as-vec s)]
                                                        (for [_ (range 5)]
                                                          {:x (/ x 1000) :y (/ y 1000) :born t
                                                           :vx (- (rand 0.16) 0.08) :vy (- (rand 0.12) 0.1)
                                                           :c (rand-nth [0xffffff 0xfff2a0 0xffb030])}))))
                         (as-vec (get m "sparks")))
                 (update :wrecks (fn [ws]
                                   (vec (take-last 80 (into ws (map (fn [w] (let [[x y hue fi] (as-vec w)]
                                                                              {:x (/ x 1000) :y (/ y 1000) :hue hue :fi fi
                                                                               :born t :seed (rand)})))
                                                                (as-vec (get m "wrecks"))))))))))
    (sound/battle-sounds! {:shots  (count (as-vec (get m "shots")))
                           :wrecks (count (as-vec (get m "wrecks")))
                           :robots (quot (count flat) 4)
                           :sick   (count (filter #(= :I (flag-state %)) (take-nth 4 (drop 3 flat))))})
    nil))

;; Gene cards the server sent, by robot id (gensymbiosis.world/gene-card),
;; for the profile card. A few at most: the last ones asked for.
(defonce !cards (atom {}))

(defn set-card! [id card]
  (swap! !cards (fn [cs] (into {} (take-last 4 (assoc (dissoc cs id) id card))))))

(defn reset-field!
  "Forget the robots (the canvas switched to another world)."
  []
  (reset! !field {:robots {} :looks {} :at 0 :every 200 :gates {}})
  (reset! !fx {:shots [] :sparks [] :wrecks []}))

(defn- where
  "Where robot `r` is now, 0-1 each way."
  [{:keys [x0 y0 x1 y1]} {:keys [at every]} t]
  (let [k (min 1 (max 0 (/ (- t at) every)))]
    [(+ x0 (* k (- x1 x0))) (+ y0 (* k (- y1 y0)))]))

;; A robot held under the pointer here: {:id :x :y}, drawn there, not
;; where the server last had it.
(defonce !held (atom nil))

(defn hold!
  "Draw robot `id` at x, y (0-1) until let go (nil id)."
  [id x y]
  (reset! !held (when id {:id id :x x :y y})))

(defn- where-now [id r f t]
  (let [h @!held]
    (if (and h (= id (:id h))) [(:x h) (:y h)] (where r f t))))

(defn position
  "Where robot `id` is now, 0-1 each way, or nil."
  [id]
  (let [f @!field]
    (when-let [r (get-in f [:robots id])]
      (where-now id r f (now)))))

(defn positions
  "Every robot's position now, 0-1 each way: [[id x y] ...]."
  []
  (let [f @!field t (now)]
    (for [[id r] (:robots f)] (into [id] (where-now id r f t)))))

(defn count-robots [] (count (:robots @!field)))

(defn piloted-positions
  "Where the robots players' agents drive are now, 0-1 each way:
  [[id x y] ...]."
  []
  (let [f @!field t (now)]
    (for [[id r] (:robots f) :when (piloted? (:flags r))]
      (into [id] (where-now id r f t)))))

(defn mine-in
  "Ids of robots of faction number `side` inside the box [x0 y0 x1 y1]
  (0-1, any corners)."
  [side [x0 y0 x1 y1]]
  (let [f @!field t (now)
        [ax bx] (sort [x0 x1]) [ay by] (sort [y0 y1])]
    (set (for [[id r] (:robots f)
               :when (= side (flag-faction (:flags r)))
               :let [[x y] (where-now id r f t)]
               :when (and (<= ax x bx) (<= ay y by))]
           id))))

(defn middle-of
  "The middle of robots `ids` (0-1), or nil if none are here."
  [ids]
  (let [ps (keep position ids)]
    (when (seq ps)
      [(/ (reduce + (map first ps)) (count ps)) (/ (reduce + (map second ps)) (count ps))])))

(defn organism
  "Robot `id` as an organism map, for its profile, or nil if it's gone."
  [id]
  (let [f @!field]
    (when-let [r (get-in f [:robots id])]
      (let [l (get-in f [:looks id])]
        (cond-> {:id id :kind :host :state (flag-state (:flags r))
                 :faction (get faction-names (flag-faction (:flags r)) "stranger")}
          l (merge (select-keys l [:name :genome :hue :parent :age :energy])))))))

(defn pick
  "The robot nearest world point x, y (pixels in a world `width` by
  `height`), within `radius` pixels, or nil."
  [{:keys [x y width height]} radius]
  (let [f @!field t (now)]
    (->> (:robots f)
         (keep (fn [[id r]]
                 (when (get-in f [:looks id])
                  (let [[rx ry] (where-now id r f t)
                       d (js/Math.hypot (- x (* width rx)) (- y (* height ry)))]
                   (when (< d radius) [d id])))))
         (sort-by first)
         first
         second)))

;; ---------------------------------------------------------------------------
;; Drawing

;; Textures of robots, by [id state parts]: made once, destroyed once the
;; robot is gone.
(defonce !robot-textures (atom {}))

(defn- colour-hue
  "The hue (0-360) of a 0xrrggbb colour."
  [c]
  (let [r (/ (bit-and (bit-shift-right c 16) 255) 255) g (/ (bit-and (bit-shift-right c 8) 255) 255) b (/ (bit-and c 255) 255)
        mx (max r g b) mn (min r g b) d (- mx mn)]
    (if (zero? d)
      0
      (mod (* 60 (cond (= mx r) (mod (/ (- g b) d) 6)
                       (= mx g) (+ 2 (/ (- b r) d))
                       :else    (+ 4 (/ (- r g) d))))
           360))))

(def ^:private faction-hues (mapv colour-hue faction-colours))

(defn- robot-hue
  "A robot is painted in its faction's colour, the same as its dot when
  zoomed out, with its lineage's hue nudging it a little either way so
  families still differ."
  [fi look]
  (+ (nth faction-hues (bit-and fi 7)) (- (mod (or (:hue look) 0) 24) 12)))

;; ---------------------------------------------------------------------------
;; The Tactical look

(def tactical-key "gensymbiosis-tactical")

(defonce !tactical
  ;; The default look: on unless this browser turned it off.
  (atom (not= "off" (try (.getItem js/localStorage tactical-key) (catch :default _ nil)))))

(defn set-tactical!
  "Draw the battle as a tactical display (true) or in pixels."
  [on?]
  (reset! !tactical (boolean on?))
  (try (.setItem js/localStorage tactical-key (if on? "on" "off")) (catch :default _ nil)))

;; Each robot's outline, as flat arrays of points one unit tall:
;; {[id parts] [#js [x y x y ...] ...]}.
(defonce ^:private !glyphs (atom {}))

(defn- glyph [id look]
  (let [k [id (:parts look)]]
    (or (get @!glyphs k)
        (let [polys (mapv (fn [pts] (clj->js (mapcat identity pts)))
                          (mecha/silhouette (mecha/plan (vec (:genome look)) (:parts look)) 1))]
          (when (> (count @!glyphs) 3000) (reset! !glyphs {}))
          (swap! !glyphs assoc k polys)
          polys))))

(def tactical-amber 0xffa31a)
(def tactical-green 0x3dff9a)

(defn- arc!
  "An arc around cx, cy from angle a0 to a1, as its own path. Not moveTo
  then .arc: PixiJS's arc starts on the point the moveTo left, and a
  repeated point is a zero-length side whose corners come out NaN, which
  some phone GPUs draw as long lines to the world's corner."
  [^js g cx cy r a0 a1]
  (let [n (max 6 (js/Math.ceil (* 12 (/ (js/Math.abs (- a1 a0)) js/Math.PI))))
        at (fn [k] (let [a (+ a0 (* (- a1 a0) (/ k n)))]
                     [(+ cx (* r (Math/cos a))) (+ cy (* r (Math/sin a)))]))
        [x0 y0] (at 0)]
    (.moveTo g x0 y0)
    (doseq [k (range 1 (inc n))]
      (let [[x y] (at k)] (.lineTo g x y)))
    g))

(defn- line!
  "A straight line from a to b, left out when it has no length (see arc!)."
  [^js g ax ay bx by style]
  (when (> (js/Math.hypot (- bx ax) (- by ay)) 1e-6)
    (-> g (.moveTo ax ay) (.lineTo bx by) (.stroke style))))

(defn- brackets!
  "Target brackets, corners only, around sx, sy, `r` out."
  [^js g sx sy r width colour alpha]
  (let [l (* 0.45 r)]
    (doseq [[dx dy] [[-1 -1] [1 -1] [1 1] [-1 1]]
            :let [cx (+ sx (* dx r)) cy (+ sy (* dy r))]]
      (-> g (.moveTo (- cx (* dx l)) cy) (.lineTo cx cy) (.lineTo cx (- cy (* dy l)))))
    (.stroke g #js {:width width :color colour :alpha alpha})))

(defn grid-lines
  "The grid's lines across one axis, as [world-position major?] pairs, for
  a view that puts world 0 at screen `o` and scales by `zoom` (screen
  pixels per world pixel), showing screen 0 to `span`, on a world `size`
  long. Lines are never closer than 12 screen pixels (each level of the
  grid is 4 of the one below), every fourth is a major line, and each
  sits on the middle of a whole `px` screen pixel so it stays one pixel
  wide and sharp instead of shimmering into a plaid when zoomed."
  [o zoom span size px]
  (let [step  (loop [s 16] (if (< (* s zoom) 12) (recur (* 4 s)) s))
        from  (max 0 (js/Math.ceil (/ (- o) zoom step)))
        to    (min (js/Math.floor (/ size step)) (js/Math.floor (/ (- span o) zoom step)))
        snap  (fn [wx] (let [sx (+ o (* zoom wx))
                             sx (+ (* px (js/Math.floor (/ sx px))) (* 0.5 px))]
                         (/ (- sx o) zoom)))]
    {:step step
     :lines (vec (for [i (range from (inc to))] [(snap (* i step)) (zero? (mod i 4))]))}))

(declare floor!)

(defn- draw-tactical-floor!
  "The floor dimmed, under a faint green grid and an amber frame, in its
  own Graphics `g`, redrawn only when the view moves. The grid is laid
  out in screen pixels (see `grid-lines`); the minor lines fade in as
  they spread apart."
  [^js g ww wh px zoom {:keys [ox oy sw sh] :as view}]
  (let [k [ww wh px zoom ox oy sw sh]]
    (when-not (= k (.-gsKey g))
      (set! (.-gsKey g) k)
      (.clear g)
      (floor! g ww wh px zoom view))))

(defn- floor! [^js g ww wh px zoom {:keys [ox oy sw sh]}]
  (-> g (.rect 0 0 ww wh) (.fill #js {:color 0x02060a :alpha 0.62}))
  (let [{xs :lines step :step} (grid-lines ox zoom sw ww px)
        {ys :lines}            (grid-lines oy zoom sh wh px)
        spread (* step zoom)
        minor  (* 0.11 (min 1 (/ (- spread 12) 36)))
        width  (/ px zoom)
        draw   (fn [major? alpha]
                 (when (pos? alpha)
                   (doseq [[x m] xs :when (= m major?)] (.moveTo g x 0) (.lineTo g x wh))
                   (doseq [[y m] ys :when (= m major?)] (.moveTo g 0 y) (.lineTo g ww y))
                   (.stroke g #js {:width width :color tactical-green :alpha alpha})))]
    (draw false minor)
    (draw true 0.16))
  (-> g (.rect 0 0 ww wh) (.stroke #js {:width (* 2 (/ px zoom)) :color tactical-amber :alpha 0.55})))

;; Tactical shapes drawn once and shared: each robot is a Graphics that
;; points at the context for its outline, colours and line width, so a
;; frame moves them instead of building every outline again (PixiJS
;; triangulates a Graphics each time it changes, which was most of a
;; Tactical frame). {key GraphicsContext}
(defonce ^:private !contexts (atom {}))

(defn- width-step
  "A line width, in a shape's own units, rounded to a quarter of a power
  of two so that zooming reuses a handful of contexts."
  [w]
  (js/Math.pow 2 (/ (js/Math.round (* 4 (js/Math.log2 w))) 4)))

(defn- context-for
  "The shared GraphicsContext for key `k`, made by (make ctx) the first
  time."
  [k make]
  (or (get @!contexts k)
      (let [^js ctx (pixi/GraphicsContext.)]
        (set! (.-batchMode ctx) "batch")
        (make ctx)
        (when (> (count @!contexts) 4000)
          (doseq [^js c (vals @!contexts)] (.destroy c))
          (reset! !contexts {}))
        (swap! !contexts assoc k ctx)
        ctx)))

(defn- outline-context
  "A robot's outline, one unit tall, centred on 0, 0: dark inside, side
  colour `c` around, `w` wide, with its eye a dot of colour `eye`."
  [id look c eye w]
  (context-for [:outline id (:parts look) c eye w]
               (fn [^js ctx]
                 (doseq [pts (glyph id look)]
                   (-> ctx (.poly pts true)
                       (.fill #js {:color 0x05030c :alpha 0.8})
                       (.stroke #js {:width w :color c :alpha 0.95})))
                 (let [e (/ 1 sprites/h)]
                   (-> ctx (.rect (- e) -0.36 (* 2 e) e) (.fill #js {:color eye :alpha 0.95}))))))

(defn- diamond-context
  "A robot zoomed out: a diamond one unit out, side colour `c` around."
  [c w]
  (context-for [:diamond c w]
               (fn [^js ctx]
                 (-> ctx (.moveTo 0 -1) (.lineTo 1 0) (.lineTo 0 1) (.lineTo -1 0) (.closePath)
                     (.fill #js {:color 0x05030c :alpha 0.85})
                     (.stroke #js {:width w :color c :alpha 0.95})))))

(defn- place-shape!
  "The `i`th Graphics in container `tac` (made the first time), showing
  `ctx` at sx, sy, `k` big, mirrored with `flip?`."
  [^js tac i ^js ctx sx sy k flip?]
  (let [^js g (or (aget (.-children tac) i)
                  (let [g (pixi/Graphics. ctx)] (.addChild tac g) g))]
    (when-not (identical? ctx (.-context g)) (set! (.-context g) ctx))
    (set! (.-visible g) true)
    (.set (.-position g) sx sy)
    (.set (.-scale g) (if flip? (- k) k) k)))

(defn- draw-tactical-robot!
  "Robot `id` as its outline: dark inside, its faction's colour around,
  its eyes a dot of its state's colour; zoomed out, a small diamond. The
  shape goes in `tac` (the `i`th of its Graphics), what changes from
  frame to frame (brackets, health) in `over`."
  [^js tac i ^js over id look flags sx sy px zoom dots? picked?]
  (let [fi     (flag-faction flags)
        c      (faction-colour fi)
        sick?  (= 1 (bit-and flags 3))
        state  (flag-state flags)
        eye    (case state :I 0xff3b3b :R 0x4fb4ff 0x7dffb0)
        health (bit-and (bit-shift-right flags 7) 3)
        line   (max (* 0.6 px) (/ 1 zoom))]
    (if (or dots? (nil? look))
      (let [r (* px 2.6)]
        (place-shape! tac i (diamond-context c (width-step (/ line r))) sx sy r false)
        (when (or picked? sick?)
          (brackets! over sx sy (* 2.2 r) line (if sick? 0xff3b3b tactical-amber) 0.9)))
      (let [k     (* px sprites/h)
            flip? (pos? (bit-and flags 64))]
        (place-shape! tac i (outline-context id look c eye (width-step (/ line k))) sx sy k flip?)
        (when (or picked? sick?)
          (brackets! over sx sy (* 0.62 k) line (if sick? 0xff3b3b tactical-amber) (if sick? (+ 0.5 (* 0.5 (js/Math.sin (* 0.01 (now))))) 0.9)))
        (when (< health 3)
          (doseq [j (range 4)]
            (-> over (.rect (+ (- sx (* 0.3 k)) (* j 0.16 k)) (- sy (* 0.62 k)) (* 0.13 k) px)
                (.fill #js {:color (if (< j (inc health)) (if (< health 2) 0xff3b3b tactical-green) 0x203028) :alpha 0.9}))))))))

;; For the browser tests: this many copies of the robots on show, drawn
;; as well, to see how the canvas copes with a crowd. {:n :robots :looks}
(defonce !crowd (atom nil))

(defn crowd!
  "Draw `n` extra copies of the robots now on show, scattered (0: none)."
  [n]
  (let [f @!field
        ids (vec (keys (:robots f)))]
    (reset! !crowd
            (when (and (pos? n) (seq ids))
              (let [extra (for [j (range n)
                                :let [src (nth ids (mod j (count ids)))
                                      r   (get-in f [:robots src])
                                      x   (rand) y (rand)]]
                            [(str "crowd" j) (assoc r :x0 x :x1 x :y0 y :y1 y) (get-in f [:looks src])])]
                {:robots (into {} (map (fn [[id r]] [id r])) extra)
                 :looks  (into {} (keep (fn [[id _ l]] (when l [id l]))) extra)})))))

(defn- robot-texture [id look state fi]
  (let [k [id state (:parts look) fi]]
    (or (get @!robot-textures k)
        (let [t (textures/make-texture (sprites/robot (vec (:genome look)) (:parts look) (robot-hue fi look) state))]
          (swap! !robot-textures assoc k t)
          t))))

(defn- prune-textures! [ids]
  (let [ids (set ids)]
    (swap! !robot-textures
           (fn [m]
             (reduce (fn [m [[id :as k] ^js t]]
                       (if (ids id) m (do (.destroy t true) (dissoc m k))))
                     m m)))))

;; Driven robots leave a short trail: {id [[x y ms] ...]}, newest last.
(defonce ^:private !trails (atom {}))

(def ^:private trail-ms 1400)

(defn- trail! [id x y t]
  (swap! !trails update id
         (fn [ps]
           (let [ps (filterv #(< (- t (nth % 2)) trail-ms) (or ps []))
                 [lx ly] (peek ps)]
             (if (and lx (< (js/Math.hypot (- x lx) (- y ly)) 0.002)) ps (conj ps [x y t]))))))

(defn- draw-trail! [^js g ps t ww wh px]
  (doseq [[[x1 y1 t1] [x2 y2]] (partition 2 1 ps)]
    (let [a (max 0 (- 1 (/ (- t t1) trail-ms)))]
      (line! g (* x1 ww) (* y1 wh) (* x2 ww) (* y2 wh)
             #js {:width (* 2 px) :color pilot-colour :alpha (* 0.6 a)}))))

(defn- label!
  "The `i`th name label in `labels` (a Container), made the first time."
  [^js labels i]
  (or (aget (.-children labels) i)
      (let [^js tx (pixi/Text. #js {:text ""
                                    :style #js {:fontFamily "monospace" :fontSize 24 :fontWeight "bold"
                                                :fill pilot-colour :stroke #js {:color 0x05030c :width 5}}})]
        (.set (.-anchor tx) 0.5 1)
        (.addChild labels tx)
        tx)))

(def ^:private wind 0.012)

(defn- draw-wreck!
  "A wreck: a dark heap that burns for a few seconds, smokes, then drifts
  off on the wind and fades."
  [^js g {:keys [x y fi seed born]} t ww wh px]
  (let [age   (/ (- t born) 1000)
        blow  (max 0 (- age 7))
        x     (+ x (* wind blow blow) (* 0.002 (js/Math.sin (* 3 (+ age (* 10 seed))))))
        y     (- y (* 0.004 blow))
        fade  (max 0 (- 1 (/ blow 6)))
        cx    (js/Math.round (/ (* x ww) px))
        cy    (js/Math.round (/ (* y wh) px))
        r     (fn [dx dy w h c a] (-> g (.rect (* px (+ cx dx)) (* px (+ cy dy)) (* px w) (* px h))
                                      (.fill #js {:color c :alpha (* fade a)})))]
    (when (pos? fade)
      ;; The heap, with a glint of its faction's colour.
      (r -3 0 7 2 0x2a2a30 1)
      (r -2 -1 4 1 0x3c3c46 1)
      (r (if (> seed 0.5) 1 -2) -1 1 1 (faction-colour fi) 0.8)
      (cond
        (< age 4)                       ; burning
        (let [flick (fn [i] (js/Math.sin (+ (* 17 age) (* 5 i) (* 9 seed))))]
          (doseq [i (range 3)]
            (let [h (+ 2 (js/Math.round (* 1.5 (+ 1 (flick i)))))]
              (r (- i 1) (- -1 h) 1 h 0xff6a1a 0.9)
              (r (- i 1) (- -1 (js/Math.round (* 0.6 h))) 1 1 0xffe066 1))))
        :else                           ; smoking
        (doseq [i (range 2)]
          (let [s   (mod (+ age (* i 0.8)) 1.6)
                sx  (+ cx (js/Math.round (* 4 s (+ 0.5 seed))))
                sy  (- cy 2 (js/Math.round (* 6 s)))]
            (-> g (.rect (* px sx) (* px sy) (* px 2) (* px 2))
                (.fill #js {:color 0x6a6a72 :alpha (* fade 0.5 (- 1 (/ s 1.6)))}))))))))

(defn- draw-gate!
  "A gate end: a dark throat with a turning ring of pixels in the colour
  of the world it leads to, so a gate reads at a glance by where it
  goes, and a spark in the colour of the side whose gate it is. Under
  it, its power (blue; only at the side's own end) and its health; a
  closed end's ring stands still and grey, with a bar across it. `state`
  is [power health open? side to] (0-100), or nil."
  [^js g ^js over [x y] t ww wh px state]
  (let [cx (* x ww) cy (* y wh) r (* px 16)
        [power health open? fi to] state
        open? (or (nil? state) open?)
        fi    (or fi 6)
        dest  (let [i (.indexOf (clj->js faction-names) to)] (if (neg? i) 6 i))
        c  (if open? (faction-colour (if to dest fi)) 0x5a5c66)]
    ;; A wormhole: a glow in the far world's colour, a dark throat, and
    ;; two rings of pixels turning opposite ways.
    (when open?
      (-> over (.circle cx cy (* 1.5 r)) (.fill #js {:color c :alpha (+ 0.1 (* 0.05 (js/Math.sin (* 2 t))))}))
      (-> over (.circle cx cy (* 1.1 r)) (.stroke #js {:width (* 2 px) :color c :alpha 0.5})))
    (-> g (.circle cx cy r) (.fill #js {:color 0x05030c :alpha 0.9}))
    (-> g (.circle cx cy (* 0.55 r)) (.fill #js {:color c :alpha (if open? 0.18 0.06)}))
    (doseq [[n k dir] [[16 1.0 1] [10 0.6 -1]]]
      (dotimes [i n]
        (let [a (+ (if open? (* dir 1.6 t) 0) (* i (/ (* 2 js/Math.PI) n)))
              rr (* r k (if open? (+ 0.85 (* 0.1 (js/Math.sin (+ (* 3 t) i)))) 0.85))]
          (-> g (.rect (- (+ cx (* rr (js/Math.cos a))) px) (- (+ cy (* rr (js/Math.sin a))) px) (* 2 px) (* 2 px))
              (.fill #js {:color c :alpha (if (even? i) 1 0.55)})))))
    (when (and open? to)
      (-> g (.rect (- cx (* 2 px)) (- cy (* 2 px)) (* 4 px) (* 4 px)) (.fill #js {:color (faction-colour fi)})))
    (when-not open?
      (-> g (.rect (- cx r) (- cy px) (* 2 r) (* 2 px)) (.fill #js {:color 0xff4a3a :alpha 0.85})))
    (when state
      (let [w (* 2 r) bx (- cx r) by (+ cy r (* 3 px)) h (* 2 px)
            bars (if (number? power) 2 1)
            hy (if (number? power) (+ by h px) by)]
        (-> over (.rect (- bx px) (- by px) (+ w (* 2 px)) (+ (* bars h) (* (inc bars) px))) (.fill #js {:color 0x05030c :alpha 0.7}))
        (when (number? power)
          (-> over (.rect bx by (* w (/ power 100)) h) (.fill #js {:color 0x4cc3ff})))
        (-> over (.rect bx hy (* w (/ (or health 0) 100)) h)
            (.fill #js {:color (cond (< health 34) 0xff4a3a (< health 67) 0xffc040 :else 0x6ee36e)}))))))

(defn- gate-label!
  "The `i`th gate label in `gate-labels` (a Container), made the first
  time."
  [^js gate-labels i]
  (or (aget (.-children gate-labels) i)
      (let [^js tx (pixi/Text. #js {:text ""
                                    :style #js {:fontFamily "monospace" :fontSize 24 :fontWeight "bold"
                                                :fill 0xffffff :stroke #js {:color 0x05030c :width 5}}})]
        (.set (.-anchor tx) 0.5 1)
        (.addChild gate-labels tx)
        tx)))

(def ^:private enemy-red 0xff3b30)

(defn- draw-gate-mark!
  "Whose gate this is, drawn over the fog so it reads at any zoom: your
  own side's gates with an arrow pointing out through them, in the
  colour of the world they lead to (so the whole gate reads as where it
  goes), and anyone else's in red warning brackets. Returns the label to
  show over it, [text colour], or nil."
  [^js g [x y] ts ww wh px zoom me state]
  (let [[_ _ open? fi to] state]
    (when (and me fi (< fi 6))
      (let [cx (* x ww) cy (* y wh) r (* px 16)
            lw (max px (/ 2 zoom))]
        (if (= fi me)
          (let [c  (or (:colour (places/by-id to)) (faction-colour me))
                a  (if open? 0.95 0.5)
                ;; A chevron above the ring, pointing up and out.
                ay (- cy r (* 6 px) (* 2 px (js/Math.sin (* 3 ts))))
                s  (max (* 5 px) (/ 9 zoom))]
            (-> g (.circle cx cy (* 1.25 r)) (.stroke #js {:width lw :color c :alpha (* 0.8 a)}))
            (-> g (.moveTo (- cx s) ay) (.lineTo cx (- ay s)) (.lineTo (+ cx s) ay)
                (.stroke #js {:width (* 1.5 lw) :color c :alpha a}))
            (-> g (.moveTo cx (- ay s)) (.lineTo cx (+ ay s))
                (.stroke #js {:width (* 1.5 lw) :color c :alpha a}))
            ;; The far end of your gate on someone else's world is your
            ;; way home. The label is in the colour of where it goes.
            [(if (= to (nth faction-names me nil))
               "\u21a9 Home"
               (str "\u2192 " (places/name-of to)))
             c])
          (let [b  (* 1.5 r)
                k  (* 0.55 b)
                a  (+ 0.65 (* 0.3 (js/Math.sin (* 4 ts))))]
            (doseq [[sx sy] [[-1 -1] [1 -1] [1 1] [-1 1]]]
              (let [px* (+ cx (* sx b)) py* (+ cy (* sy b))]
                (-> g (.moveTo (- px* (* sx k)) py*) (.lineTo px* py*) (.lineTo px* (- py* (* sy k)))
                    (.stroke #js {:width (* 1.5 lw) :color enemy-red :alpha a}))))
            [(str (places/name-of (nth faction-names fi "")) " gate") enemy-red]))))))

(defn own-gates
  "Side `fi`'s own gate ends on the world shown (the ones it can charge):
  [[to [power health open?]] ...]."
  [fi]
  (let [{:keys [gate-state]} @!field]
    (for [[_ [power health open? side to]] gate-state
          :when (and (= side fi) (number? power))]
      [to [power health open?]])))

(defn home-gate?
  "Is there an open way home here for side `fi`, whose own planet is
  `home`: the far end of its gate on this world?"
  [fi home]
  (let [{:keys [gate-state]} @!field]
    (boolean (some (fn [[_ [_ _ open? side to]]] (and (= side fi) (= to home) open?)) gate-state))))

(defn own-gate-near
  "The world that side `fi`'s gate end nearest x, y (0-1) leads to, if
  one of its near ends is close."
  [fi x y]
  (let [{:keys [gates gate-state]} @!field]
    (some->> gates
             (keep (fn [[id [gx gy]]]
                     (let [[power _ _ side to] (get gate-state id)]
                       (when (and (= side fi) (number? power))
                         [to (js/Math.hypot (* 1.5 (- x gx)) (- y gy))]))))
             (filter #(< (second %) 0.07))
             (sort-by second)
             ffirst)))

(defonce ^{:doc "Your gate end being dragged to a new spot: {:id :moved?
  :at [x y]} (0-1), or nil (gensymbiosis.ui.page.engine/grab-gate!)."}
  !gate-drag (atom nil))

(defn movable-gate-near
  "The id of side `fi`'s gate end near x, y (0-1) that it can move: a
  near end on its own planet, or the far end of its gate on someone
  else's, but not its gate to the station (gensymbiosis.battle/move-gate)."
  [fi x y]
  (let [{:keys [gates gate-state env]} @!field]
    (when (and fi (not= "home" env))
      (some->> gates
               (keep (fn [[id [gx gy]]]
                       (let [[power _ _ side to] (get gate-state id)]
                         (when (and (= side fi) (not (and (number? power) (= "home" to))))
                           [id (js/Math.hypot (* 1.5 (- x gx)) (- y gy))]))))
               (filter #(< (second %) 0.045))
               (sort-by second)
               ffirst))))

(defonce ^:private !pruned (atom 0))

(def fog-alpha
  "How dark each fog level is (gensymbiosis.sight): in sight, fading, dark."
  [0 0.3 0.48 0.62 0.78])

;; The fog as drawn: a canvas one pixel per cell, the texture over it and
;; the string it was last drawn from.
(defonce ^:private !fog (atom nil))

(defn own-build-near
  "The id of side `fi`'s build nearest x, y (0-1), if one is close."
  [fi x y]
  (some->> (:builds @!field)
           (filter (fn [[_ _ _ _ f]] (= f fi)))
           (map (fn [[n bx by]] [n (js/Math.hypot (* 1.5 (- x bx)) (- y by))]))
           (filter #(< (second %) 0.05))
           (sort-by second)
           ffirst
           (str "b")))

(defn energy-here
  "What side `fi` could spend on building here, as the server last said:
  its robots' energy, and its battery on its own world."
  [fi]
  (let [{e :energy b :battery env :env} @!field]
    (when (and fi e)
      (+ (get e (str fi) 0)
         (if (= env (nth faction-names fi nil)) (or b 0) 0)))))

(def replicator-radius
  "A Replicator's size, in heights (gensymbiosis.contest)."
  0.045)

(defn- hexagon [^js g cx cy r]
  (.poly g (clj->js (mapcat (fn [k] (let [a (+ (/ Math/PI 6) (* k (/ Math/PI 3)))]
                                      [(+ cx (* r (Math/cos a))) (+ cy (* r (Math/sin a)))]))
                            (range 6)))))

(defn- draw-replicator!
  "A planet's Replicator, at sx, sy (pixels): a hexagonal core in its
  side's colour that pulses, its health as a ring of six segments."
  [^js g sx sy c health ts wh px]
  (let [r     (* replicator-radius wh)
        pulse (+ 0.55 (* 0.25 (Math/sin (* 3 ts))))]
    (-> g (hexagon sx sy r) (.fill #js {:color 0x11131c :alpha 0.92}))
    (-> g (hexagon sx sy r) (.stroke #js {:width (* 1.5 px) :color c}))
    (-> g (hexagon sx sy (* 0.62 r)) (.stroke #js {:width px :color c :alpha 0.6}))
    (-> g (.circle sx sy (* 0.3 r)) (.fill #js {:color c :alpha pulse}))
    ;; Health: one segment per sixth, lit while it lasts.
    (doseq [k (range 6)
            :let [a0 (+ (- (/ Math/PI 2)) (* k (/ Math/PI 3)) 0.08)
                  a1 (+ a0 (/ Math/PI 3) -0.16)
                  lit? (< k (Math/ceil (* 6 (/ (inc health) 4))))]]
      (-> g (arc! sx sy (* 1.18 r) a0 a1)
          (.stroke #js {:width (* 2 px) :color (if lit? (if (< health 2) 0xff4a3a c) 0x2a2c36)})))))

(defn- draw-replicator-down!
  "Where a shot-down Replicator stood: a dashed outline that fills in as
  it rebuilds (`left` of `total` seconds to go)."
  [^js g ww wh px [left total]]
  (let [sx (* 0.5 ww) sy (* 0.5 wh) r (* replicator-radius wh)
        done (- 1 (/ left (max 1 total)))]
    (doseq [k (range 12)
            :let [a0 (* k (/ Math/PI 6)) a1 (+ a0 (/ Math/PI 12))]]
      (-> g (arc! sx sy r a0 a1)
          (.stroke #js {:width px :color 0xff4a3a :alpha 0.8})))
    (when (pos? done)
      (-> g (arc! sx sy (* 0.7 r) (- (/ Math/PI 2)) (+ (- (/ Math/PI 2)) (* 2 Math/PI done)))
          (.stroke #js {:width (* 2 px) :color 0xffc040 :alpha 0.9})))))

(defn- draw-build!
  "A turret, a wall or a Replicator of faction `fi`, at x, y (0-1), worn
  down to health 0-3."
  [^js g [_ x y kind fi health] ts ww wh px]
  (let [sx (* x ww) sy (* y wh)
        c  (faction-colour fi)]
    (cond
      (= 2 kind) (draw-replicator! g sx sy c health ts wh px)
      (= 1 kind)
      ;; A wall: a block of stone with its side's stripe.
      (let [s (* 5 px)]
        (-> g (.rect (- sx s) (- sy s) (* 2 s) (* 2 s)) (.fill #js {:color 0x5a5c66}))
        (-> g (.rect (- sx s) (- sy s) (* 2 s) (* 2 px)) (.fill #js {:color 0x8a8c96}))
        (-> g (.rect (- sx s) (+ sy (- s (* 2 px))) (* 2 s) (* 2 px)) (.fill #js {:color c :alpha 0.9}))
        (when (< health 2)
          (-> g (.moveTo (- sx (* 2 px)) (- sy s)) (.lineTo (+ sx px) sy) (.lineTo (- sx px) (+ sy (* 2 px)))
              (.stroke #js {:width px :color 0x2a2a30}))))
      ;; A turret: a base, a dome in its side's colour, a blinking light.
      :else
      (let [s (* 4 px)]
        (-> g (.rect (- sx (* 1.25 s)) (- sy (* 0.25 s)) (* 2.5 s) (* 1.5 s)) (.fill #js {:color 0x3a3c46}))
        (-> g (.circle sx (- sy (* 0.25 s)) s) (.fill #js {:color c}))
        (-> g (.rect (- sx (* 0.5 px)) (- sy (* 2 s)) px (* 1.5 s)) (.fill #js {:color 0xd8dae0}))
        (-> g (.rect (- sx px) (- sy (* 2.2 s)) (* 2 px) (* 2 px))
            (.fill #js {:color (if (< (mod ts 1.2) 0.3) 0xff4040 0x401010)}))))
    (when (and (< health 3) (not= 2 kind))
      (let [w (* 10 px)]
        (-> g (.rect (- sx (* 0.5 w)) (+ sy (* 6 px)) w px) (.fill #js {:color 0x300000 :alpha 0.8}))
        (-> g (.rect (- sx (* 0.5 w)) (+ sy (* 6 px)) (* w (/ (inc health) 4)) px)
            (.fill #js {:color (if (< health 2) 0xff4a3a 0xffc040)}))))))

(defn draw-fog!
  "The fog of war over the world (sprite `s`, ww by wh pixels): a canvas a
  pixel per cell, stretched smoothly so the edges are soft. Hidden when
  this page plays no side (the snapshot has no fog)."
  [^js s ww wh]
  (let [{:keys [fog cols rows]} @!field]
    (if-not (and (string? fog) (pos? cols) (= (count fog) (* cols rows)))
      (set! (.-visible s) false)
      (let [{:keys [^js canvas ^js tex drawn]}
            (or (let [f @!fog] (when (and f (= cols (.-width (:canvas f))) (= rows (.-height (:canvas f)))) f))
                (let [^js c (js/document.createElement "canvas")
                      _ (set! (.-width c) cols)
                      _ (set! (.-height c) rows)
                      t (pixi/Texture.from c)]
                  (set! (.. t -source -scaleMode) "linear")
                  (reset! !fog {:canvas c :tex t :drawn nil})))]
        (when (not= fog drawn)
          (let [ctx (.getContext canvas "2d")
                img (.createImageData ctx cols rows)
                d   (.-data img)]
            (dotimes [k (* cols rows)]
              (let [lvl (- (.charCodeAt fog k) 48)
                    o   (* 4 k)]
                (aset d o 5) (aset d (+ o 1) 6) (aset d (+ o 2) 18)
                (aset d (+ o 3) (js/Math.round (* 255 (nth fog-alpha lvl 0.78))))))
            (.putImageData ctx img 0 0)
            (.update (.-source tex))
            (swap! !fog assoc :drawn fog)))
        (set! (.-texture s) tex)
        (set! (.-visible s) true)
        (set! (.-x s) 0) (set! (.-y s) 0)
        (set! (.-width s) ww) (set! (.-height s) wh)))))

(defn draw!
  "Draw the robots and effects: `under` (Graphics, below the robots),
  `layer` (a Container of Sprites, reused), `over` (Graphics, on top, for
  lasers and sparks), and in the options `labels` (a Container of the
  names over driven robots). ww, wh: the world's size in pixels; px: canvas
  pixel size; zoom: the view's zoom."
  [^js under ^js layer ^js over {:keys [ww wh px zoom ^js labels view ^js marks ^js gate-labels me ^js tac ^js floor]}]
  (let [t     (now)
        ts    (/ t 1000)
        f     (let [f @!field]
                (if-let [c @!crowd]
                  (-> f (update :robots merge (:robots c)) (update :looks merge (:looks c)))
                  f))
        tac?  @!tactical
        fx    (swap! !fx (fn [fx]
                           (-> fx
                               (update :shots (fn [ss] (filterv #(< (- t (:born %)) 260) ss)))
                               (update :sparks (fn [ss] (filterv #(< (- t (:born %)) 400) ss)))
                               (update :wrecks (fn [ws] (filterv #(< (- t (:born %)) 13000) ws))))))
        n     (count (:robots f))
        dots? (or (< zoom 0.9) (and (> n 180) (< zoom 1.4)))
        kids  (.-children layer)
        i     (volatile! 0)
        li    (volatile! 0)
        ti    (volatile! 0)
        pilots (:pilots f)
        sel   @!selected]
    (.clear under)
    (.clear over)
    (when floor
      (set! (.-visible floor) (boolean tac?))
      (when tac? (draw-tactical-floor! floor ww wh px zoom view)))
    (let [{:keys [id at]} @!gate-drag
          ;; A gate end you're dragging is drawn where your finger is.
          gates (cond-> (:gates f) (and at (contains? (:gates f) id)) (assoc id at))]
    (doseq [[gid p] gates]
      (draw-gate! under over p ts ww wh px (get-in f [:gate-state gid])))
    (when marks
      (.clear marks)
      (let [gi (volatile! 0)]
        (doseq [[gid [x y :as p]] gates]
          (when-let [[text colour] (draw-gate-mark! marks p ts ww wh px zoom me (get-in f [:gate-state gid]))]
            (when gate-labels
              (let [^js tx (gate-label! gate-labels @gi)
                    r (* px 16)]
                (vswap! gi inc)
                ;; Restyling a Text redraws it, so only when it changes.
                (when (not= text (.-text tx)) (set! (.-text tx) text))
                (when (not= colour (.-gsColour tx))
                  (set! (.-gsColour tx) colour)
                  (set! (.. tx -style -fill) colour))
                (set! (.-visible tx) true)
                (.set (.-scale tx) (/ 0.55 zoom) (/ 0.55 zoom))
                ;; Near an edge, the label leans inwards so it isn't cut
                ;; off: left of the gate on the right, right of it on the
                ;; left, under it at the top.
                (let [ax  (cond (< x 0.25) 0.15 (> x 0.75) 0.85 :else 0.5)
                      top? (< y 0.15)]
                  (.set (.-anchor tx) ax (if top? 0 1))
                  (set! (.-x tx) (* x ww))
                  (set! (.-y tx) (if top?
                                   (+ (* y wh) (* 1.6 r) (/ 22 zoom))
                                   (- (* y wh) (* 1.6 r) (/ 22 zoom)))))))))
        (when gate-labels
          (doseq [j (range @gi (.. gate-labels -children -length))]
            (set! (.-visible ^js (aget (.-children gate-labels) j)) false))))))
    (doseq [w (:wrecks fx)]
      (draw-wreck! under w t ww wh px))
    (doseq [b (:builds f)]
      (draw-build! under b ts ww wh px))
    (when-let [down (:rep-down f)]
      (draw-replicator-down! under ww wh px down))
    (doseq [[id r] (:robots f)]
      (let [[x y] (where-now id r f t)
            flags (:flags r)
            fi    (flag-faction flags)
            c     (faction-colour fi)
            sx    (* x ww) sy (* y wh)
            look  (get-in f [:looks id])]
        (when (piloted? flags) (trail! id x y t))
        (cond
          tac?
          (do (draw-tactical-robot! tac @ti over id look flags sx sy px zoom dots? (contains? sel id))
              (vswap! ti inc)
              (when (piloted? flags)
                (-> over (.circle sx sy (* px 14)) (.stroke #js {:width (/ 2 zoom) :color pilot-colour :alpha 0.8}))))

          (or dots? (nil? look))
          (let [s (* px (if dots? 2 3))]
            (when (contains? sel id)
              (-> over (.rect (- sx (* 2 s)) (- sy (* 2 s)) (* 4 s) (* 4 s)) (.stroke #js {:width px :color 0xfff6a0 :alpha 0.9})))
            (-> under (.rect (- sx s) (- sy s) (* 2 s) (* 2 s)) (.fill #js {:color c :alpha 0.9}))
            (when (= 1 (bit-and flags 3))
              (-> under (.rect (- sx (* 0.5 s)) (- sy (* 0.5 s)) s s) (.fill #js {:color 0xff3b3b})))
            (when (piloted? flags)
              ;; Driven: a ring, and a diamond over the dot.
              (let [pulse (+ 0.6 (* 0.4 (js/Math.sin (* 5 ts))))
                    u (max s (/ 3 zoom))
                    d (* 2 u) dy (- sy (* 4 u))]
                (draw-trail! under (get @!trails id) t ww wh px)
                (-> over (.circle sx sy (* 3 u)) (.stroke #js {:width (/ 2 zoom) :color pilot-colour :alpha pulse}))
                (-> over (.moveTo sx (- dy d)) (.lineTo (+ sx d) dy) (.lineTo sx (+ dy d)) (.lineTo (- sx d) dy)
                    (.closePath) (.fill #js {:color pilot-colour :alpha 0.95})))))
          :else
          (let [state  (if (and (pos? (bit-and flags 4)) (not= 1 (bit-and flags 3))) :latent (flag-state flags))
                ^js tx (robot-texture id look state fi)
                ^js s  (or (aget kids @i) (let [s (pixi/Sprite.)] (.addChild layer s) s))
                flip?  (pos? (bit-and flags 64))
                scale  px
                w      (* scale sprites/w) h (* scale sprites/h)
                bob    (* px (js/Math.round (js/Math.sin (+ (* 8 ts) (* 7 x) (* 13 y)))))
                health (bit-and (bit-shift-right flags 7) 3)
                sick?  (= 1 (bit-and flags 3))]
            (vswap! i inc)
            ;; Picked for orders: a bright ring.
            (when (contains? sel id)
              (-> over (.circle sx sy (* 0.55 (max w h))) (.stroke #js {:width px :color 0xfff6a0 :alpha 0.9})))
            ;; A plain shadow under its feet (its colour is its faction's).
            (-> under (.ellipse sx (+ sy (* 0.45 h)) (* 0.4 w) (* 2 px)) (.fill #js {:color 0x05030c :alpha 0.45}))
            (set! (.-texture s) tx)
            (set! (.-visible s) true)
            (.set (.-anchor s) 0.5 0.5)
            (.set (.-scale s) (if flip? (- scale) scale) scale)
            (set! (.-x s) (* px (js/Math.round (/ (+ sx (if (and sick? (< (rand) 0.2)) (* px (- (rand-int 3) 1)) 0)) px))))
            (set! (.-y s) (* px (js/Math.round (/ (+ sy bob) px))))
            (set! (.-tint s) (if (and sick? (< (rand) 0.1)) 0xff66ff 0xffffff))
            (set! (.-alpha s) 1)
            ;; Hurt: a short bar over its head.
            (when (< health 3)
              (-> over (.rect (- sx (* 0.3 w)) (- sy (* 0.6 h)) (* 0.6 w) px) (.fill #js {:color 0x300000 :alpha 0.8}))
              (-> over (.rect (- sx (* 0.3 w)) (- sy (* 0.6 h)) (* 0.6 w (/ (inc health) 4)) px)
                  (.fill #js {:color (if (< health 2) 0xff4a3a 0xffc040)})))
            ;; Driven by a player's agent: its antenna glows, and a small
            ;; badge floats beside its head.
            (when (piloted? flags)
              (let [pulse (+ 0.55 (* 0.3 (js/Math.sin (* 5 ts))))
                    r (* 0.75 (max w h))]
                ;; A glowing outline, bigger than the robot.
                (-> under (.circle sx sy r) (.fill #js {:color pilot-colour :alpha 0.12}))
                (-> over (.circle sx sy r) (.stroke #js {:width (* 1.5 px) :color pilot-colour :alpha pulse}))
                (draw-trail! under (get @!trails id) t ww wh px)
                ;; The pilot's name over its head.
                (when-let [nm (get pilots id)]
                  (let [^js tx (label! labels @li)]
                    (vswap! li inc)
                    (when (not= nm (.-text tx)) (set! (.-text tx) nm))
                    (set! (.-visible tx) true)
                    ;; About 15 screen pixels tall at any zoom.
                    (.set (.-scale tx) (/ 0.6 zoom) (/ 0.6 zoom))
                    (set! (.-x tx) sx)
                    (set! (.-y tx) (- sy (* 0.75 h) (/ 4 zoom)))))))
            (when (piloted? flags)
              (let [ax (* px (js/Math.round (/ sx px)))
                    ay (- (* px (js/Math.round (/ (+ sy bob) px))) (* 0.52 h))
                    pulse (+ 0.35 (* 0.25 (js/Math.sin (* 5 ts))))]
                (-> over (.circle ax ay (* 4 px)) (.fill #js {:color pilot-colour :alpha (* 0.5 pulse)}))
                (-> over (.rect (- ax px) (- ay px) (* 2 px) (* 2 px)) (.fill #js {:color 0xffffff :alpha 0.95}))
                (let [bx (+ sx (* 0.42 w)) by (- sy (* 0.42 h)) r (* 2.5 px)]
                  (-> over (.moveTo bx (- by r)) (.lineTo (+ bx r) by) (.lineTo bx (+ by r)) (.lineTo (- bx r) by)
                      (.closePath) (.fill #js {:color pilot-colour :alpha 0.95})))))))))
    (doseq [j (range @i (.-length kids))]
      (set! (.-visible ^js (aget kids j)) false))
    (when tac
      (doseq [j (range @ti (.. tac -children -length))]
        (set! (.-visible ^js (aget (.-children tac) j)) false)))
    (when labels
      (doseq [j (range @li (.. labels -children -length))]
        (set! (.-visible ^js (aget (.-children labels) j)) false)))
    ;; Lasers: a glow and a bright core, fading fast.
    (doseq [{:keys [x1 y1 x2 y2 born]} (:shots fx)
            :let [a (- 1 (/ (- t born) 260))]
            :when (<= a 1)]
      (let [ax (* x1 ww) ay (* y1 wh) bx (* x2 ww) by (* y2 wh)]
        (line! over ax ay bx by #js {:width (* 4 px) :color (if tac? tactical-amber 0xff3060) :alpha (* 0.35 a)})
        (line! over ax ay bx by #js {:width px :color 0xfff0f4 :alpha a})
        (-> over (.circle bx by (* 3 px a)) (.fill #js {:color 0xffd0a0 :alpha a}))))
    (doseq [{:keys [x y vx vy born c]} (:sparks fx)]
      (let [s (/ (- t born) 1000)
            px' (+ (* (+ x (* vx s)) ww)) py' (* (+ y (* vy s) (* 0.4 s s)) wh)]
        (-> over (.rect px' py' px px) (.fill #js {:color c :alpha (- 1 (/ s 0.4))}))))
    (when (> (- t @!pruned) 5000)
      (reset! !pruned t)
      (prune-textures! (keys (:robots f)))
      (swap! !trails select-keys (keys (:robots f))))))

(ns gensymbiosis.ui.page.engine
  "The canvas's own small world, in compiled code: motes drifting and
  singing, computer viruses passing through, the server's portals, and
  the floor of the environment the canvas shows. The robots and their
  battles come from the server (gensymbiosis.ui.page.battlefield).

  Every frame `frame!` moves the motes and returns shapes for the stage
  to draw. A mote that flies into a portal's mouth goes to the server
  (in small batches) and comes out of the portal's far side in every open
  page, changed by the portal's code on the server."
  (:require [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]
            [gensymbiosis.ui.page.art :as art :refer [hsl]]
            [gensymbiosis.ui.page.battlefield :as battlefield]))

;; How the engine reaches the server; gensymbiosis.ui.page.wire fills it in:
;; {:through (fn [portal motes]) -> true if sent
;;  :portal-update (fn [id changes]) -> true if sent
;;  :carry (fn [id x y drop?])}
(defonce !link (atom {}))

(defn- link! [k & args]
  (when-let [f (get @!link k)] (apply f args)))

;; ---------------------------------------------------------------------------
;; What the canvas shows

(def mote-count "Plain motes the canvas keeps." 90)
(def speed "How fast motes drift." 1)
(def base-hue "Plain motes' colour, before speed shifts it." 190)
(def size "How big a mote is, in canvas pixels per unit of :r." 5)
(def max-organisms "Viruses passing through, at most; the oldest go first." 40)

(def background (hsl 235 0.35 0.06))

(def scale ["C4" "D4" "E4" "G4" "A4" "C5" "D5" "E5" "G5" "A5"])

(defn note-at
  "Higher on the screen, higher the note."
  [y height]
  (let [i (int (* (- 1 (/ y (max 1 height))) (count scale)))]
    (nth scale (max 0 (min (dec (count scale)) i)))))

(defn mote-colour [hue v]
  (hsl (mod (+ hue (* 90 v)) 360) 0.85 0.6))

;; ---------------------------------------------------------------------------
;; Portals, as the server last said (or these two, until it does)

(def local-portals
  [{:id "p1" :kind "prism" :x 0.22 :y 0.3 :ox 0.78 :oy 0.72}
   {:id "p2" :kind "transpose" :x 0.78 :y 0.3 :ox 0.22 :oy 0.72}])

;; {:portals [...] :auto? bool :kinds [{:kind :about}] :from-server? bool}
(defonce !portals (atom {:portals local-portals :auto? false :kinds [] :from-server? false}))

(defn set-portals!
  "The server's portals."
  [{:keys [portals auto? kinds]}]
  (swap! !portals assoc :portals (vec portals) :auto? (boolean auto?)
         :kinds (vec kinds) :from-server? true))

(def mouth
  "How big a portal's mouth is, as a fraction of the canvas."
  0.045)

(def portal-hues
  {"prism" 300 "transpose" 140 "reverse" 30 "split" 200 "grow" 55 "breed" 100 "past" 260})

(defn portal-hue [p] (get portal-hues (:kind p) 0))

(defonce !census (atom nil))

(defn set-census!
  "The server's latest count of its world of hosts and viruses."
  [c]
  (reset! !census c))

(defonce !environments (atom nil))

(defn set-environments!
  "The server's latest view of its environments: {:canvas id :links [...]
  :envs [{:id :about :census :history :strains :top ...}]}."
  [v]
  (reset! !environments v))

(defn canvas-env
  "The environment the server's canvas shows (the one the portals lead
  into)."
  []
  (or (:canvas @!environments) "home"))

(def looking-key "gensymbiosis-looking-at")

;; The environment whose battlefield this page shows, if the player picked
;; one; nil follows the canvas.
(defonce !looking (atom (when (exists? js/localStorage)
                           (let [v (.getItem js/localStorage looking-key)] (when (seq v) v)))))

(defn shown-env
  "The environment whose battlefield this page shows."
  []
  (or @!looking (canvas-env)))

(defn station?
  "Is this page showing the home station?"
  []
  (= "home" (shown-env)))

(defn look-at!
  "Show environment `id`'s battlefield on this page (nil: whatever the
  canvas shows), and tell the server."
  [id]
  (let [id (when (and id (not= id (canvas-env))) id)]
    (when (not= id @!looking)
      (when (exists? js/localStorage)
        (if id
          (.setItem js/localStorage looking-key id)
          (.removeItem js/localStorage looking-key)))
      (reset! !looking id)
      (battlefield/reset-field!))
    (link! :view id)))

;; Sides (gensymbiosis.sides): {:side faction-or-nil :can bool
;; :sides [{:id :players}] :suggest id}, as the server last said.
(defonce !side (atom nil))

(def player-key "gensymbiosis-player")

(defn player-id
  "An id for this browser, made once and kept, so a server without sign-in
  can remember which side it picked."
  []
  (when (exists? js/localStorage)
    (or (not-empty (.getItem js/localStorage player-key))
        (let [id (str "page-" (.toString (js/Math.floor (* (js/Math.random) 1e12)) 36)
                      (.toString (js/Date.now) 36))]
          (.setItem js/localStorage player-key id)
          id))))

(defn pick-side!
  "Play for faction `id`, and go and watch its world."
  [id]
  (link! :side id)
  (look-at! id))

;; Orders: the mode the picked robots were last given, and how many took
;; the last order ({:mode kw :took n}).
(defonce !squad (atom {:mode :guard}))

(defn side-index
  "Your side's faction number (gensymbiosis.battle/faction-index), or nil."
  []
  (when-let [side (:side @!side)]
    (let [i (.indexOf (clj->js places/ids) side)] (when-not (neg? i) i))))

(defn select-in!
  "Pick your robots inside the box between world points a and b (pixels,
  as the stage gives them). Returns how many."
  [a b]
  (when-let [i (side-index)]
    (let [box [(/ (:x a) (:width a)) (/ (:y a) (:height a)) (/ (:x b) (:width b)) (/ (:y b) (:height b))]]
      (count (reset! battlefield/!selected (battlefield/mine-in i box))))))

(defn order!
  "Give the picked robots an order: `mode` (:hold :guard :swarm :hunt, or
  :free to let them go), at the spot [x y] (0-1) or where they are."
  ([mode] (order! mode (when (= mode :swarm) (battlefield/middle-of @battlefield/!selected))))
  ([mode [x y :as spot]]
   (let [ids @battlefield/!selected]
     (when (seq ids)
       (when-not (= mode :free) (swap! !squad assoc :mode mode))
       (link! :order (vec ids) mode (when spot x) (when spot y))
       (when (= mode :free) (reset! battlefield/!selected #{}))
       true))))

(defn send-to!
  "A tap at world point `at` with robots picked: send them there, in the
  last mode given (hunters go and guard it). True if they were sent."
  [{:keys [x y width height]}]
  (when (seq @battlefield/!selected)
    (let [mode (:mode @!squad)]
      (order! (if (= mode :hunt) :guard mode) [(/ x width) (/ y height)]))))

;; Building (gensymbiosis.battle/build): what a tap builds on your own
;; world, if anything (:turret :wall or :remove), and what the server
;; last said ({:ok :error}).
(defonce !build (atom {:tool nil}))

(def build-costs
  "Energy each build costs (gensymbiosis.battle/build-kinds)."
  {:turret 40 :wall 12 :power 20})

(defn own-world?
  "Is this page looking at its side's own world?"
  []
  (let [side (:side @!side)]
    (and side (= side (shown-env)))))

(defn build-at!
  "A tap at world point `at` with a build tool picked: build there, or
  take down your nearest build. True if it did anything."
  [{:keys [x y width height]}]
  (when-let [tool (and (own-world?) (:tool @!build))]
    (let [fx (/ x width) fy (/ y height)]
      (case tool
        :remove (when-let [id (battlefield/own-build-near (side-index) fx fy)]
                  (link! :unbuild id)
                  true)
        :power  (when-let [to (battlefield/own-gate-near fx fy)]
                  (link! :power to)
                  true)
        (do (link! :build tool fx fy) true)))))

;; ---------------------------------------------------------------------------
;; Motes
;;
;; A mote is {:x :y :vx :vy :r :born} with positions from 0 to 1 across
;; the world, and maybe :hue and :notes (portals give them), :gen, and
;; :organism (a virus passing through).

;; {:t seconds :motes [...] :sent-at t}
(defonce !run (atom nil))

(defn- angle-mote [x y]
  (let [a (* 2 js/Math.PI (rand))
        v (+ 0.04 (rand 0.16))]
    {:x x :y y :vx (* v (js/Math.cos a)) :vy (* v (js/Math.sin a)) :r (+ 0.5 (rand))}))

(defn- new-mote
  "A plain mote somewhere: on the station, somewhere on its floor."
  []
  (if (station?)
    (let [[x y] (station/random-spot)] (angle-mote x y))
    (angle-mote (rand) (rand))))

(defn- fresh []
  {:t 0 :sent-at 0 :motes (vec (repeatedly mote-count new-mote))})

(defn start!
  "Fill the world once per page load."
  []
  (when-not @!run (reset! !run (fresh))))

;; Motes thrown since the last batch went out: [{:portal id :motes [...]}]
(defonce !outbox (atom []))
;; Motes that came back, waiting for the next frame: [{:portal id :motes [...]}]
(defonce !inbox (atom []))
;; How many motes this page has thrown into portals and seen come out.
(defonce !traffic (atom {:thrown 0 :emerged 0}))

(def max-motes-out "Per batch, so a page can't send a flood." 48)
(def batch-seconds 0.2)

(defn reset-here!
  "A fresh world of motes, in this page only."
  []
  (reset! !outbox [])
  (reset! !inbox [])
  (reset! !run (fresh)))

(defn emerge!
  "Motes came out of `portal` (from the server). They join on the next frame."
  [portal motes]
  (when (and (string? portal) (sequential? motes))
    (swap! !traffic update :emerged + (count motes))
    (swap! !inbox conj {:portal portal :motes (vec motes)})))

(defn- emerge-here!
  "Motes come out of `portal` in this page, as they went in (for when the
  server can't be reached)."
  [portal motes]
  (js/setTimeout #(swap! !inbox conj {:portal portal :motes motes}) 500))

(defn- mote->data
  "A mote as plain data, for the trip to the server."
  [{:keys [r hue vx vy notes gen organism]}]
  (cond-> {:r r :vx vx :vy vy}
    hue      (assoc :hue hue)
    notes    (assoc :notes notes)
    gen      (assoc :gen gen)
    organism (assoc :organism organism)))

(defn- data->mote
  "Plain data back into a mote, at x, y. It keeps its heading."
  [x y t {:keys [r hue vx vy notes gen organism]}]
  (let [v     (js/Math.hypot (or vx 0) (or vy 0))
        a     (* 2 js/Math.PI (rand))
        k     (if (> v 0.4) (/ 0.4 v) 1)
        [vx vy] (if (> v 0.01) [(* k vx) (* k vy)] [(* 0.12 (js/Math.cos a)) (* 0.12 (js/Math.sin a))])]
    (cond-> {:x x :y y :vx vx :vy vy :r (if (number? r) (max 0.2 (min 4 r)) 1) :born t}
      (number? hue) (assoc :hue hue)
      (seq notes)   (assoc :notes (vec (filter string? notes)))
      gen           (assoc :gen gen)
      organism      (assoc :organism organism))))

(defn- robot-data?
  "A robot coming out of a portal? Robots live on the server's
  battlefield now, so the canvas leaves them to it."
  [{:keys [organism]}]
  (and (map? organism) (not= :virus (keyword (:kind organism)))))

(defn- take-emerged!
  "Motes that came back join the world. -> [new-motes notes]"
  [t]
  (let [[batches] (reset-vals! !inbox [])
        by-id (into {} (map (juxt :id identity)) (:portals @!portals))]
    (reduce (fn [[ms notes] {:keys [portal motes]}]
              (if-let [p (get by-id portal)]
                (let [motes (remove robot-data? motes)]
                  [(into ms (map #(data->mote (:ox p) (:oy p) t %)) motes)
                   (into notes (take 2 (or (seq (mapcat :notes motes)) ["G5"])))])
                [ms notes]))
            [[] []]
            batches)))

(defn- falls-into
  "The portal whose mouth this mote is in, if any. A mote that has just
  come out of a portal gets a moment before it can fall in again."
  [ps {:keys [x y born]} t width height]
  (when (> t (+ (or born 0) 1.5))
    (some (fn [p]
            (when (< (js/Math.hypot (* width (- x (:x p))) (* height (- y (:y p))))
                     (* mouth (min width height)))
              p))
          ps)))

(defn- bounce [p v]
  (cond
    (< p 0) [(- p) (js/Math.abs v) true]
    (> p 1) [(- 2 p) (- (js/Math.abs v)) true]
    :else   [p v false]))

(defn- move
  "Where mote `m` is after dt. On the station, a mote on the floor bounces
  off the walls. -> [mote hit?]"
  [{:keys [x y vx vy] :as m} dt station?]
  (let [[nx nvx hx] (bounce (+ x (* vx speed dt)) vx)
        [ny nvy hy] (bounce (+ y (* vy speed dt)) vy)]
    (if (and station? (station/walkable? x y) (not (station/walkable? nx ny)))
      (let [wall-x? (not (station/walkable? nx y))
            wall-y? (not (station/walkable? x ny))]
        [(assoc m :vx (if (or wall-x? (not wall-y?)) (- vx) vx)
                :vy (if (or wall-y? (not wall-x?)) (- vy) vy))
         true])
      [(assoc m :x nx :y ny :vx nvx :vy nvy) (or hx hy)])))

(defn- sing
  "A mote that hit something sings: the next note of its melody, or the
  note for its height."
  [{:keys [notes y] :as m} height]
  (if (seq notes)
    [(assoc m :notes (conj (vec (rest notes)) (first notes))) (first notes)]
    [m (note-at (* y height) height)]))

(defn- crowd
  "At most max-organisms viruses: the oldest go."
  [motes]
  (let [n (count (filter :organism motes))]
    (if (<= n max-organisms)
      motes
      (let [drop-n (volatile! (- n max-organisms))]
        (filterv (fn [m]
                   (if (and (:organism m) (pos? @drop-n))
                     (do (vswap! drop-n dec) false)
                     true))
                 motes)))))

(defn- top-up
  "Plain motes drift one a frame toward mote-count."
  [motes]
  (let [plain (count (remove :organism motes))]
    (cond
      (> plain mote-count) (let [i (first (keep-indexed (fn [i m] (when-not (:organism m) i)) motes))]
                             (into (subvec motes 0 i) (subvec motes (inc i))))
      (< plain mote-count) (conj motes (new-mote))
      :else motes)))

(defn- send-thrown!
  "Every few frames, send what fell into portals since the last batch."
  [t]
  (when (and (seq @!outbox) (>= (- t (:sent-at @!run 0)) batch-seconds))
    (swap! !run assoc :sent-at t)
    (let [[batch] (reset-vals! !outbox [])]
      (doseq [[portal throws] (group-by :portal batch)
              :let [motes (vec (take max-motes-out (mapcat :motes throws)))]]
        (swap! !traffic update :thrown + (count motes))
        (when-not (link! :through portal motes)
          (emerge-here! portal motes))))))

(defn step!
  "Move the world on by dt seconds. Returns notes to play."
  [dt width height]
  (start!)
  (let [t        (+ (:t @!run) dt)
        [came back-notes] (take-emerged! t)
        ps       (:portals @!portals)
        station? (station?)
        notes    (volatile! back-notes)
        thrown   (volatile! [])
        moved    (reduce (fn [acc m]
                           (if-let [p (falls-into ps m t width height)]
                             (do (vswap! thrown conj {:portal (:id p) :motes [(mote->data m)]})
                                 acc)
                             (let [[m hit?] (move m dt station?)]
                               (if hit?
                                 (let [[m n] (sing m height)]
                                   (vswap! notes conj n)
                                   (conj acc m))
                                 (conj acc m)))))
                         []
                         (into (:motes @!run) came))]
    (when (seq @thrown) (swap! !outbox into @thrown))
    (swap! !run assoc :t t :motes (-> moved crowd top-up))
    (send-thrown! t)
    @notes))

(defn tap!
  "A click or touch at x, y (world pixels) throws a burst of motes from
  there, with a chord. Returns notes to play."
  [{:keys [x y width height]}]
  (start!)
  (let [t (:t @!run)]
    (swap! !run update :motes into
           (repeatedly 16 #(assoc (angle-mote (/ x width) (/ y height)) :born t)))
    [(note-at y height) (note-at (* 0.6 y) height)]))

;; ---------------------------------------------------------------------------
;; Drawing

(defn- px-rect
  "A canvas-pixel square at x, y (world pixels), `n` canvas pixels wide."
  [x y n pixel color alpha]
  (let [s (* n pixel)]
    {:shape :rect :x (- x (/ s 2)) :y (- y (/ s 2)) :w s :h s :color color :alpha alpha}))

(defn- draw-floor
  "The environment's floor (in pixel mode) and its food bloom, if any."
  [width height pixel]
  (let [env  (shown-env)
        pic  (some #(when (= env (:id %)) (:bloom %)) (:envs @!environments))]
    (cond-> []
      (> pixel 1)
      (conj {:shape :sprite :layer :back :x 0 :y 0 :scale 1
             :sprite (art/backdrop-of env (js/Math.ceil (/ width pixel)) (js/Math.ceil (/ height pixel)))})
      (string? pic)
      (conj {:shape :sprite :layer :back :x 0 :y 0 :alpha 0.35
             :scale (/ width 32 pixel) :sprite (art/bloom-of pic)}))))

(defn- draw-portals
  "Each portal is a wormhole: a dark throat, a swirl of bright pixels
  turning around it, and a small far mouth where things come out. A link
  from one portal's far side to the next is a shuttle route, with a
  shuttle running along it."
  [t width height pixel]
  (let [ps    (:portals @!portals)
        by-id (into {} (map (juxt :id identity)) ps)
        r     (* mouth (min width height))
        out   (transient [])]
    (doseq [p ps
            :let [nxt (get by-id (:to p))]
            :when nxt
            :let [x1 (* width (:ox p)) y1 (* height (:oy p))
                  x2 (* width (:x nxt)) y2 (* height (:y nxt))
                  c  (hsl (portal-hue p) 0.8 0.6)
                  n  (max 1 (int (/ (js/Math.hypot (- x2 x1) (- y2 y1)) (* 6 pixel))))]
            k (range (inc n))
            :let [f (/ k n)
                  ship (< (js/Math.abs (- f (mod (* 0.15 t) 1))) (/ 1.5 n))]
            :when (or ship (even? k))]
      (conj! out (px-rect (+ x1 (* f (- x2 x1))) (+ y1 (* f (- y2 y1)))
                          (if ship 3 1) pixel (if ship 0xffffff c) (if ship 0.95 0.45))))
    (doseq [p ps]
      (let [hue    (portal-hue p)
            c      (hsl hue 0.9 0.62)
            x      (* width (:x p)) y (* height (:y p))
            ox     (* width (:ox p)) oy (* height (:oy p))
            wobble (+ 1 (* 0.08 (js/Math.sin (* 3 t))))]
        (conj! out {:shape :circle :x x :y y :r (* 1.6 r) :color c :alpha 0.08})
        (conj! out {:shape :circle :x x :y y :r (* 0.8 r) :color 0x000000 :alpha 0.9})
        (conj! out {:shape :ring :x x :y y :r (* r wobble) :width (* 2 pixel) :color c :alpha 0.9})
        (conj! out {:shape :ring :x ox :y oy :r (* 0.45 r) :width pixel :color c :alpha 0.7})
        (conj! out (px-rect ox oy 2 pixel 0xffffff 0.9))
        ;; The swirl: three arms of pixels, turning, brighter toward the middle.
        (dotimes [arm 3]
          (dotimes [i 9]
            (let [f (/ i 9)
                  a (+ (* 2.1 arm) (* 2.5 t) (* 4 f))
                  d (* r wobble (- 1.25 (* 0.95 f)))]
              (conj! out (px-rect (+ x (* d (js/Math.cos a))) (+ y (* d (js/Math.sin a))) 1 pixel
                                  (hsl (+ hue (* 40 f)) 0.9 (+ 0.45 (* 0.45 f))) (+ 0.4 (* 0.6 f)))))))))
    (persistent! out)))

(defn- draw-virus
  "A virus: a small hot packet that flickers."
  [{:keys [x y vx organism]} t width height pixel]
  (let [s  (art/sprite-of organism)
        k  (if (> pixel 1) 1 2)
        u  (* k pixel)
        sw (* u (:w s)) sh (* u (:h s))]
    [{:shape :circle :x (* x width) :y (* y height) :r (* 0.6 (max sw sh))
      :color 0xff44cc :alpha (+ 0.1 (* 0.08 (js/Math.sin (* 9 t))))}
     {:shape :sprite :sprite s :scale k :flip (neg? (or vx 0)) :glitch 0.3
      :x (- (* x width) (/ sw 2)) :y (- (* y height) (/ sh 2))}]))

(defn- draw-motes [t width height pixel]
  (let [out (transient [])]
    (doseq [{:keys [x y vx vy r hue organism] :as m} (:motes @!run)]
      (if organism
        (doseq [s (draw-virus m t width height pixel)] (conj! out s))
        (let [colour (mote-colour (or hue base-hue) (* 4 (js/Math.hypot vx vy)))
              px     (* x width) py (* y height)
              radius (* size r)]
          (conj! out {:shape :circle :x px :y py :r (* 3 radius) :color colour :alpha 0.1})
          (conj! out {:shape :circle :x px :y py :r radius :color colour :alpha 0.9}))))
    (persistent! out)))

(defn frame!
  "One frame: move, then draw. Returns {:shapes [...] :notes [...]
  :background colour}."
  [{:keys [dt width height pixel]}]
  (let [pixel (or pixel 1)
        notes (step! dt width height)
        t     (:t @!run)]
    {:shapes     (-> (draw-floor width height pixel)
                     (into (draw-portals t width height pixel))
                     (into (draw-motes t width height pixel)))
     :notes      notes
     :background background}))

;; ---------------------------------------------------------------------------
;; For the browser tests

(defn counts
  "How many motes, organisms and portals are in the world, where the
  server's robots and each portal's mouth are, and the portal traffic."
  []
  (let [ms (:motes @!run)]
    (merge
     @!traffic
     {:motes     (count ms)
      :organisms (count (filter :organism ms))
      :portals   (count (:portals @!portals))
      :robots    (mapv (fn [[_ x y]] [x y]) (battlefield/positions))
      :where     (into {} (for [{:keys [id x y]} (:portals @!portals)] [id [x y]]))
      :errors    []
      :census    (some? @!census)})))

;; ---------------------------------------------------------------------------
;; Picking a robot

;; The robot whose profile is open: {:eid id} or nil.
(defonce !picked (atom nil))

(def pick-radius
  "How close to a robot's middle a click picks it, in pixels."
  24)

;; A robot being carried: {:id :sent-at ms :moved? bool}.
(defonce !carry (atom nil))

(defn pick-robot!
  "Open the profile of the server's robot at x, y, if there is one, and
  take hold of it, so dragging carries it. Returns true when a robot was
  picked."
  [at]
  (when-let [id (battlefield/pick at pick-radius)]
    (reset! !picked {:eid id})
    (reset! !carry {:id id :sent-at 0 :moved? false})
    true))

(defn carrying? [] (some? @!carry))

(def carry-every-ms
  "How often a carried robot's place goes to the server."
  100)

(defn carry!
  "Pointer moved to x, y (world pixels) while holding a robot: it comes
  along, here at once and on the server every carry-every-ms."
  [{:keys [x y width height]}]
  (when-let [{:keys [id sent-at]} @!carry]
    (let [fx (max 0.02 (min 0.98 (/ x width)))
          fy (max 0.02 (min 0.98 (/ y height)))
          now (js/Date.now)]
      (battlefield/hold! id fx fy)
      (swap! !carry assoc :moved? true :at [fx fy])
      (when (>= (- now sent-at) carry-every-ms)
        (swap! !carry assoc :sent-at now)
        (link! :carry id fx fy false)))))

(defn put-down!
  "Let go of a carried robot, where it is. (On the station the server
  keeps it off the walls.)"
  []
  (when-let [{:keys [id moved? at]} @!carry]
    (reset! !carry nil)
    (battlefield/hold! nil 0 0)
    (when (and moved? at)
      (link! :carry id (first at) (second at) true))
    moved?))

(defn ask-card!
  "Ask the server for robot `id`'s gene card; it lands in
  gensymbiosis.ui.page.battlefield/!cards."
  [id]
  (link! :card id))

(defn picked-organism
  "The picked robot's organism map as the server last sent it, or nil once
  it has gone."
  [eid]
  (battlefield/organism eid))

;; ---------------------------------------------------------------------------
;; Dragging portals

(defonce ^:private !drag (atom nil))

(def grab-slack
  "How far outside a ring still grabs it, as a multiple of the mouth."
  1.3)

(defn grab!
  "Pointer down at x, y (world pixels): if it's on a portal's mouth or far
  side, start dragging it and return true."
  [{:keys [x y width height]}]
  (let [r    (* grab-slack mouth (min width height))
        hits (for [{:keys [id] :as p} (:portals @!portals)
                   [end kx ky] [[:mouth :x :y] [:far :ox :oy]]
                   :let [dist (js/Math.hypot (- x (* width (kx p))) (- y (* height (ky p))))]
                   :when (< dist r)]
               [dist id end])]
    (when-let [[_ id end] (first (sort-by first hits))]
      (reset! !drag {:id id :end end})
      true)))

(defn dragging? [] (some? @!drag))

(defn- clamp01 [v] (max 0.02 (min 0.98 v)))

(defn drag!
  "Pointer moved to x, y while dragging: move that end, here."
  [{:keys [x y width height]}]
  (when-let [{:keys [id end]} @!drag]
    (let [[kx ky] (if (= end :mouth) [:x :y] [:ox :oy])]
      (swap! !portals update :portals
             (fn [ps] (mapv #(if (= id (:id %))
                               (assoc % kx (clamp01 (/ x width)) ky (clamp01 (/ y height)))
                               %)
                            ps))))))

(defn drop!
  "Pointer up: stop dragging, and tell the server where the portal is now
  (with the token; otherwise it stays moved here only)."
  [& _]
  (when-let [{:keys [id]} @!drag]
    (reset! !drag nil)
    (when-let [p (some #(when (= id (:id %)) %) (:portals @!portals))]
      (link! :portal-update id (select-keys p [:x :y :ox :oy])))))

;; == about ==
;; This is the code the page runs. SCI evaluates the cells in order, in one
;; namespace, right here in your browser. Change a cell and press Apply
;; (or Ctrl-Enter). If the new code breaks, the page keeps running the last
;; code that worked and shows the error on the cell. Reset puts all of it,
;; and the world, back to how it started.
;;
;; The world is a DataScript database. The page looks up these names:
;;   schema               DataScript schema, used when the world is reset
;;   controls             sliders: [{:id :label :min :max :step :value}]
;;   (setup settings)     tx-data for a fresh world
;;   (step db frame)      every frame: tx-data, or {:tx [...] :notes [...]}
;;   (draw db frame)      every frame: shapes to draw
;;   (tap db frame)       a click or touch: like step; frame has :x and :y
;;   (emerge db frame)    motes coming out of a portal: like step; frame
;;                        has :portal (its id) and :motes (as data)
;; frame is {:t :dt :width :height :pixel :settings}; settings maps each
;; control's :id to its value, and :pixel is how many screen pixels make
;; one canvas pixel (1 with Pixels off). A shape is
;; {:shape :circle :x :y :r :color :alpha},
;; {:shape :rect :x :y :w :h :color :alpha},
;; {:shape :line :x1 :y1 :x2 :y2 :width :color :alpha} or
;; {:shape :sprite :x :y :sprite s :scale :alpha :glitch :flip :layer},
;; where s is {:w :h :data [index ...] :palette [colour ...]} (index 0 is
;; see-through), :scale is canvas pixels per sprite pixel, :glitch (0-1)
;; makes it jitter, and :layer :back puts it under everything else.
;; life/sprite, life/rig and life/backdrop make sprites.
;; Colours are numbers like 0xff8800; (hsl hue saturation lightness) makes
;; one from 0-360, 0-1, 0-1. Notes are names like "C4", played when Sound
;; is on. d is datascript.core; Math is JavaScript's Math.
;;
;; step and tap can also return :throw, [{:portal id :motes [data ...]}],
;; to send motes through a portal.
;;
;; page/... reaches past the program: page/db, page/set-setting!,
;; page/cell, page/set-cell!, page/send! (code for the server to eval),
;; page/report! (data for it), page/every!, page/stop!, page/log!,
;; page/read (EDN text to data), page/compile (source text to a
;; function, cached), page/census (the server's count of the hosts and
;; viruses the canvas shows) and page/environments (every environment on
;; the server, as the Environments panel draws them). life/... is the gene
;; code they live by (see the life cell).
;; The code view's server tab goes the other way.

(def schema
  {:setting/id {:db/unique :db.unique/identity}
   :portal/id  {:db/unique :db.unique/identity}})

;; == palette ==
;; Colours and the scale the motes sing in.

(def scale ["C4" "D4" "E4" "G4" "A4" "C5" "D5" "E5" "G5" "A5"])

(defn note-at
  "Higher on the screen, higher the note."
  [y height]
  (let [i (int (* (- 1 (/ y (max 1 height))) (count scale)))]
    (nth scale (max 0 (min (dec (count scale)) i)))))

(defn mote-colour [hue speed]
  (hsl (mod (+ hue (* 90 speed)) 360) 0.85 0.6))

(def background (hsl 235 0.35 0.06))

;; == controls ==
;; Each control is a slider; its value lands in frame :settings under :id.

(def controls
  [{:id :count :label "Motes" :min 0 :max 300 :step 1 :value 90}
   {:id :speed :label "Speed" :min 0 :max 3 :step 0.05 :value 1}
   {:id :hue :label "Hue" :min 0 :max 360 :step 1 :value 190}
   {:id :size :label "Size" :min 1 :max 20 :step 0.5 :value 5}])

;; == setup ==
;; Positions run from 0 to 1 across the canvas, so resizing keeps the shape.

(defn new-mote [x y]
  (let [angle (* 2 Math/PI (rand))
        v     (+ 0.04 (rand 0.16))]
    {:mote/x x :mote/y y
     :mote/vx (* v (Math/cos angle)) :mote/vy (* v (Math/sin angle))
     :mote/r (+ 0.5 (rand))}))

(defn setup [settings]
  (vec (repeatedly (int (:count settings)) #(new-mote (rand) (rand)))))

;; == portals ==
;; Portals live on the server. A mote that flies into a portal's mouth (the
;; big ring) leaves this page, goes to the server as data, through the
;; portal's code, and comes out of the portal's far side (the small ring)
;; in every open page, changed: a new colour, a melody, a program of its
;; own. Drag a ring to move it. The code view's portal list tab adds,
;; removes and links portals, and shows (and changes) their code.

(def mouth
  "How big a portal's mouth is, as a fraction of the canvas."
  0.045)

(defn sin [x] (Math/sin x))
(defn cos [x] (Math/cos x))

(defn portals [db]
  (sort-by :portal/id (d/q '[:find [(pull ?e [*]) ...] :where [?e :portal/id]] db)))

(def portal-hues
  {"prism" 300 "transpose" 140 "reverse" 30 "split" 200 "grow" 55 "breed" 100 "past" 260})

(defn portal-hue [p] (get portal-hues (:portal/kind p) 0))

(defn falls-into
  "The portal whose mouth this mote is in, if any. A mote that has just
  come out of a portal gets a moment before it can fall in again."
  [ps {:mote/keys [x y born]} {:keys [t width height]}]
  (when (> t (+ (or born 0) 1.5))
    (some (fn [p]
            (when (< (Math/hypot (* width (- x (:portal/x p))) (* height (- y (:portal/y p))))
                     (* mouth (min width height)))
              p))
          ps)))

(defn mote->data
  "A mote as plain data, for the trip to the server."
  [{:mote/keys [r hue vx vy notes form gen organism]}]
  (cond-> {:r r :vx vx :vy vy}
    hue      (assoc :hue hue)
    notes    (assoc :notes notes)
    form     (assoc :form (page/read form))
    gen      (assoc :gen gen)
    organism (assoc :organism organism)))

(defn data->mote
  "Plain data back into a mote, at x, y. It keeps its heading."
  [x y t {:keys [r hue vx vy notes form gen organism]}]
  (let [v     (Math/hypot (or vx 0) (or vy 0))
        a     (* 2 Math/PI (rand))
        scale (if (> v 0.4) (/ 0.4 v) 1)
        [vx vy] (if (> v 0.01) [(* scale vx) (* scale vy)] [(* 0.12 (cos a)) (* 0.12 (sin a))])]
    (cond-> {:mote/x x :mote/y y :mote/vx vx :mote/vy vy :mote/r (or r 1) :mote/born t}
      hue         (assoc :mote/hue hue)
      (seq notes) (assoc :mote/notes (vec notes))
      form        (assoc :mote/form (pr-str form))
      gen         (assoc :mote/gen gen)
      organism    (assoc :mote/organism organism))))

(defn emerge [db {:keys [portal motes t]}]
  (when-let [p (d/entity db [:portal/id portal])]
    {:tx    (mapv #(data->mote (:portal/ox p) (:portal/oy p) t %) motes)
     :notes (take 2 (or (seq (mapcat :notes motes)) ["G5"]))}))

(defn finite-or [x fallback]
  (if (and (number? x) (< (Math/abs x) 1e6)) x fallback))

(defn animate
  "What a mote's own program says now: {:r :hue :alpha}, each a number
  (with harmless defaults for whatever it got wrong)."
  [form t]
  (let [o (when form
            (try
              (let [f (page/compile form)]
                (when f (f t)))
              (catch :default _ nil)))
        o (if (map? o) o {})]
    {:r     (max 0.1 (min 4 (finite-or (:r o) 1)))
     :hue   (finite-or (:hue o) 0)
     :alpha (max 0.05 (min 1 (finite-or (:alpha o) 0.9)))}))

(defn px-rect
  "A canvas-pixel square at x, y (screen pixels), `n` canvas pixels wide."
  [x y n pixel color alpha]
  (let [s (* n pixel)]
    {:shape :rect :x (- x (/ s 2)) :y (- y (/ s 2)) :w s :h s :color color :alpha alpha}))

(defn draw-portals
  "Each portal is a wormhole: a dark throat, a swirl of bright pixels
  turning around it, and a small far mouth where things come out. A link
  from one portal's far side to the next is a shuttle route, with a
  shuttle running along it."
  [db {:keys [t width height pixel]}]
  (let [ps    (portals db)
        pixel (or pixel 1)
        by-id (into {} (map (juxt :portal/id identity)) ps)
        r     (* mouth (min width height))
        px    (fn [p kx ky] [(* width (kx p)) (* height (ky p))])]
    (concat
     (for [p ps
           :let [nxt (get by-id (:portal/to p))]
           :when nxt
           :let [[x1 y1] (px p :portal/ox :portal/oy)
                 [x2 y2] (px nxt :portal/x :portal/y)
                 c       (hsl (portal-hue p) 0.8 0.6)
                 n       (max 1 (int (/ (Math/hypot (- x2 x1) (- y2 y1)) (* 6 pixel))))]
           k (range (inc n))
           :let [f (/ k n)
                 ship (< (Math/abs (- f (mod (* 0.15 t) 1))) (/ 1.5 n))]
           :when (or ship (even? k))]
       (px-rect (+ x1 (* f (- x2 x1))) (+ y1 (* f (- y2 y1)))
                (if ship 3 1) pixel (if ship 0xffffff c) (if ship 0.95 0.45)))
     (mapcat (fn [p]
               (let [hue     (portal-hue p)
                     c       (hsl hue 0.9 0.62)
                     [x y]   (px p :portal/x :portal/y)
                     [ox oy] (px p :portal/ox :portal/oy)
                     wobble  (+ 1 (* 0.08 (sin (* 3 t))))]
                 (concat
                  [{:shape :circle :x x :y y :r (* 1.6 r) :color c :alpha 0.08}
                   {:shape :circle :x x :y y :r (* 0.8 r) :color 0x000000 :alpha 0.9}
                   {:shape :ring :x x :y y :r (* r wobble) :width (* 2 pixel) :color c :alpha 0.9}
                   {:shape :ring :x ox :y oy :r (* 0.45 r) :width pixel :color c :alpha 0.7}
                   (px-rect ox oy 2 pixel 0xffffff 0.9)]
                  ;; The swirl: three arms of pixels, turning, brighter
                  ;; toward the middle.
                  (for [arm (range 3) i (range 9)
                        :let [f (/ i 9)
                              a (+ (* 2.1 arm) (* 2.5 t) (* 4 f))
                              d (* r wobble (- 1.25 (* 0.95 f)))]]
                    (px-rect (+ x (* d (cos a))) (+ y (* d (sin a))) 1 pixel
                             (hsl (+ hue (* 40 f)) 0.9 (+ 0.45 (* 0.45 f))) (+ 0.4 (* 0.6 f)))))))
             ps))))

;; == life ==
;; Hosts and (computer) viruses, from the world that lives on the server.
;; Now and then one comes out of a portal, a mote carrying an :organism;
;; one that falls into a portal goes back into the server's world. Here
;; they drift, and a virus that touches a host that isn't infected or
;; immune infects it, splicing its genes into the host's genome, as on the
;; server. A host is a little robot built from its genome's body parts,
;; in its family's colours, with lights for its state: green susceptible,
;; red infected (and glitching), blue recovered. A virus is a small
;; flickering packet. life/... is the server's genome code: genomes are bytes
;; (life/listing shows one, life/proteins reads it, life/splice and
;; life/mutate change it), and page/census is the server's count of
;; its world, drawn as the chart in the corner.

(def state-hues {:S 130 :I 0 :R 210})

(def max-organisms 40)

(defn organisms [db]
  (d/q '[:find [(pull ?e [:db/id :mote/x :mote/y :mote/r :mote/organism]) ...]
         :where [?e :mote/organism]] db))

(defn touching? [a b {:keys [width height settings]}]
  (< (Math/hypot (* width (- (:mote/x a) (:mote/x b))) (* height (- (:mote/y a) (:mote/y b))))
     (* 2 (or (:size settings) 5) (+ (:mote/r a) (:mote/r b)))))

(defn infect
  "A virus's bytes into a host's genome, between two of its genes."
  [host virus]
  (let [genes (:genome virus)]
    (assoc host
           :state :I
           :genome (life/splice (:genome host) genes (rand-nth (life/boundaries (:genome host))))
           :infection {:virus (:id virus) :genes genes})))

(defn infections
  "Viruses touching susceptible hosts: each infects one, and is used up.
  -> {:tx [...] :notes [...]}"
  [db frame]
  (let [os      (organisms db)
        hosts   (filter #(and (= :host (:kind (:mote/organism %)))
                              (not (#{:I :R} (:state (:mote/organism %))))) os)
        viruses (filter #(= :virus (:kind (:mote/organism %))) os)
        pairs   (loop [vs viruses free (set hosts) acc []]
                  (if-let [[v & more] (seq vs)]
                    (if-let [h (first (filter #(touching? v % frame) free))]
                      (recur more (disj free h) (conj acc [h v]))
                      (recur more free acc))
                    acc))]
    {:tx    (vec (mapcat (fn [[h v]]
                           [{:db/id (:db/id h) :mote/organism (infect (:mote/organism h) (:mote/organism v))}
                            [:db/retractEntity (:db/id v)]])
                         pairs))
     :notes (when (seq pairs) ["C3"])}))

(defn crowd
  "Retract the oldest organisms past max-organisms."
  [db]
  (let [os (sort-by :db/id (organisms db))]
    (for [o (drop-last max-organisms os)] [:db/retractEntity (:db/id o)])))

(defn sparkle
  "A robot's eyes catch the light now and then, and its lights blink: the
  same parts with two palette colours swapped, at time `t` (offset per
  robot)."
  [rig t]
  (let [glint (> (mod t 3.3) 3.12)
        blink (even? (int (* 1.5 t)))]
    (if (or glint blink)
      (let [pal (cond-> (:palette rig)
                  blink (assoc 4 0xfff3b0)
                  glint (assoc 5 0xffffff))]
        (assoc rig :palette pal
               :parts (mapv #(assoc-in % [:sprite :palette] pal) (:parts rig))))
      rig)))

(defn draw-organism
  "A robot or a virus as pixel sprites from its genome. A robot is a rig
  of parts (life/rig): head, body, arms and what it stands on, each its
  own sprite, from its body proteins, in its family's colours, with eyes
  green, red or blue for its state; infected robots glitch. A virus is a
  small hot packet that flickers (life/sprite)."
  [{:mote/keys [x y vx organism] id :db/id} {:keys [t width height pixel]}]
  (let [pixel  (or pixel 1)
        virus? (= :virus (:kind organism))
        rig    (when-not virus? (sparkle (life/rig organism) (+ t (* 0.9 (mod (or id 0) 7)))))
        s      (or rig (life/sprite organism))
        k      (if (> pixel 1) 1 2)
        u      (* k pixel)
        sw     (* u (:w s))
        sh     (* u (:h s))
        bob    (if virus? 0 (* pixel (Math/round (sin (+ (* 4 t) (* 10 x))))))
        px     (- (* x width) (/ sw 2))
        py     (+ bob (- (* y height) (/ sh 2)))
        flip   (neg? (or vx 0))
        glitch (cond virus? 0.3 (= :I (:state organism)) 0.25 :else 0)
        glow   (if virus? 0xff44cc (hsl (or (:hue organism) 0) 0.8 0.6))]
    (cons
     {:shape :circle :x (* x width) :y (* y height) :r (* 0.6 (max sw sh))
      :color glow :alpha (if virus? (+ 0.1 (* 0.08 (sin (* 9 t)))) 0.1)}
     (if rig
       (for [{:keys [part sprite] ox :x oy :y} (:parts rig)]
         {:shape :sprite :sprite sprite :scale k :flip flip :glitch glitch :spring [id part]
          :x (if flip (+ px (- sw (* u (+ ox (:w sprite))))) (+ px (* u ox)))
          :y (+ py (* u oy) (if (= part :head) (* pixel (Math/round (sin (+ (* 4 t) (* 10 x) 0.8)))) 0))})
       [{:shape :sprite :x px :y py :sprite s :scale k :flip flip :glitch glitch}]))))

(defn draw-census
  "The server's census, lately: susceptible, infected and recovered hosts,
  and free viruses, as lines in the bottom-left corner of the view. The
  :hud layer stays put when the world pans and zooms."
  [{:keys [height view-height]}]
  (when-let [{:keys [history]} (page/census)]
    (let [rows   (take-last 60 history)
          top    (max 1 (reduce max 1 (map #(reduce max 1 %) rows)))
          w 180 h 56 x0 12 y0 (- (or view-height height) 12)
          px     (fn [i] (+ x0 (* w (/ i (max 1 (dec (count rows)))))))
          py     (fn [v] (- y0 (* h (/ v top))))]
      (concat
       [{:shape :rect :layer :hud :x (- x0 6) :y (- y0 h 6) :w (+ w 12) :h (+ h 12) :color 0x000000 :alpha 0.35}]
       (for [[k hue] [[0 130] [1 0] [2 210] [3 300]]
             [i [a b]] (map-indexed vector (partition 2 1 rows))]
         {:shape :line :layer :hud :x1 (px i) :y1 (py (nth a k)) :x2 (px (inc i)) :y2 (py (nth b k))
          :width 2 :color (hsl hue 0.8 0.6) :alpha 0.9})))))

;; == step ==
;; Move every mote, bounce it off the edges, and sing on each bounce (a
;; mote with a melody sings the next note of it). Robots walk in short
;; bursts and pause in between; on the home station they keep inside the
;; walls and now and then walk to another room. The robot whose profile
;; is open (frame :picked) stands still. A mote in a portal's mouth is thrown in. Viruses
;; infect the hosts they touch. The number of plain motes drifts one per
;; frame toward the Motes slider.

(defn motes [db]
  (d/q '[:find [(pull ?e [*]) ...] :where [?e :mote/x]] db))

(defn bounce [p v]
  (cond
    (< p 0) [(- p) (Math/abs v) true]
    (> p 1) [(- 2 p) (- (Math/abs v)) true]
    :else   [p v false]))

(def walk
  "How robots walk: bursts and pauses as [shortest longest] seconds, and
  how fast a burst goes, in canvas heights a second."
  {:burst [0.3 1.1] :pause [0.4 1.8] :speed 0.12})

(defn robot? [m]
  (= :host (keyword (:kind (:mote/organism m)))))

(defn between [[lo hi]] (+ lo (rand (- hi lo))))

(defn on-station?
  "Is the canvas showing home, where the station's walls count?"
  []
  (= "home" (or (:canvas (page/environments)) "home")))

(defn next-leg
  "A robot's next leg. After a burst or a trip comes a pause. After a
  pause, on the station, now and then a trip to another room along the
  corridors (life/path); otherwise a burst in a new direction: half the
  time straight along an axis, and otherwise its last heading turned by
  up to a quarter turn either way."
  [{:mote/keys [x y vx vy paused path]} t station?]
  (cond
    (seq path) {}
    (not paused) {:mote/paused true :mote/until (+ t (between (:pause walk)))}
    (and station? (< (rand) 0.3))
    (if-let [route (life/path [x y] (life/random-spot))]
      {:mote/path route :mote/paused false :mote/until (+ t 30)}
      {:mote/until (+ t 0.5)})
    :else
    (let [a (if (< (rand) 0.5)
              (* 0.5 Math/PI (rand-int 4))
              (+ (Math/atan2 (or vy 0) (or vx 0)) (* (- (rand) 0.5) Math/PI)))
          v (* (:speed walk) (+ 0.6 (rand 0.8)))]
      {:mote/vx (* v (cos a)) :mote/vy (* v (sin a))
       :mote/paused false :mote/until (+ t (between (:burst walk)))})))

(defn follow
  "Head for the next point on a robot's path; drop it once there. When the
  path runs out, pause."
  [{:mote/keys [x y path]} {:keys [t width height]}]
  (let [[px py] (first path)
        dx (* (- px x) width) dy (* (- py y) height)
        d  (Math/hypot dx dy)
        v  (:speed walk)]
    (if (< d 3)
      (if (next path)
        {:mote/path (vec (rest path))}
        {:mote/path [] :mote/paused true :mote/until (+ t (between (:pause walk)))})
      {:mote/vx (* v (/ dx d)) :mote/vy (* v (/ dy d))})))

(defn walk-step
  "Where a robot is after dt: standing still while picked or paused,
  otherwise moving along its heading (or its path), the same speed across
  and down. On the station a burst that would walk into a wall stops
  short and pauses."
  [{:mote/keys [x y until] :as m} {:keys [t dt width height picked settings] :as frame}]
  (let [station? (on-station?)
        leg   (if (or (>= t (or until 0)) (seq (:mote/path m))) (next-leg m t station?) {})
        m     (merge m leg)
        leg   (if (seq (:mote/path m)) (merge leg (follow m frame)) leg)
        m     (merge m leg)
        still (or (= picked (:db/id m)) (:mote/paused m))
        k     (* (:speed settings) dt (if still 0 1))
        side  (min width height)
        [nx vx hit-x] (bounce (+ x (* k (:mote/vx m) (/ side (max 1 width)))) (:mote/vx m))
        [ny vy hit-y] (bounce (+ y (* k (:mote/vy m) (/ side (max 1 height)))) (:mote/vy m))
        wall? (and station? (not still) (empty? (:mote/path m))
                   (life/walkable? x y) (not (life/walkable? nx ny)))]
    (if wall?
      {:tx (merge leg {:db/id (:db/id m) :mote/paused true :mote/until (+ t (between (:pause walk)))})}
      {:tx  (merge leg {:db/id (:db/id m) :mote/x nx :mote/y ny :mote/vx vx :mote/vy vy})
       :hit (or hit-x hit-y)})))

(defn step [db {:keys [dt height settings] :as frame}]
  (let [ms     (motes db)
        ps     (portals db)
        speed  (:speed settings)
        sick   (infections db frame)
        moved  (for [{:keys [db/id mote/x mote/y mote/vx mote/vy mote/notes] :as m} ms]
                 (if-let [p (and (not= id (:picked frame)) (falls-into ps m frame))]
                   {:tx [:db/retractEntity id] :throw [(:portal/id p) (mote->data m)]}
                   (let [{:keys [tx hit]}
                         (if (robot? m)
                           (walk-step m frame)
                           (let [[x vx hit-x] (bounce (+ x (* vx speed dt)) vx)
                                 [y vy hit-y] (bounce (+ y (* vy speed dt)) vy)]
                             {:tx  {:db/id id :mote/x x :mote/y y :mote/vx vx :mote/vy vy}
                              :hit (or hit-x hit-y)}))]
                     {:tx   (cond-> tx
                              (and hit (seq notes)) (assoc :mote/notes (conj (vec (rest notes)) (first notes))))
                      :note (when hit (or (first notes) (note-at (* (:mote/y tx) height) height)))})))
        plain  (remove :mote/organism ms)
        extra  (- (count plain) (int (:count settings)))]
    {:tx    (concat (map :tx moved)
                    (:tx sick)
                    (crowd db)
                    (cond
                      (pos? extra) [[:db/retractEntity (:db/id (first plain))]]
                      (neg? extra) [(new-mote (rand) (rand))]
                      :else        []))
     :notes (concat (keep :note moved) (:notes sick))
     :throw (for [[portal thrown] (group-by first (keep :throw moved))]
              {:portal portal :motes (mapv second thrown)})}))

;; == draw ==
;; The environment's floor, its bloom if it has one, the portals, then each mote as a soft halo and a bright core, coloured
;; by its speed (and by its own hue, once a portal has given it one). A
;; mote with a program of its own runs it every frame to pulse and shift.
;; Hosts and viruses are drawn as the life cell says, over the census.

(defn draw-backdrop
  "The floor of the environment the canvas shows, in canvas pixels: deck
  plates on the home station, sea and jungle on the marsh planet, ice
  and craters on the highlands moon, open space anywhere else."
  [{:keys [width height pixel]}]
  (let [pixel (or pixel 1)
        env   (or (:canvas (page/environments)) "home")]
    (when (> pixel 1)
      [{:shape :sprite :layer :back :x 0 :y 0 :scale 1
        :sprite (life/backdrop env (Math/ceil (/ width pixel)) (Math/ceil (/ height pixel)))}])))

(def hex-digit (zipmap "0123456789abcdef" (range 16)))

(defn draw-bloom
  "Where the environment the canvas shows grows its food as a Lenia
  bloom, the bloom: a pale green wash, brightest where it's thickest.
  The server sends it as one hex digit a cell, 32 by 32."
  [{:keys [width height]}]
  (let [view (page/environments)
        id   (or (:canvas view) "home")
        pic  (some #(when (= id (:id %)) (:bloom %)) (:envs view))
        n    32
        cw   (/ width n)
        ch   (/ height n)]
    (when (string? pic)
      (for [i (range (min (count pic) (* n n)))
            :let [v (get hex-digit (nth pic i) 0)]
            :when (> v 2)]
        {:shape :rect :x (* cw (mod i n)) :y (* ch (quot i n)) :w (+ cw 0.5) :h (+ ch 0.5)
         :color 0x9ccc65 :alpha (* 0.03 v)}))))

(defn draw [db {:keys [t width height settings] :as frame}]
  (let [hue  (:hue settings)
        size (:size settings)]
    (concat
     (draw-backdrop frame)
     (draw-bloom frame)
     (draw-portals db frame)
     (draw-census frame)
     (for [{:mote/keys [x y vx vy r form organism] mote-hue :mote/hue :as m} (motes db)
           :let [own    (animate form t)
                 colour (mote-colour (+ (or mote-hue hue) (:hue own)) (* 4 (Math/hypot vx vy)))
                 px     (* x width)
                 py     (* y height)
                 radius (* size r (:r own))
                 alpha  (:alpha own)]
           shape (if organism
                   (draw-organism m frame)
                   [{:shape :circle :x px :y py :r (* 3 radius) :color colour :alpha 0.1}
                    {:shape :circle :x px :y py :r radius :color colour :alpha alpha}])]
       shape))))

;; == tap ==
;; A click throws a burst of motes from where you clicked, with a chord.
;; They drift back down to the Motes count one per frame.

(defn tap [db {:keys [x y width height t]}]
  {:tx    (vec (repeatedly 16 #(assoc (new-mote (/ x width) (/ y height)) :mote/born t)))
   :notes [(note-at y height) (note-at (* 0.6 y) height)]})

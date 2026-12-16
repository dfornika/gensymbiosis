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
;; frame is {:t :dt :width :height :settings}; settings maps each control's
;; :id to its value. A shape is {:shape :circle :x :y :r :color :alpha},
;; {:shape :rect :x :y :w :h :color :alpha} or
;; {:shape :line :x1 :y1 :x2 :y2 :width :color :alpha}.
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

(defn draw-portals [db {:keys [t width height]}]
  (let [ps    (portals db)
        by-id (into {} (map (juxt :portal/id identity)) ps)
        r     (* mouth (min width height))
        px    (fn [p kx ky] [(* width (kx p)) (* height (ky p))])]
    (concat
     ;; A faint thread from each portal's far side to the portal it feeds.
     (for [p ps
           :let [nxt (get by-id (:portal/to p))]
           :when nxt
           :let [[x1 y1] (px p :portal/ox :portal/oy)
                 [x2 y2] (px nxt :portal/x :portal/y)]]
       {:shape :line :x1 x1 :y1 y1 :x2 x2 :y2 y2 :width 2
        :color (hsl (portal-hue p) 0.8 0.6) :alpha 0.4})
     (mapcat (fn [p]
               (let [c       (hsl (portal-hue p) 0.9 0.62)
                     [x y]   (px p :portal/x :portal/y)
                     [ox oy] (px p :portal/ox :portal/oy)
                     wobble  (+ 1 (* 0.08 (sin (* 3 t))))]
                 [{:shape :line :x1 x :y1 y :x2 ox :y2 oy :width 1 :color c :alpha 0.12}
                  {:shape :circle :x x :y y :r (* 1.5 r) :color c :alpha 0.1}
                  {:shape :ring :x x :y y :r (* r wobble) :width 3 :color c :alpha 0.9}
                  {:shape :ring :x ox :y oy :r (* 0.45 r) :width 2 :color c :alpha 0.7}
                  {:shape :circle :x ox :y oy :r (* 0.15 r) :color c :alpha 0.9}]))
             ps))))

;; == life ==
;; Hosts and (computer) viruses, from the world that lives on the server.
;; Now and then one comes out of a portal, a mote carrying an :organism;
;; one that falls into a portal goes back into the server's world. Here
;; they drift, and a virus that touches a host that isn't infected or
;; immune infects it, splicing its genes into the host's genome, as on the
;; server. A host is a disc in its family's colour with a ring for its
;; state: green susceptible, red infected, blue recovered. A virus is a
;; small square. life/... is the server's genome code: genomes are bytes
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

(defn draw-organism [{:mote/keys [x y vx vy r organism]} {:keys [width height settings]}]
  (let [px (* x width) py (* y height)
        size (:size settings)
        c  (hsl (or (:hue organism) 0) 0.75 0.6)]
    (if (= :virus (:kind organism))
      (let [s (* 1.6 size r)]
        [{:shape :rect :x (- px (/ s 2)) :y (- py (/ s 2)) :w s :h s :color c :alpha 0.95}])
      (let [radius (* size r)]
        [{:shape :circle :x px :y py :r (* 2.2 radius) :color c :alpha 0.12}
         {:shape :circle :x px :y py :r radius :color c :alpha 0.95}
         {:shape :ring :x px :y py :r (* 1.4 radius) :width 2
          :color (hsl (get state-hues (or (:state organism) :S) 130) 0.9 0.55) :alpha 0.9}]))))

(defn draw-census
  "The server's census, lately: susceptible, infected and recovered hosts,
  and free viruses, as lines in the bottom-left corner."
  [{:keys [height]}]
  (when-let [{:keys [history]} (page/census)]
    (let [rows   (take-last 60 history)
          top    (max 1 (reduce max 1 (map #(reduce max 1 %) rows)))
          w 180 h 56 x0 12 y0 (- height 12)
          px     (fn [i] (+ x0 (* w (/ i (max 1 (dec (count rows)))))))
          py     (fn [v] (- y0 (* h (/ v top))))]
      (concat
       [{:shape :rect :x (- x0 6) :y (- y0 h 6) :w (+ w 12) :h (+ h 12) :color 0x000000 :alpha 0.35}]
       (for [[k hue] [[0 130] [1 0] [2 210] [3 300]]
             [i [a b]] (map-indexed vector (partition 2 1 rows))]
         {:shape :line :x1 (px i) :y1 (py (nth a k)) :x2 (px (inc i)) :y2 (py (nth b k))
          :width 2 :color (hsl hue 0.8 0.6) :alpha 0.9})))))

;; == step ==
;; Move every mote, bounce it off the edges, and sing on each bounce (a
;; mote with a melody sings the next note of it). A mote in a portal's
;; mouth is thrown in. Viruses infect the hosts they touch. The number of
;; plain motes drifts one per frame toward the Motes slider.

(defn motes [db]
  (d/q '[:find [(pull ?e [*]) ...] :where [?e :mote/x]] db))

(defn bounce [p v]
  (cond
    (< p 0) [(- p) (Math/abs v) true]
    (> p 1) [(- 2 p) (- (Math/abs v)) true]
    :else   [p v false]))

(defn step [db {:keys [dt height settings] :as frame}]
  (let [ms     (motes db)
        ps     (portals db)
        speed  (:speed settings)
        sick   (infections db frame)
        moved  (for [{:keys [db/id mote/x mote/y mote/vx mote/vy mote/notes] :as m} ms]
                 (if-let [p (falls-into ps m frame)]
                   {:tx [:db/retractEntity id] :throw [(:portal/id p) (mote->data m)]}
                   (let [[x vx hit-x] (bounce (+ x (* vx speed dt)) vx)
                         [y vy hit-y] (bounce (+ y (* vy speed dt)) vy)
                         hit (or hit-x hit-y)]
                     {:tx   (cond-> {:db/id id :mote/x x :mote/y y :mote/vx vx :mote/vy vy}
                              (and hit (seq notes)) (assoc :mote/notes (conj (vec (rest notes)) (first notes))))
                      :note (when hit (or (first notes) (note-at (* y height) height)))})))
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
;; The portals, then each mote as a soft halo and a bright core, coloured
;; by its speed (and by its own hue, once a portal has given it one). A
;; mote with a program of its own runs it every frame to pulse and shift.
;; Hosts and viruses are drawn as the life cell says, over the census.

(defn draw [db {:keys [t width height settings] :as frame}]
  (let [hue  (:hue settings)
        size (:size settings)]
    (concat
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

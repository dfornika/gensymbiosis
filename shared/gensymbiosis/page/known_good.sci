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
;; page/read (EDN text to data) and page/compile (source text to a
;; function, cached). The code view's server tab goes the other way.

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
  [{:mote/keys [r hue vx vy notes form gen]}]
  (cond-> {:r r :vx vx :vy vy}
    hue   (assoc :hue hue)
    notes (assoc :notes notes)
    form  (assoc :form (page/read form))
    gen   (assoc :gen gen)))

(defn data->mote
  "Plain data back into a mote, at x, y. It keeps its heading."
  [x y t {:keys [r hue vx vy notes form gen]}]
  (let [v     (Math/hypot (or vx 0) (or vy 0))
        a     (* 2 Math/PI (rand))
        scale (if (> v 0.4) (/ 0.4 v) 1)
        [vx vy] (if (> v 0.01) [(* scale vx) (* scale vy)] [(* 0.12 (cos a)) (* 0.12 (sin a))])]
    (cond-> {:mote/x x :mote/y y :mote/vx vx :mote/vy vy :mote/r (or r 1) :mote/born t}
      hue         (assoc :mote/hue hue)
      (seq notes) (assoc :mote/notes (vec notes))
      form        (assoc :mote/form (pr-str form))
      gen         (assoc :mote/gen gen))))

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

;; == step ==
;; Move every mote, bounce it off the edges, and sing on each bounce (a
;; mote with a melody sings the next note of it). A mote in a portal's
;; mouth is thrown in. The number of motes drifts one per frame toward the
;; Motes slider.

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
        moved  (for [{:keys [db/id mote/x mote/y mote/vx mote/vy mote/notes] :as m} ms]
                 (if-let [p (falls-into ps m frame)]
                   {:tx [:db/retractEntity id] :throw [(:portal/id p) (mote->data m)]}
                   (let [[x vx hit-x] (bounce (+ x (* vx speed dt)) vx)
                         [y vy hit-y] (bounce (+ y (* vy speed dt)) vy)
                         hit (or hit-x hit-y)]
                     {:tx   (cond-> {:db/id id :mote/x x :mote/y y :mote/vx vx :mote/vy vy}
                              (and hit (seq notes)) (assoc :mote/notes (conj (vec (rest notes)) (first notes))))
                      :note (when hit (or (first notes) (note-at (* y height) height)))})))
        extra  (- (count ms) (int (:count settings)))]
    {:tx    (concat (map :tx moved)
                    (cond
                      (pos? extra) [[:db/retractEntity (:db/id (first ms))]]
                      (neg? extra) [(new-mote (rand) (rand))]
                      :else        []))
     :notes (keep :note moved)
     :throw (for [[portal thrown] (group-by first (keep :throw moved))]
              {:portal portal :motes (mapv second thrown)})}))

;; == draw ==
;; The portals, then each mote as a soft halo and a bright core, coloured
;; by its speed (and by its own hue, once a portal has given it one). A
;; mote with a program of its own runs it every frame to pulse and shift.

(defn draw [db {:keys [t width height settings] :as frame}]
  (let [hue  (:hue settings)
        size (:size settings)]
    (concat
     (draw-portals db frame)
     (for [{:mote/keys [x y vx vy r form] mote-hue :mote/hue} (motes db)
           :let [own    (animate form t)
                 colour (mote-colour (+ (or mote-hue hue) (:hue own)) (* 4 (Math/hypot vx vy)))
                 px     (* x width)
                 py     (* y height)
                 radius (* size r (:r own))
                 alpha  (:alpha own)]
           shape [{:shape :circle :x px :y py :r (* 3 radius) :color colour :alpha 0.1}
                  {:shape :circle :x px :y py :r radius :color colour :alpha alpha}]]
       shape))))

;; == tap ==
;; A click throws a burst of motes from where you clicked, with a chord.
;; They drift back down to the Motes count one per frame.

(defn tap [db {:keys [x y width height t]}]
  {:tx    (vec (repeatedly 16 #(assoc (new-mote (/ x width) (/ y height)) :mote/born t)))
   :notes [(note-at y height) (note-at (* 0.6 y) height)]})

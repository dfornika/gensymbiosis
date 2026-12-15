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
;; frame is {:t :dt :width :height :settings}; settings maps each control's
;; :id to its value. A shape is {:shape :circle :x :y :r :color :alpha},
;; {:shape :rect :x :y :w :h :color :alpha} or
;; {:shape :line :x1 :y1 :x2 :y2 :width :color :alpha}.
;; Colours are numbers like 0xff8800; (hsl hue saturation lightness) makes
;; one from 0-360, 0-1, 0-1. Notes are names like "C4", played when Sound
;; is on. d is datascript.core; Math is JavaScript's Math.
;;
;; page/... reaches past the program: page/db, page/set-setting!,
;; page/cell, page/set-cell!, page/send! (code for the server to eval),
;; page/report! (data for it), page/every!, page/stop! and page/log!. The
;; code view's server tab goes the other way.

(def schema
  {:setting/id {:db/unique :db.unique/identity}})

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

;; == step ==
;; Move every mote, bounce it off the edges, and sing on each bounce. The
;; number of motes drifts one per frame toward the Motes slider.

(defn motes [db]
  (d/q '[:find [(pull ?e [*]) ...] :where [?e :mote/x]] db))

(defn bounce [p v]
  (cond
    (< p 0) [(- p) (Math/abs v) true]
    (> p 1) [(- 2 p) (- (Math/abs v)) true]
    :else   [p v false]))

(defn step [db {:keys [dt height settings]}]
  (let [ms     (motes db)
        speed  (:speed settings)
        moved  (for [{:keys [db/id mote/x mote/y mote/vx mote/vy]} ms]
                 (let [[x vx hit-x] (bounce (+ x (* vx speed dt)) vx)
                       [y vy hit-y] (bounce (+ y (* vy speed dt)) vy)]
                   {:tx   {:db/id id :mote/x x :mote/y y :mote/vx vx :mote/vy vy}
                    :note (when (or hit-x hit-y) (note-at (* y height) height))}))
        extra  (- (count ms) (int (:count settings)))]
    {:tx    (concat (map :tx moved)
                    (cond
                      (pos? extra) [[:db/retractEntity (:db/id (first ms))]]
                      (neg? extra) [(new-mote (rand) (rand))]
                      :else        []))
     :notes (keep :note moved)}))

;; == draw ==
;; Each mote is a soft halo and a bright core, coloured by its speed.

(defn draw [db {:keys [width height settings]}]
  (let [hue  (:hue settings)
        size (:size settings)]
    (for [{:mote/keys [x y vx vy r]} (motes db)
          :let [colour (mote-colour hue (* 4 (Math/hypot vx vy)))
                px     (* x width)
                py     (* y height)
                radius (* size r)]
          shape [{:shape :circle :x px :y py :r (* 3 radius) :color colour :alpha 0.1}
                 {:shape :circle :x px :y py :r radius :color colour :alpha 0.9}]]
      shape)))

;; == tap ==
;; A click throws a burst of motes from where you clicked, with a chord.
;; They drift back down to the Motes count one per frame.

(defn tap [db {:keys [x y width height]}]
  {:tx    (vec (repeatedly 16 #(new-mote (/ x width) (/ y height))))
   :notes [(note-at y height) (note-at (* 0.6 y) height)]})

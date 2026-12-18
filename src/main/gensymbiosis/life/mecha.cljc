(ns gensymbiosis.life.mecha
  "A robot drawn large as a mecha: an original, anime-style suit of
  armour put together from parts, each picked by its genes.

  Like the pixel sprites (gensymbiosis.life.sprites), each body region
  takes its shape from a seeded random made from one quarter of the
  genome's bytes, so close relatives look alike and a mutation mostly
  changes one region: the head from the first quarter, the torso from the
  second, the shoulders from the third and the limbs from the last. The
  proteins it makes decide the rest: antennae grow swept horns from its
  temples, a dish sits on the side of its head, tanks ride on its back,
  panels light up its chest, an arm protein gives it heavy arms with
  claws, and it stands on legs, a tread or a wheel, or hovers on a
  thruster skirt. Colours: light armour from its lineage's hue, trim in
  its faction's colour, and eyes that show its state.

  `mecha` gives the picture as data, {:w :h :shapes [...]}, each shape
  {:d path :fill colour :part kw} or {:circle [x y r] :fill colour}, drawn
  in order with thick dark outlines; `silhouette` gives the outline of the
  same robot as a few polygons, small enough for the tactical canvas."
  (:require [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.places :as places]))

(def w 120)
(def h 150)
(def mid (/ w 2))

;; ---------------------------------------------------------------------------
;; Seeds, as in the sprites: Park-Miller, so the page and the server agree.

(defn- step [seed]
  (let [s (mod (* 16807 (max 1 seed)) 2147483647)]
    [(/ s 2147483647.0) s]))

(defn- hash-bytes [bs]
  (reduce (fn [acc b] (mod (+ (* acc 31) (long b) 7) 2147483647)) 17 bs))

(defn- quarter-seed
  "A seed from quarter `i` of the genome, salted."
  [genome i salt]
  (let [g (vec genome) n (count g)
        a (quot (* i n) 4) b (quot (* (inc i) n) 4)]
    (hash-bytes (conj (subvec g a (max a b)) salt))))

(defn- draws
  "`k` numbers 0-1 from `seed`."
  [seed k]
  (loop [s seed out []]
    (if (= k (count out))
      out
      (let [[n s'] (step s)] (recur s' (conj out n))))))

(defn- pick [v n] (nth v (min (dec (count v)) (long (* n (count v))))))

(defn- lerp [a b n] (+ a (* n (- b a))))

;; ---------------------------------------------------------------------------
;; Shapes. Points are given for the left half (x up to `mid`) and mirrored.

(defn- r1 [x]
  (let [v (/ (Math/round (* 10.0 x)) 10.0)]
    (if (== v (Math/floor v)) (long v) v)))

(defn- path [pts]
  (str "M" (apply str (interpose "L" (map (fn [[x y]] (str (r1 x) " " (r1 y))) pts))) "Z"))

(defn- flip [pts] (mapv (fn [[x y]] [(- w x) y]) pts))

(defn- whole
  "Left-half points that meet the centre line, joined with their mirror:
  one symmetric outline."
  [pts]
  (into (vec pts) (reverse (flip pts))))

(defn- scale-about [pts [cx cy] k]
  (mapv (fn [[x y]] [(+ cx (* k (- x cx))) (+ cy (* k (- y cy)))]) pts))

(defn- widen
  "Points pushed out from the centre line by factor `k`."
  [pts k]
  (mapv (fn [[x y]] [(- mid (* k (- mid x))) y]) pts))

(defn- shift [pts dx dy] (mapv (fn [[x y]] [(+ x dx) (+ y dy)]) pts))

(defn- pair
  "A left-side piece and its mirror on the right: the left lit, the right
  in shade, for the cel shading."
  [part pts lit shade]
  [{:part part :d (path pts) :fill lit}
   {:part part :d (path (flip pts)) :fill shade}])

(defn- split
  "A symmetric piece in two halves, lit on the left, shaded on the right."
  [part pts lit shade]
  (let [left  (into (vec pts) [[mid (second (last pts))] [mid (second (first pts))]])]
    [{:part part :d (path left) :fill lit}
     {:part part :d (path (flip left)) :fill shade}]))

;; ---------------------------------------------------------------------------
;; Colours

(defn- hex [c]
  (let [s (str "000000" #?(:clj (Integer/toHexString c) :cljs (.toString c 16)))]
    (str "#" (subs s (- (count s) 6)))))

(defn- hsl
  "Hue 0-360, saturation and lightness 0-1, as a #rrggbb string."
  [hue s l]
  (let [hue (/ (mod hue 360) 360.0)
        q   (if (< l 0.5) (* l (+ 1 s)) (- (+ l s) (* l s)))
        p   (- (* 2 l) q)
        ch  (fn [t]
              (let [t (cond (neg? t) (inc t) (> t 1) (dec t) :else t)]
                (cond (< t (/ 1 6.0)) (+ p (* (- q p) 6 t))
                      (< t 0.5)       q
                      (< t (/ 2 3.0)) (+ p (* (- q p) (- (/ 2 3.0) t) 6))
                      :else           p)))
        b   (fn [x] (long (Math/round (* 255.0 (max 0 (min 1 x))))))]
    (hex (+ (* 65536 (b (ch (+ hue (/ 1 3.0)))))
            (* 256 (b (ch hue)))
            (b (ch (- hue (/ 1 3.0))))))))

(def eye-colours {:S "#7dffb0" :I "#ff4a3d" :R "#6cc8ff" :latent "#c07bff"})

(defn colours
  "Armour from the lineage's hue, trim in the faction's colour."
  [hue faction state]
  (let [place (some #(when (= (str faction) (:id %)) %) places/places)
        trim  (if place (hex (:colour place)) (hsl (+ 180 hue) 0.75 0.55))]
    {:outline "#120d18"
     :lit     (hsl hue 0.22 0.88)
     :armour  (hsl hue 0.25 0.72)
     :shade   (hsl hue 0.3 0.52)
     :deep    (hsl hue 0.35 0.36)
     :frame   (hsl 232 0.14 0.24)
     :frame-l (hsl 232 0.12 0.36)
     :colour  (hsl hue 0.62 0.5)
     :colour-s (hsl hue 0.6 0.36)
     :trim    trim
     :eye     (get eye-colours state "#ffe066")}))

;; ---------------------------------------------------------------------------
;; The parts

(def head-kinds [:wedge :visor :mono :ridge])
(def torso-kinds [:broad :taper :core])
(def shoulder-kinds [:round :block :spike])

(defn plan
  "What the robot is made of, from its genome and the parts it makes: a
  map of choices and sizes, all from the genome."
  [genome parts]
  (let [parts (set parts)
        [h0 h1 h2]     (draws (quarter-seed genome 0 11) 3)
        [t0 t1 t2]     (draws (quarter-seed genome 1 12) 3)
        [s0 s1 s2]     (draws (quarter-seed genome 2 13) 3)
        [l0 l1 l2]     (draws (quarter-seed genome 3 14) 3)]
    {:head      (pick head-kinds h0)
     :horns     (when (parts :antenna) (lerp 0.7 1.25 h1))
     :dish      (boolean (parts :dish))
     :brow      (lerp 0.9 1.1 h2)
     :torso     (pick torso-kinds t0)
     :chest     (lerp 0.92 1.14 t1)
     :vents     (inc (long (* 3 t2)))
     :lights    (boolean (parts :panel))
     :tanks     (boolean (parts :tank))
     :shoulders (pick shoulder-kinds s0)
     :pauldron  (lerp 0.85 1.2 s1)
     :stripe    (> s2 0.45)
     :arms      (if (parts :arm) :heavy :light)
     :stance    (or (some parts [:tread :wheel :legs]) :hover)
     :leg       (lerp 0.94 1.06 l0)
     :knee      (> l1 0.5)
     :limb      (lerp 0.9 1.15 l2)}))

(defn- head-outline [kind brow]
  (let [pts (case kind
              :wedge [[60 13] [50 18] [45 28] [48 39] [60 45]]
              :visor [[60 15] [51 16] [46 22] [46 35] [51 41] [60 43]]
              :mono  [[60 16] [52 17] [47 24] [47 37] [53 42] [60 44]]
              :ridge [[60 12] [56 14] [49 17] [46 25] [47 37] [52 42] [60 44]])]
    (widen pts brow)))

(defn- eyes [kind c]
  (case kind
    :visor [{:part :eyes :d (path (whole [[60 26] [48 25] [48 30] [60 31]])) :fill (:eye c) :glow true}]
    :mono  [{:part :eyes :d (path (whole [[60 27] [50 27] [50 31] [60 31]])) :fill (:frame c)}
            {:part :eyes :circle [mid 29 3.6] :fill (:eye c) :glow true}]
    (mapv (fn [pts] {:part :eyes :d (path pts) :fill (:eye c) :glow true})
          [[[57 29] [49 26] [50 31] [57 32]] (flip [[57 29] [49 26] [50 31] [57 32]])])))

(defn- head [{:keys [head brow horns dish]} c]
  (concat
   (when horns
     (pair :horns (scale-about [[49 22] [33 6] [36 5] [52 19]] [50 20] horns) (:trim c) (:trim c)))
   (when dish
     [{:part :dish :d (path [[76 22] [90 12] [94 18] [92 30] [86 36] [76 30]]) :fill (:frame-l c)}
      {:part :dish :circle [87 24 2.4] :fill (:eye c) :glow true}])
   (split :head (subvec (head-outline head brow) 0 (dec (count (head-outline head brow)))) (:lit c) (:armour c))
   (when (= head :ridge)
     [{:part :head :d (path (whole [[60 10] [57 12] [57 26] [60 26]])) :fill (:trim c)}])
   [{:part :face :d (path (whole [[60 34] [54 35] [55 41] [60 43]])) :fill (:frame-l c)}]
   (eyes head c)))

(defn- torso-outline [kind]
  (case kind
    :broad [[60 46] [38 48] [33 60] [39 74] [50 80]]
    :taper [[60 46] [40 47] [37 58] [45 72] [51 80]]
    :core  [[60 46] [42 49] [35 61] [43 71] [49 80]]))

(defn- torso [{:keys [torso chest vents lights tanks stripe]} c]
  (let [out (widen (torso-outline torso) chest)]
    (concat
     (when tanks
       (pair :tanks [[45 40] [36 42] [34 70] [41 74] [47 70]] (:frame-l c) (:frame c)))
     [{:part :waist :d (path (whole [[60 76] [50 76] [49 92] [60 92]])) :fill (:frame c)}]
     (for [i (range vents)]
       {:part :waist :d (path (whole [[60 (+ 80 (* 3.4 i))] [52 (+ 80 (* 3.4 i))] [52 (+ 81.6 (* 3.4 i))] [60 (+ 81.6 (* 3.4 i))]]))
        :fill (:frame-l c)})
     (split :torso (vec out) (:colour c) (:colour-s c))
     ;; The chest plates over it, in the light armour.
     (split :chest (vec (widen [[60 49] [44 50] [41 59] [47 66] [60 67]] chest)) (:lit c) (:armour c))
     (when stripe
       [{:part :chest :d (path (whole [[60 49] [56 49] [56 67] [60 67]])) :fill (:trim c)}])
     (if (= torso :core)
       [{:part :core :circle [mid 70 4.2] :fill (:eye c) :glow true}]
       [{:part :collar :d (path (whole [[60 44] [50 45] [50 49] [60 49]])) :fill (:frame c)}])
     (when lights
       (for [[x y] [[48 56] [50 61] [52 66]]
             pts [[[x y] [(+ x 4) y] [(+ x 4) (+ y 2.4)] [x (+ y 2.4)]]]
             side [pts (flip pts)]]
         {:part :lights :d (path side) :fill (:eye c) :glow true}))
     ;; Hip armour.
     (pair :hips [[58 88] [44 88] [40 102] [50 104] [58 96]] (:lit c) (:armour c)))))

(defn- shoulder-outline [kind]
  (case kind
    :round [[45 46] [35 43] [26 47] [22 57] [27 64] [39 63] [45 56]]
    :block [[46 45] [24 43] [21 60] [29 66] [45 62]]
    :spike [[46 45] [30 44] [20 34] [24 46] [21 60] [29 66] [45 62]]))

(defn- arms [{:keys [arms limb shoulders pauldron]} c]
  (let [k     (if (= arms :heavy) 1.25 1.0)
        thick (fn [pts] (mapv (fn [[x y]] [(- 31 (* k limb (- 31 x))) y]) pts))
        upper (thick [[36 60] [27 60] [26 79] [35 79]])
        fore  (thick [[37 78] [25 78] [23 101] [36 103]])
        hand  (if (= arms :heavy)
                [[36 101] [24 100] [19 112] [25 109] [29 104] [33 112] [38 104]]
                [[34 101] [26 101] [26 109] [34 109]])
        sp    (scale-about (shoulder-outline shoulders) [37 54] pauldron)]
    (concat
     (pair :arms upper (:frame-l c) (:frame c))
     (pair :arms fore (:lit c) (:armour c))
     (pair :hands hand (:frame-l c) (:frame c))
     (pair :shoulders sp (:lit c) (:armour c))
     (pair :shoulders (scale-about (vec (take 3 (shoulder-outline shoulders))) [37 54] pauldron) (:trim c) (:trim c)))))

(defn- legs [{:keys [stance leg knee]} c]
  (let [L (fn [pts] (mapv (fn [[x y]] [x (+ 96 (* leg (- y 96)))]) pts))]
    (case stance
      :legs  (concat
              (pair :legs (L [[57 98] [44 98] [42 119] [55 121]]) (:frame-l c) (:frame c))
              (pair :legs (L [[57 124] [43 124] [40 142] [57 142]]) (:lit c) (:armour c))
              (pair :legs (L [[59 140] [36 140] [33 148] [59 148]]) (:armour c) (:shade c))
              (pair :knees (L (if knee [[56 115] [42 113] [40 121] [46 129] [56 127]] [[56 117] [43 116] [44 126] [56 127]]))
                    (:trim c) (:trim c)))
      :tread (concat
              (pair :legs (L [[57 98] [45 98] [44 112] [57 112]]) (:frame-l c) (:frame c))
              (pair :tread (L [[58 110] [36 110] [30 128] [34 146] [58 146]]) (:lit c) (:armour c))
              (for [y [116 124 132 140] side [identity flip]]
                {:part :tread :d (path (side (L [[56 y] [36 y] [35 (+ y 2.4)] [56 (+ y 2.4)]]))) :fill (:frame c)}))
      :wheel (concat
              (pair :legs (L [[57 98] [44 98] [43 120] [56 122]]) (:frame-l c) (:frame c))
              [{:part :wheel :circle [44 (+ 96 (* leg 36)) 12] :fill (:frame c)}
               {:part :wheel :circle [76 (+ 96 (* leg 36)) 12] :fill (:frame c)}
               {:part :wheel :circle [44 (+ 96 (* leg 36)) 5] :fill (:trim c)}
               {:part :wheel :circle [76 (+ 96 (* leg 36)) 5] :fill (:trim c)}])
      :hover (concat
              [{:part :flame :d (path (whole [[60 126] [42 124] [50 148] [60 136]])) :fill (:eye c) :glow true}]
              (pair :skirt (L [[58 98] [41 98] [33 124] [58 128]]) (:lit c) (:armour c))
              (pair :skirt (L [[58 116] [38 114] [34 124] [58 128]]) (:frame-l c) (:frame c))))))

(defn mecha
  "The picture of a robot with `genome` bytes making `parts`, of lineage
  `hue`, on `faction`'s side, in `state` (:S, :I, :R or :latent):
  {:w :h :plan :colours :shapes}."
  [genome parts hue faction state]
  (let [genome (if (dna/byte-genome? genome) genome [])
        p      (plan genome parts)
        c      (colours (or hue 0) faction state)]
    {:w w :h h :plan p :colours c
     :shapes (vec (concat (legs p c) (arms p c) (torso p c) (head p c)))}))

(defn of
  "The mecha for an organism map ({:genome :hue :faction :state ...})."
  [{:keys [genome hue faction state provirus]}]
  (let [genome (if (dna/byte-genome? genome) genome [])]
    (mecha genome (:parts (dna/traits (dna/proteins genome))) hue faction
           (if (and provirus (not= :I state)) :latent state))))

;; ---------------------------------------------------------------------------
;; The tactical glyph: the same robot as a handful of outlines.

(defn- distinct-ring
  "Polygon `pts` without a point that repeats the one before it, or a
  last point that repeats the first: where a half outline meets the
  centre line, its mirror starts on the same point. A repeated point is
  a zero-length side, which line drawing (PixiJS) turns into NaN corners,
  and some phone GPUs draw those as lines to the far corner of the world."
  [pts]
  (let [same? (fn [[x1 y1] [x2 y2]] (and (< (abs (- x1 x2)) 1e-9) (< (abs (- y1 y2)) 1e-9)))
        kept  (reduce (fn [out p] (if (and (seq out) (same? (peek out) p)) out (conj out p))) [] pts)]
    (if (and (> (count kept) 1) (same? (first kept) (peek kept))) (pop kept) kept)))

(defn silhouette
  "The outline of the robot planned as `p` (see `plan`), as polygons of
  points scaled to fit `size` (its height), centred on 0, 0: the head,
  the torso and shoulders, and what it stands on."
  [p size]
  (let [k     (/ size h)
        place (fn [pts] (mapv (fn [[x y]] [(* k (- x mid)) (* k (- y (/ h 2)))]) pts))
        hd    (let [o (head-outline (:head p) (:brow p))] (whole (subvec o 0 (dec (count o)))))
        body  (whole (concat (map (fn [[x y]] [x y])
                                  (scale-about (shoulder-outline (:shoulders p)) [37 54] (:pauldron p)))
                             [[50 80] [50 92] [60 92]]))
        lower (case (:stance p)
                :legs  (whole [[44 98] [40 146] [52 146] [56 104] [60 104]])
                :tread (whole [[36 106] [30 128] [34 146] [60 146]])
                :wheel (whole [[44 98] [32 140] [56 140] [60 120]])
                :hover (whole [[41 98] [33 124] [60 130]]))]
    (mapv (comp distinct-ring place) (cond-> [hd body lower]
                  (:horns p) (conj (scale-about [[49 22] [33 6] [36 5] [52 19]] [50 20] (:horns p))
                                   (flip (scale-about [[49 22] [33 6] [36 5] [52 19]] [50 20] (:horns p))))))))

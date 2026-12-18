(ns gensymbiosis.ui.galaxy
  "The Galaxy screen: the station and the planets in pixel art, with the
  gates between them, and EVA charts of how the war goes: robots per
  side on a world, each side's energy and battery, the gates' charge and
  how much of each world is infected, and today's leaderboard of time
  held on the Command Deck. Picking a world shows what the Environments panel
  used to (futures, sweeps, strains, dreams).

  Everything comes from the server's environments view (the page's socket,
  gensymbiosis.environments/view): its :galaxy samples, and each world's
  :sides and :gates."
  (:require [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.page.deck :as deck]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.environments :as environments]
            [gensymbiosis.ui.page.hooks :as hooks]
            [gensymbiosis.ui.page.wire :as wire]
            [uix.core :as uix :refer [defui $]]
            ["eva-ui" :as eva-ui]))

;; ---------------------------------------------------------------------------
;; Colours

(defn colour-of
  "Place (or faction) `id`'s colour as a number."
  [id]
  (let [i (.indexOf places/ids (str id))]
    (if (neg? i)
      (nth places/other-colours (mod (hash (str id)) (count places/other-colours)))
      (:colour (nth places/places i)))))

(defn rgb [c] [(bit-and (bit-shift-right c 16) 255) (bit-and (bit-shift-right c 8) 255) (bit-and c 255)])

(defn css
  "Colour number `c` (or [r g b]) as CSS, mixed toward black (k < 1) or
  white (k > 1)."
  ([c] (css c 1))
  ([c k]
   (let [[r g b] (if (number? c) (rgb c) c)
         f (fn [v] (js/Math.round (if (<= k 1) (* v k) (+ v (* (- 255 v) (- k 1))))))]
     (str "rgb(" (f r) "," (f g) "," (f b) ")"))))

(def tones
  "EVA-UI has five chart tones; each side gets the nearest, and Canyon
  its own pink (app.css)."
  {"home" "blue" "marsh" "mint" "highlands" "grey" "rebels" "red" "dunes" "amber" "canyon" "pink"})

(defn tone-of [id] (get tones (str id) "grey"))

;; ---------------------------------------------------------------------------
;; Where things sit

(def map-w "The map's width in pixels (drawn big, pixelated)." 200)
(def map-h 120)

(defn spots
  "Where each world sits on the map: the station in the middle, the
  planets round it on an ellipse, in the order the server lists them."
  [ids]
  (let [others (vec (remove #{"home"} ids))
        n      (count others)
        cx (/ map-w 2) cy (/ map-h 2)]
    (cond-> (into {}
                  (map-indexed
                   (fn [i id]
                     (let [a (+ (- (/ js/Math.PI 2)) (/ (* 2 js/Math.PI i) (max 1 n)))]
                       [id [(js/Math.round (+ cx (* 74 (js/Math.cos a))))
                            (js/Math.round (+ cy (* 38 (js/Math.sin a))))]]))
                   others))
      (some #{"home"} ids) (assoc "home" [cx cy]))))

;; ---------------------------------------------------------------------------
;; Drawing

(def ^:private bayer
  "A 4x4 ordered dither, 0 to 1."
  (mapv #(/ % 16) [0 8 2 10 12 4 14 6 3 11 1 9 15 7 13 5]))

(defn- dither [x y] (nth bayer (+ (bit-and x 3) (* 4 (bit-and y 3)))))

(defn- rand-of
  "A repeatable 0..1 for integer `n`."
  [n]
  (let [x (* (js/Math.sin (+ (* n 12.9898) 78.233)) 43758.5453)]
    (- x (js/Math.floor x))))

(defn- px! [^js ctx fill x y]
  (set! (.-fillStyle ctx) fill)
  (.fillRect ctx x y 1 1))

(defn- stars! [^js ctx t]
  (set! (.-fillStyle ctx) "#05040b")
  (.fillRect ctx 0 0 map-w map-h)
  (dotimes [i 90]
    (let [x (js/Math.floor (* map-w (rand-of i)))
          y (js/Math.floor (* map-h (rand-of (+ i 500))))
          tw (rand-of (+ i (js/Math.floor (/ t 700))))]
      (px! ctx (cond (> tw 0.93) "#ffffff" (> tw 0.5) "#6e6a8a" :else "#2c2a40") x y))))

(defn- planet!
  "A planet of radius `r` at [cx cy]: shaded from the top left with a
  dither, its floor's marks, and red specks for the share infected."
  [^js ctx [cx cy] r colour backdrop infected seed]
  (let [base (rgb colour)]
    (doseq [dy (range (- r) (inc r)) dx (range (- r) (inc r))
            :let [d2 (+ (* dx dx) (* dy dy))]
            :when (<= d2 (* r r))]
      (let [x (+ cx dx) y (+ cy dy)
            ;; light from the top left
            l (- 1 (/ (+ (* 0.55 (+ dx r)) (* 0.45 (+ dy r))) (* 2 r)))
            l (+ l (- (dither x y) 0.5) 0.08)
            k (cond (> l 0.78) 1.35 (> l 0.42) 1 (> l 0.18) 0.62 :else 0.38)
            k (case backdrop
                :dunes (if (zero? (mod (+ dy 40 (js/Math.floor (/ dx 4))) 4)) (* k 0.8) k)
                :ice   (if (< dy (- (* 0.55 r))) 1.6 k)
                :ocean (if (> (rand-of (+ seed (* 31 dx) (* 7 dy))) 0.9) (* k 0.7) k)
                k)
            sick? (< (rand-of (+ seed 17 (* 13 dx) (* 101 dy))) (* 0.85 infected))]
        (px! ctx (if sick? (css 0xe31c18 (if (> k 0.9) 1 0.7)) (css base k)) x y)))
    ;; a rim of shadow on the bottom right
    (doseq [a (range 0 1.6 0.05)]
      (px! ctx "rgba(0,0,0,.55)"
           (js/Math.round (+ cx (* r (js/Math.cos a))))
           (js/Math.round (+ cy (* r (js/Math.sin a))))))))

(defn- station!
  "The station: a hub, four arms of panels and a light that blinks."
  [^js ctx [cx cy] colour t]
  (let [hub (css colour) dim (css colour 0.5) panel "#3a4a78" edge "#8fa4e8"]
    (doseq [d (range 4 12)]
      (doseq [[x y] [[(+ cx d) cy] [(- cx d) cy] [cx (+ cy d)] [cx (- cy d)]]]
        (px! ctx (if (zero? (mod d 2)) dim "#556") x y)))
    (doseq [[ax ay] [[1 0] [-1 0] [0 1] [0 -1]]
            i (range 6 12) j (range -2 3)]
      (px! ctx (if (= 2 (abs j)) edge panel)
           (+ cx (* ax i) (* ay j)) (+ cy (* ay i) (* ax j))))
    (doseq [dy (range -3 4) dx (range -3 4)
            :when (<= (+ (* dx dx) (* dy dy)) 11)]
      (px! ctx (if (or (neg? dx) (neg? dy)) hub dim) (+ cx dx) (+ cy dy)))
    (px! ctx (if (< (mod t 1200) 600) "#ff3b30" "#3a0d0b") cx (- cy 4))))

(defn line-pixels
  "The pixels of a line from [x0 y0] to [x1 y1] (Bresenham), in order."
  [[x0 y0] [x1 y1]]
  (let [dx (abs (- x1 x0)) dy (- (abs (- y1 y0)))
        sx (if (< x0 x1) 1 -1) sy (if (< y0 y1) 1 -1)]
    (loop [x x0 y y0 err (+ dx dy) out []]
      (let [out (conj out [x y])]
        (if (and (= x x1) (= y y1))
          out
          (let [e2 (* 2 err)
                [x err] (if (>= e2 dy) [(+ x sx) (+ err dy)] [x err])
                [y err] (if (<= e2 dx) [(+ y sy) (+ err dx)] [y err])]
            (recur x y err out)))))))

(defn gate-lines
  "Each world's own gates as lines to draw: [{:from :to :side :charge
  :open :half}], near ends only (the end a side charges). A gate runs all
  the way to the world it leads to, unless that world has a gate back,
  when each draws its own half (:half true)."
  [envs]
  (let [ends (vec (for [{:keys [id gates]} envs
                        [_ side to charge _ open] gates
                        :when (some? charge)]
                    {:from id :to to :side side :charge charge :open open}))
        pairs (set (map (juxt :from :to) ends))]
    (mapv #(assoc % :half (contains? pairs [(:to %) (:from %)])) ends)))

(defn- gate! [^js ctx at {:keys [from to side charge open half]} t]
  (when-let [a (at from)]
    (when-let [b (at to)]
      (let [mid [(js/Math.round (/ (+ (first a) (first b)) 2)) (js/Math.round (/ (+ (second a) (second b)) 2))]
            ;; A whole gate stops short of the far planet, as it starts
            ;; clear of its own.
            ps  (if half (line-pixels a mid) (drop-last 10 (line-pixels a b)))
            n   (count ps)
            live? (and open (pos? charge))
            c   (colour-of side)
            ;; Charge flows out along a live gate.
            head (mod (js/Math.floor (/ t 90)) 8)]
        (doseq [[i [x y]] (map-indexed vector ps)
                :when (and (> i 10) (< i (- n 1)))]
          (cond
            (not live?)         (when (even? i) (px! ctx "#3c3c48" x y))
            (= head (mod i 8))  (px! ctx (css c 1.5) x y)
            :else               (px! ctx (css c (if (< (/ i n) (/ charge 100)) 0.9 0.4)) x y)))))))

(defn draw!
  "The whole map at time `t` (ms)."
  [^js ctx envs at selected t]
  (stars! ctx t)
  (doseq [g (gate-lines envs)] (gate! ctx at g t))
  (doseq [{:keys [id census]} envs
          :let [p (at id)] :when p]
    (let [hosts    (:hosts census 0)
          infected (if (pos? hosts) (/ (:I census 0) hosts) 0)]
      (when (= id selected)
        (doseq [a (range 0 6.3 0.18)]
          (px! ctx "#f08724" (js/Math.round (+ (first p) (* 15 (js/Math.cos a)))) (js/Math.round (+ (second p) (* 15 (js/Math.sin a)))))))
      (if (= "home" id)
        (station! ctx p (colour-of id) t)
        (planet! ctx p 9 (colour-of id) (get-in places/by-id [id :backdrop]) infected (hash id))))))

;; ---------------------------------------------------------------------------
;; The map

(defn- pct [x] (str (js/Math.round (* 100 x)) "%"))

(defui world-label
  "A world's button over the map: its name and its robots by side."
  [{:keys [env at fog selected on-select]}]
  (let [{:keys [id census estimate sides night]} env
        [x y] (at id)]
    ($ :button {:class (str "galaxy-world" (when (= id selected) " selected"))
                :style {:left (str (* 100 (/ x map-w)) "%") :top (str (* 100 (/ (+ y 13) map-h)) "%")}
                :data-env id :aria-pressed (= id selected)
                :aria-label (str (places/name-of id) ": " (if fog
                                                            (if estimate (str "about " (pct estimate) " infected, by samples") "not sampled yet")
                                                            (str (:hosts census) " hosts, " (:I census) " infected"))
                                 (when night ", night"))
                :on-click #(on-select id)}
       ($ :span {:class "galaxy-name"} (places/name-of id))
       ($ :span {:class "galaxy-sides"}
          (for [[f {:keys [n]}] sides :when (pos? n)]
            ($ :span {:key f :style {:color (css (colour-of f))} :title (str n " " (places/name-of f) " robots")}
               (str "■" n)))))))

(defui galaxy-map [{:keys [view selected on-select]}]
  (let [ref  (uix/use-ref nil)
        envs (:envs view)
        at   (uix/use-memo #(spots (mapv :id envs)) [envs])
        !now (uix/use-ref nil)]
    (reset! !now {:envs envs :at at :selected selected})
    (uix/use-effect
     (fn []
       (let [^js c @ref
             ctx (.getContext c "2d")
             !raf (atom nil)
             !last (atom 0)
             tick (fn tick [t]
                    ;; Eight frames a second is plenty for pixel art.
                    (when (> (- t @!last) 120)
                      (reset! !last t)
                      (let [{:keys [envs at selected]} @!now]
                        (draw! ctx envs at selected t)))
                    (reset! !raf (js/requestAnimationFrame tick)))]
         (reset! !raf (js/requestAnimationFrame tick))
         #(js/cancelAnimationFrame @!raf)))
     [])
    ($ :div {:class "galaxy-map" :role "group" :aria-label "Environments map"}
       ($ :canvas {:ref ref :width map-w :height map-h :aria-hidden true})
       (for [env envs :when (at (:id env))]
         ($ world-label {:key (:id env) :env env :at at :fog (:fog view) :selected selected :on-select on-select})))))

;; ---------------------------------------------------------------------------
;; The charts

(defn ago
  "How long ago sample `i` of `n` was, sampled every `every-s` seconds:
  \"now\", \"-40s\" or \"-2:30\" (minutes and seconds, so the ticks
  along the bottom don't repeat)."
  [i n every-s]
  (let [s (* (- n 1 i) every-s)
        m (quot s 60)
        r (mod s 60)]
    (cond (zero? s) "now"
          (< s 60)  (str "-" s "s")
          :else     (str "-" m ":" (when (< r 10) "0") r))))

(defn robots-rows
  "Robots on world `id` by side, a row per sample: [{\"t\" ago side n ...}]
  and the sides that ever had any."
  [{:keys [every-s points]} id]
  (let [n (count points)
        sides (into (sorted-set) (mapcat #(keys (get-in % [:worlds id]))) points)]
    {:sides sides
     :rows  (vec (map-indexed (fn [i p]
                                (into {"t" (ago i n every-s)}
                                      (for [f sides] [f (get-in p [:worlds id f] 0)])))
                              points))}))

(defn infection-rows
  "Each world's share infected, a row per sample."
  [{:keys [every-s points]}]
  (let [n (count points)
        ids (into (sorted-set) (mapcat #(keys (:infected %))) points)]
    {:ids ids
     :rows (vec (map-indexed (fn [i p] (into {"t" (ago i n every-s)}
                                             (for [w ids] [w (get-in p [:infected w] 0)])))
                             points))}))

(defn energy-rows
  "Each side's energy now, across every world, a row per side."
  [{:keys [points]}]
  (vec (for [[f e] (:energy (peek (vec points)))]
         {"side" (places/name-of f) "energy" e})))

(defn battery-rows
  "Each side's battery, a row per sample: [{\"t\" ago side level ...}]
  and the sides that have a battery."
  [{:keys [every-s points]}]
  (let [n (count points)
        sides (into (sorted-set) (mapcat #(keys (:battery %))) points)]
    {:sides sides
     :rows  (vec (map-indexed (fn [i p] (into {"t" (ago i n every-s)}
                                              (for [f sides] [f (get-in p [:battery f] 0)])))
                              points))}))

(defn gate-columns
  "Every gate a side charges, for the level bars: its charge out of 100."
  [envs]
  (vec (for [{:keys [from to side charge open]} (gate-lines envs)]
         {:key (str from ">" to) :label (str (subs (places/name-of from) 0 2) "→" (subs (places/name-of to) 0 2))
          :value (if open charge 0) :tone (when-not open "grey")
          :side side})))

(defn- series [ks]
  (vec (for [k ks] {:key k :label (places/name-of k) :tone (tone-of k)})))

(defui charts [{:keys [view selected]}]
  (let [g      (:galaxy view)
        fog    (:fog view)
        {:keys [sides rows]} (robots-rows g selected)
        inf    (infection-rows g)
        energy (energy-rows g)
        battery (battery-rows g)
        gates  (gate-columns (:envs view))]
    ($ :div {:class "galaxy-charts"}
       ($ :div {:class "galaxy-chart" :data-testid "chart-robots"}
          (if (< (count rows) 2)
            ($ :p {:class "galaxy-wait"} "ROBOTS · a sample every ten seconds: back soon")
            ($ eva-ui/EvaAreaChart
               (clj->js {:data rows :xKey "t" :series (series sides) :stacked true :legend true :axes true
                         :height 150 :title (str "ROBOTS · " (.toUpperCase (places/name-of selected)))
                         :titleJp "機体数" :description "each side's robots on this world, the last fifteen minutes"}))))
       ($ :div {:class "galaxy-chart" :data-testid "chart-energy"}
          (if (empty? energy)
            ($ :p {:class "galaxy-wait"} "ENERGY · waiting for the first sample")
            ($ eva-ui/EvaBarChart
               (clj->js {:data energy :xKey "side" :series [{:key "energy" :label "Energy" :tone "amber"}]
                         :axes true :height 150 :title "ENERGY" :titleJp "エネルギー"
                         :description "the energy each side's robots have to live on, on every world"}))))
       ($ :div {:class "galaxy-chart" :data-testid "chart-battery"}
          (if (< (count (:rows battery)) 2)
            ($ :p {:class "galaxy-wait"} "STORE · back soon")
            ($ eva-ui/EvaBarChart
               (clj->js {:data (vec (take-last 18 (:rows battery))) :xKey "t" :series (series (:sides battery))
                         :axes true :legend true :height 150 :title "STORE" :titleJp "蓄電"
                         :description "each side's store, filled by its robots at home when its planet is full, and by its players' flywheels: the last three minutes"}))))
       ($ :div {:class "galaxy-chart" :data-testid "chart-gates"}
          (if (empty? gates)
            ($ :p {:class "galaxy-wait"} "GATES · none yet")
            ($ eva-ui/EvaLevelBars
               (clj->js {:columns (mapv #(dissoc % :side) gates) :segments 10 :max 100 :threshold 25
                         :thresholdLabel "LOW 25%" :label "GATE CHARGE · ゲート" :box true}))))
       ($ :div {:class "galaxy-chart" :data-testid "chart-infection"}
          (if (or fog (< (count (:rows inf)) 2))
            ($ :p {:class "galaxy-wait"} (if fog "INFECTION · in the fog: see the Monitor" "INFECTION · back soon"))
            ($ eva-ui/EvaLineChart
               (clj->js {:data (:rows inf) :xKey "t" :series (series (:ids inf)) :limit 0.5
                         :alarm ["OUTBREAK" "感染拡大"] :max 1 :ticks 4 :legend true :height 150
                         :title "INFECTION" :titleJp "感染率" :description "the share of each world's robots infected"
                         :formatY pct})))))))

;; ---------------------------------------------------------------------------
;; The Command Deck leaderboard

(defui deck-today
  "Who holds the Command Deck, and how long each side has held it today
  (it starts again at midnight, gensymbiosis.contest)."
  [{:keys [view side]}]
  (let [{:keys [holder held]} (:deck view)]
    ($ :section {:class "galaxy-deck" :data-testid "galaxy-deck"}
       ($ :h3 "Command Deck today"
          ($ :span {:class "muted"}
             (if holder
               ($ :<> " held by " ($ :b {:style {:color (deck/colour-of holder)}} (places/name-of holder)))
               " nobody holds it")))
       (if (seq (deck/board held))
         ($ deck/leaderboard {:held held :side side})
         ($ :p {:class "muted"} "Nobody has held it yet today. Take it by standing on it alone with a few robots.")))))

;; ---------------------------------------------------------------------------
;; The screen

(defui galaxy-view [{:keys [go-canvas!]}]
  (let [view    (hooks/use-atom engine/!environments)
        authed? (:authed? (hooks/use-atom wire/!wire))
        opened  (hooks/use-atom engine/!open-galaxy)
        side    (:side (hooks/use-atom engine/!side))
        [picked set-picked!] (uix/use-state opened)
        ids      (set (map :id (:envs view)))
        selected (cond (ids picked) picked (ids opened) opened :else (engine/shown-env))
        env      (some #(when (= selected (:id %)) %) (:envs view))]
    (uix/use-effect (fn []
                      (wire/connect!)
                      ;; Next time, open on the world the page shows.
                      #(reset! engine/!open-galaxy nil))
                    [])
    ($ :main {:class "galaxy"}
       (if-not view
         ($ :p {:class "muted"} "Waiting for the server…")
         ($ :<>
            ($ :section {:class "galaxy-top"}
               ($ :div {:class "galaxy-left"}
                  ($ galaxy-map {:view view :selected selected :on-select set-picked!})
                  ($ :div {:class "galaxy-actions"}
                     ($ :span {:class "galaxy-picked"} (places/name-of selected))
                     ($ :button {:class "eu-btn" :data-variant "primary" :data-testid "galaxy-go"
                                 :on-click #(do (engine/look-at! selected) (go-canvas!))}
                        "Go there")
                     ($ :span {:data-testid "canvas-env" :data-env (:canvas view) :class "muted"}
                        (str "the canvas shows " (places/name-of (:canvas view)))))
                  ($ deck-today {:view view :side side}))
               ($ charts {:view view :selected selected}))
            (when env
              ($ :section {:class "galaxy-detail"}
                 ($ environments/env-detail {:env env :view view :authed? authed?}))))))))

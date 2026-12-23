(ns gensymbiosis.ui.storm-stages
  "What a storm in stages shows between and after them: the power-ups to
  choose from, and the family tree of the storm the pilot bred. Finished
  runs are kept in the browser."
  (:require [clojure.string :as str]
            [gensymbiosis.cells.creatures :as creatures]
            [gensymbiosis.cells.storm :as storm]
            [gensymbiosis.cells.strains :as strains]
            [uix.core :as uix :refer [defui $]]))

(def bolt-colors {:amber "#ffb52e" :blue "#4aa8ff" :pink "#ff5c9a" :green "#4fe0a0"})

(def pad-hues
  "The gamepad buttons that pick each colour, by number: on most pads they
  are those colours."
  {0 :green 1 :pink 2 :blue 3 :amber})

(defn coat-color
  "The colour a strain with this coat is drawn in: grey for none, toward
  amber or blue the thicker it is."
  [coat]
  (let [k   (js/Math.sqrt (min 1 (abs coat)))
        mix (fn [a b] (js/Math.round (+ a (* k (- b a)))))
        to  (if (pos? coat) [255 181 46] [74 168 255])]
    (str "rgb(" (str/join "," (map mix [140 146 160] to)) ")")))

(defn coat-words [coat]
  (let [a (abs coat)]
    (if (< a 0.12)
      "bare"
      (str (cond (< a 0.35) "thin " (< a 0.65) "" :else "thick ") (if (pos? coat) "amber" "blue")))))

;; ---------------------------------------------------------------------------
;; Runs kept

(def runs-key "gensymbiosis-storm-runs")
(def runs-kept 20)

(defn run-record
  "What's worth keeping of a finished storm in stages, as plain data."
  [{:keys [seed score won? taken record strains census hues? power-shots one-shots reactions]} at]
  ;; in :v 1 a coat kept out its own colour instead
  {:v 2 :mode (if hues? "colours" "stages") :at at :seed seed :score score :won (boolean won?) :taken taken
   :power power-shots :one-shots one-shots :reactions reactions :record record :strains strains :census census})

(defn keep-run!
  "Add a finished run to the ones kept, dropping the oldest. A browser
  that won't store it just doesn't."
  [g]
  (try
    (let [was (or (js/JSON.parse (.getItem js/localStorage runs-key)) #js [])
          all (.concat was #js [(clj->js (run-record g (.toISOString (js/Date.))))])]
      (.setItem js/localStorage runs-key (js/JSON.stringify (.slice all (- runs-kept)))))
    (catch :default e (js/console.warn "Couldn't keep this run:" e))))

;; ---------------------------------------------------------------------------
;; The family tree

(def tree-rows 12)

(defn rows
  "The tree's strains, with the smallest left out until it fits."
  [strains census]
  (loop [share 0.01]
    (let [t (strains/tree strains census share)]
      (if (or (<= (count t) tree-rows) (> share 0.9)) t (recur (+ share 0.004))))))

(defui family-tree [{:keys [g]}]
  (let [{:keys [strains census record]} g
        shown  (rows strains census)
        end    (max 1 (:at (peek census)))
        w 520 row 17 top 20
        h      (+ top (* row (count shown)) 6)
        x      (fn [at] (+ 6 (* (- w 12) (/ at end))))
        y      (into {} (map-indexed (fn [i s] [(:id s) (+ top (* row (+ i 0.5)))])) shown)
        thick  (fn [share] (+ 1.2 (* 26 share 0.5)))
        starts (into [] (comp (map (fn [n] (first (filter #(= n (:stage %)) census)))) (keep identity)) [1 2 3])]
    ($ :svg {:class "storm-tree" :viewBox (str "0 0 " w " " h) :role "img" :data-testid "storm-tree"
             :aria-label (str "Family tree of the storm: " (count shown) " strains over " (count record) " stages")}
       (for [{:keys [stage at]} starts]
         ($ :g {:key stage}
            ($ :line {:x1 (x at) :x2 (x at) :y1 0 :y2 h :stroke "#2b3550" :stroke-dasharray "3 3"})
            ($ :text {:x (+ 4 (x at)) :y 11 :fill "#8b95a8" :font-size 11} (str "Stage " stage))))
       (for [{:keys [id parent at sizes coat] :as s} shown
             :let [cy (y id) color (coat-color coat)
                   pts (concat (map (fn [[t share]] [(x t) (- cy (/ (thick share) 2))]) sizes)
                               (map (fn [[t share]] [(x t) (+ cy (/ (thick share) 2))]) (reverse sizes)))]]
         ($ :g {:key id}
            ($ :title (str "Strain " (inc id) ": " (coat-words coat) " coat, at most " (js/Math.round (* 100 (:peak s))) "% of the storm"))
            (when-let [py (and parent (y parent))]
              ($ :path {:d (str "M" (x at) " " py "V" cy "H" (x (or (ffirst sizes) at))) :fill "none" :stroke color :stroke-width 1.2 :opacity 0.7}))
            ($ :polygon {:points (str/join " " (map #(str/join "," (map (fn [v] (.toFixed v 1)) %)) pts))
                         :fill color :stroke color :stroke-width 0.6 :stroke-linejoin "round"}))))))

(defn stage-words
  "For each stage: what was fired, and the share of the cells left that wore
  each colour."
  [{:keys [record census]}]
  (for [{:keys [stage shots]} record
        :let [{:keys [amber blue]} shots
              n    (+ amber blue)
              {:keys [worn counts]} (last (filter #(= stage (:stage %)) census))
              left (max 1 (reduce + (vals counts)))]]
    [stage
     (cond (zero? n) "no shots"
           (>= amber blue) (str (js/Math.round (* 100 (/ amber n))) "% amber shots")
           :else (str (js/Math.round (* 100 (/ blue n))) "% blue shots"))
     (update-vals worn #(js/Math.round (* 100 (/ % left))))]))

(defui aftermath
  "What the pilot bred: the tree, and what was fired in each stage."
  [{:keys [g]}]
  ($ :div {:class "storm-after"}
     ($ :h3 "The storm you bred")
     ($ family-tree {:g g})
     ($ :p {:class "muted"} "Each band is a strain, thicker the more of it there was. Its colour is the bolt that works on it.")
     ($ :ul (for [[stage shots {:keys [amber blue]}] (stage-words g)]
              ($ :li {:key stage} (str "Stage " stage ": " shots ". Cells left: ")
                 ($ :b {:style {:color (:amber bolt-colors)}} (str amber "% amber")) ", "
                 ($ :b {:style {:color (:blue bolt-colors)}} (str blue "% blue")))))))

;; ---------------------------------------------------------------------------
;; Between stages

(defui choices
  "The two power-ups to choose from."
  [{:keys [g pad? choose!]}]
  ($ :div {:class "storm-choices" :data-testid "storm-choices"}
     (for [[k pad-key n] (map vector (:offer g) ["X" "B"] [1 2])
           :let [{:keys [label say]} (storm/powers k)]]
       ($ :button {:key (name k) :on-click #(choose! k) :data-testid (str "storm-power-" n)}
          ($ :b label) ($ :span say) ($ :small (if pad? pad-key (str "Press " n)))))))

;; ---------------------------------------------------------------------------
;; Four colours

(defn shares
  "Each colour's share of the cells in one entry of the census, in percent."
  [{:keys [worn]}]
  (let [n (max 1 (reduce + (vals worn)))]
    (update-vals worn #(js/Math.round (* 100 (/ % n))))))

(defui loadout
  "Picking two bolts of the four, laid out as a pad's buttons are, over the
  creatures as they grow."
  [{:keys [g picks pad? pick! fly!]}]
  (let [now     (shares (peek (:census g)))
        pad-key (into {} (map (fn [[b hue]] [hue (nth ["A" "B" "X" "Y"] b)])) pad-hues)
        ready?  (= 2 (count picks))]
    ($ :<>
       ($ :p (str "Coming: " (str/lower-case (str/join ", then " (map #(:label (storm/spells %)) (creatures/coming (:stage g))))) "."))
       ($ :div {:class "storm-loadout" :data-testid "storm-loadout"}
          (for [[n hue] (map-indexed vector creatures/hues)
                :let [at (.indexOf (to-array picks) hue)]]
            ($ :button {:key (name hue) :class (name hue) :aria-pressed (>= at 0) :data-testid (str "storm-pick-" (name hue))
                        :style {:border-color (bolt-colors hue)} :on-click #(pick! hue)}
               ($ :b {:style {:color (bolt-colors hue)}} (name hue))
               ($ :span (str (now hue) "% of cells"))
               ($ :small (case at 0 (if pad? "Right trigger" "First bolt") 1 (if pad? "Left trigger" "Second bolt")
                               (if pad? (pad-key hue) (str "Press " (inc n))))))))
       ($ :button {:class "storm-go" :data-testid "storm-fly" :disabled (not ready?) :on-click fly!}
          (cond (not ready?) (str "Pick " (if (empty? picks) "two" "one more")) pad? "Fly (either trigger)" :else "Fly (Enter)")))))

(defn bands
  "The census as one band for each colour, stacked: {hue [[at from to] ...]},
  the edges as shares of the whole."
  [census]
  (reduce (fn [out {:keys [at worn]}]
            (let [n (max 1 (reduce + (vals worn)))]
              (first (reduce (fn [[out from] hue]
                               (let [to (+ from (/ (get worn hue 0) n))]
                                 [(update out hue (fnil conj []) [at from to]) to]))
                             [out 0] creatures/hues))))
          {} census))

(defui colours-after
  "What the storm turned into: how much of it was each colour, all through,
  and the bolts that were carried."
  [{:keys [g]}]
  (let [{:keys [census record]} g
        w 520 h 150 top 18
        end (max 1 (:at (peek census)))
        x   (fn [at] (* w (/ at end)))
        y   (fn [share] (+ top (* share (- h top))))]
    ($ :div {:class "storm-after"}
       ($ :h3 "The storm you bred")
       ($ :svg {:class "storm-tree" :viewBox (str "0 0 " w " " h) :role "img" :data-testid "storm-bands"
                :aria-label "How much of the storm was each colour through the run"}
          (for [[hue band] (bands census)]
            ($ :polygon {:key (name hue) :fill (bolt-colors hue) :opacity 0.85
                         :points (str/join " " (concat (map (fn [[at from _]] (str (.toFixed (x at) 1) "," (.toFixed (y from) 1))) band)
                                                       (map (fn [[at _ to]] (str (.toFixed (x at) 1) "," (.toFixed (y to) 1))) (reverse band))))}))
          (for [{:keys [stage at]} (map first (partition-by :stage census))]
            ($ :g {:key stage}
               ($ :line {:x1 (x at) :x2 (x at) :y1 0 :y2 h :stroke "#05050a" :stroke-width 2})
               ($ :text {:x (+ 4 (x at)) :y 12 :fill "#aab4c8" :font-size 11} (str "Stage " stage)))))
       ($ :p {:class "muted"} "How much of the storm was each colour. The colours you don't fire at are the ones that spread.")
       ($ :ul (for [{:keys [stage shots]} record
                    :let [left (shares (last (filter #(= stage (:stage %)) census)))]]
                ($ :li {:key stage} (str "Stage " stage ": you carried ")
                   (for [[i [hue n]] (map-indexed vector shots)]
                     ($ :<> {:key (name hue)} (when (pos? i) " and ")
                        ($ :b {:style {:color (bolt-colors hue)}} (name hue)) (str " (" n " shots)")))
                   (str ". By the end, " (reduce + (map left (keys shots))) "% of cells were those two.")))))))

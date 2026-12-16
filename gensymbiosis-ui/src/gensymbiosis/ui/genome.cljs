(ns gensymbiosis.ui.genome
  "The lab's genome map: genes as blocks on a line, coloured by what they
  do, over a track of the raw bytes with the start and stop opcodes
  marked, so the open reading frames show. Pick a gene (or a byte) to see
  its assembly beside its bytes."
  (:require [clojure.string :as str]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as lab]
            [uix.core :as uix :refer [defui $]]))

(def colours
  {:dream        "hsl(195 75% 52%)"
   :timer        "hsl(270 55% 64%)"
   :viral        "hsl(352 72% 58%)"
   :entry        "hsl(28 88% 56%)"
   :reproduction "hsl(140 55% 45%)"
   :defence      "hsl(320 55% 62%)"
   :behaviour    "hsl(48 85% 52%)"
   :body         "hsl(220 12% 58%)"
   :metabolism   "hsl(172 50% 42%)"
   :other        "hsl(0 0% 62%)"})

(def class-label (into {} (map (fn [[k label]] [k label]) lab/gene-classes)))

(def start-colour "hsl(140 70% 40%)")
(def stop-colour "hsl(0 75% 52%)")

;; Layout, in pixels: one cell per byte, wide enough for two hex digits.
(def cw 18)
(def ruler-y 10)
(def gene-y 20)
(def gene-h 22)
(def byte-y 52)
(def byte-h 18)
(def height 86)

(defn- hex2 [b] (let [s (.toString b 16)] (if (= 1 (count s)) (str "0" s) s)))

(defn- arrow-points
  "A gene block from x0 to x1, pointing the way the ribosome reads."
  [x0 x1 y h]
  (let [tip (min 7 (/ (- x1 x0) 2))]
    (str/join " " [x0 "," y " " (- x1 tip) "," y " " x1 "," (+ y (/ h 2)) " "
                   (- x1 tip) "," (+ y h) " " x0 "," (+ y h)])))

(defn- gene-name [{:keys [macro function]}]
  (if macro (str "macro " macro) (if (seq function) function "nothing")))

(defn- fit
  "As much of `s` as fits in `w` pixels of small text."
  [s w]
  (let [n (js/Math.floor (/ (- w 10) 6))]
    (cond (< n 3) nil (<= (count s) n) s :else (str (subs s 0 (dec n)) "…"))))

(defn gene-at
  "The index of the gene holding byte `i`, or nil."
  [genes i]
  (first (keep-indexed (fn [k {:keys [from to]}] (when (and (<= from i) (< i to)) k)) genes)))

(defui legend [{:keys [classes]}]
  ($ :div {:class "genome-legend" :aria-label "Legend"}
     (for [k classes]
       ($ :span {:key (name k) :class "item"}
          ($ :span {:class "swatch" :style {:background (colours k)}})
          (class-label k)))
     ($ :span {:class "item"} ($ :span {:class "swatch line"}) "no gene")
     ($ :span {:class "item"} ($ :span {:class "mark" :style {:color start-colour}} "▶") "start")
     ($ :span {:class "item"} ($ :span {:class "mark" :style {:color stop-colour}} "■") "stop")))

(defui detail [{:keys [gene bytes on-hover]}]
  (let [{:keys [from to class rows proteins dream-words]} gene]
    ($ :div {:class "genome-detail" :data-testid "gene-detail"}
       ($ :div {:class "row"}
          ($ :span {:class "swatch" :style {:background (colours class "transparent")}})
          ($ :strong (str "bytes " from "–" (dec to)))
          ($ :span (if class (str (class-label class) " · " (gene-name gene)) "outside any gene"))
          (when (pos? dream-words)
            ($ :span {:class "muted"} (str dream-words " learnt word" (when (< 1 dream-words) "s")))))
       ($ :table {:class "genome-rows" :aria-label "Assembly and bytes"}
          ($ :thead ($ :tr ($ :th "at") ($ :th "bytes") ($ :th "assembly")))
          ($ :tbody
             (for [{:keys [at n asm mark]} rows]
               ($ :tr {:key at :class (some-> mark name)
                       :on-mouse-enter #(on-hover [at (+ at n)])
                       :on-mouse-leave #(on-hover nil)}
                  ($ :td {:class "muted"} at)
                  ($ :td ($ :code (str/join " " (map hex2 (subvec bytes at (min (count bytes) (+ at n))))))
                     ($ :span {:class "muted"} (str "  " (str/join " " (subvec bytes at (min (count bytes) (+ at n)))))))
                  ($ :td ($ :code (pr-str asm)))))))
       (when (seq proteins)
         ($ :p {:class "muted"} "makes " ($ :code (str/join " " (map pr-str proteins))))))))

(defui genome-map
  "The map for `genome` (bytes), read with `macros` and the world's `code`
  (byte -> opcode, may be empty)."
  [{:keys [genome macros code]}]
  (let [{:keys [length rows genes]}
        (uix/use-memo #(binding [dna/*code* (not-empty code)] (lab/genome-map genome macros))
                      [genome macros code])
        bytes          (vec genome)
        [sel set-sel!] (uix/use-state nil)    ; [:gene k] or [:row at]
        [hover set-hover!] (uix/use-state nil) ; [from to] of bytes to light up
        _              (uix/use-effect (fn [] (set-sel! nil) js/undefined) [genome])
        width          (max 320 (* cw length))
        gene           (case (first sel)
                         :gene (get genes (second sel))
                         :row  (let [r (some #(when (= (second sel) (:at %)) %) rows)]
                                 {:from (:at r) :to (+ (:at r) (:n r)) :rows [r]})
                         nil)
        chosen         (when gene [(:from gene) (:to gene)])
        pick-byte!     (fn [i]
                         (if-let [k (gene-at genes i)]
                           (set-sel! [:gene k])
                           (when-let [r (last (filter #(<= (:at %) i) rows))] (set-sel! [:row (:at r)]))))
        lit?           (fn [i [a b]] (and a (<= a i) (< i b)))
        class-of       (fn [i] (some-> (gene-at genes i) genes :class))
        classes        (filter (set (map :class genes)) (map first lab/gene-classes))]
    ($ :div {:class "genome-map"}
       ($ legend {:classes classes})
       ($ :div {:class "genome-scroll"}
          ($ :svg {:width width :height height :role "group" :aria-label "Genome map"
                   :class "genome-svg"}
             ;; Ruler
             (for [i (range 0 length 8)]
               ($ :g {:key (str "r" i)}
                  ($ :line {:x1 (* i cw) :x2 (* i cw) :y1 (- ruler-y 4) :y2 (+ byte-y byte-h) :class "tick"})
                  ($ :text {:x (+ 2 (* i cw)) :y ruler-y :class "ruler"} i)))
             ;; The backbone, and the genes on it
             ($ :line {:x1 0 :x2 (* cw length) :y1 (+ gene-y (/ gene-h 2)) :y2 (+ gene-y (/ gene-h 2)) :class "backbone"})
             (map-indexed
              (fn [k {:keys [from to class] :as g}]
                (let [x0 (+ 1 (* from cw)) x1 (- (* to cw) 1)
                      on? (= sel [:gene k])]
                  ($ :g {:key (str "g" from) :class (str "gene" (when on? " selected"))
                         :role "button" :tab-index 0
                         :aria-label (str "Gene at bytes " from "-" (dec to) ": " (gene-name g))
                         :aria-pressed on?
                         :on-click #(set-sel! (if on? nil [:gene k]))
                         :on-key-down #(when (#{"Enter" " "} (.-key %)) (.preventDefault %) (set-sel! [:gene k]))}
                     ($ :title (str "bytes " from "–" (dec to) " · " (gene-name g)))
                     ($ :polygon {:points (arrow-points x0 x1 gene-y gene-h) :fill (colours class)})
                     (when-let [t (fit (if (:macro g) (str (:macro g)) (class-label class)) (- x1 x0))]
                       ($ :text {:x (+ x0 4) :y (+ gene-y 15) :class "gene-label"} t)))))
              genes)
             ;; The bytes
             (for [{:keys [at n mark]} rows
                   j (range n)
                   :let [i (+ at j)]
                   :when (< i length)]
               (let [c (class-of i)]
                 ($ :g {:key (str "b" i) :class "byte" :on-click #(pick-byte! i)}
                    ($ :rect {:x (* i cw) :y byte-y :width cw :height byte-h
                              :class (str "cell" (when (lit? i hover) " hover") (when (lit? i chosen) " chosen"))
                              :fill (if c (colours c) "transparent")
                              :fill-opacity (if c 0.28 0)})
                    (when (zero? j) ($ :line {:x1 (* i cw) :x2 (* i cw) :y1 byte-y :y2 (+ byte-y byte-h) :class "ins-edge"}))
                    ($ :text {:x (+ (* i cw) (/ cw 2)) :y (+ byte-y 13)
                              :class (str "hex" (when (pos? j) " operand"))} (hex2 (nth bytes i)))
                    (when (and mark (zero? j))
                      ($ :g
                         ($ :rect {:x (* i cw) :y byte-y :width (* n cw) :height byte-h :fill "none"
                                   :stroke (if (= :start mark) start-colour stop-colour) :stroke-width 2})
                         ($ :text {:x (+ (* i cw) (/ cw 2)) :y (+ byte-y byte-h 12) :class "orf-mark"
                                   :fill (if (= :start mark) start-colour stop-colour)}
                            (if (= :start mark) "▶" "■")))))))))
       (if gene
         ($ detail {:gene gene :bytes bytes :on-hover set-hover!})
         ($ :p {:class "muted"} "Pick a gene, or a byte, to see its assembly beside its bytes.")))))

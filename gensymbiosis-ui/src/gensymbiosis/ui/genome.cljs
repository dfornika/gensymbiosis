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

(defn built-so-far
  "What the ribosome has made of the gene it's in, having read up to the
  instruction at `at` (`n` bytes long): {:gene k :proteins [...]}, or for
  bytes outside any gene {:gene nil :proteins []}. Bind dna/*code* for a
  world's own code."
  [bytes genes macros at n]
  (if-let [k (gene-at genes at)]
    (let [{:keys [from]} (get genes k)]
      {:gene k :proteins (dna/proteins (subvec bytes from (min (count bytes) (+ at n))) macros)})
    {:gene nil :proteins []}))

(defn- ribosome
  "Two subunits, over the gene track, and a frame round the bytes being
  read."
  [{:keys [at n]}]
  (let [x0 (* at cw) w (* n cw) cx (+ x0 (/ w 2)) cy (+ gene-y (/ gene-h 2))]
    ($ :g {:class "ribosome" :aria-label (str "The ribosome, reading byte " at)}
       ($ :line {:x1 cx :x2 cx :y1 (+ cy 8) :y2 byte-y :class "ribosome-line"})
       ($ :ellipse {:cx cx :cy (- cy 3) :rx 10 :ry 7 :class "large"})
       ($ :ellipse {:cx cx :cy (+ cy 6) :rx 7 :ry 4 :class "small"})
       ($ :rect {:x x0 :y (- byte-y 1) :width w :height (+ byte-h 2) :rx 3 :class "reading"}))))

(defui expression [{:keys [head rows genes bytes macros code]}]
  (let [{:keys [at n]} head
        row      (some #(when (= at (:at %)) %) rows)
        {:keys [gene proteins]} (binding [dna/*code* (not-empty code)]
                                  (built-so-far bytes genes macros at n))
        g        (when gene (get genes gene))
        loose?   (and (nil? g) (seq? (:asm row)) (= 'macro (first (:asm row))))]
    ($ :div {:class "genome-expression" :data-testid "expression" :aria-live "polite"}
       ($ :div {:class "row"}
          ($ :strong (str "byte " at))
          ($ :code (pr-str (:asm row)))
          ($ :span {:class "muted"}
             (cond
               g (str "in a " (class-label (:class g)) " gene, bytes " (:from g) "–" (dec (:to g)))
               loose? "a macro outside any gene: it makes a gene of its own"
               (= :start (:mark row)) "start: a gene opens here"
               :else "outside any gene: the ribosome reads on and makes nothing")))
       ($ :div {:class "built"}
          ($ :span {:class "muted"} (if g "built so far: " ""))
          (cond
            (seq proteins) ($ :code (str/join " " (map pr-str proteins)))
            g ($ :span {:class "muted"} "nothing yet")
            :else nil)))))

(defui genome-map
  "The map for `genome` (bytes), read with `macros` and the world's `code`
  (byte -> opcode, may be empty). `head`, when given, is the instruction the
  ribosome is reading ({:at :n}): it's drawn on the map, with what the gene
  has made so far."
  [{:keys [genome macros code head]}]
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
        classes        (filter (set (map :class genes)) (map first lab/gene-classes))
        scroll-ref     (uix/use-ref nil)
        head           (when (and head (< (:at head) length)) head)]
    (uix/use-effect
     (fn []
       ;; Keep the ribosome in sight on a long genome.
       (when-let [^js el (and head @scroll-ref)]
         (let [x (* cw (:at head)) l (.-scrollLeft el) w (.-clientWidth el)]
           (when (or (< x l) (> x (- (+ l w) 60)))
             (set! (.-scrollLeft el) (max 0 (- x (/ w 3)))))))
       js/undefined)
     [head])
    ($ :div {:class "genome-map"}
       ($ legend {:classes classes})
       ($ :div {:class "genome-scroll" :ref scroll-ref}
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
                            (if (= :start mark) "▶" "■")))))))
             (when head (ribosome head))))
       (when head ($ expression {:head head :rows rows :genes genes :bytes bytes :macros macros :code code}))
       (if gene
         ($ detail {:gene gene :bytes bytes :on-hover set-hover!})
         ($ :p {:class "muted"} "Pick a gene, or a byte, to see its assembly beside its bytes.")))))

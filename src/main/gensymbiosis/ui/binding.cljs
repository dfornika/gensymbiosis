(ns gensymbiosis.ui.binding
  "How the organism on the bench meets the other side: a virus's coats
  against the receptors of the robots in the sample, or a robot's
  receptors against the viruses' coats. A coat and a receptor are 4-bit
  sites, drawn as a key over a lock: teeth where the coat has a 1, notches
  where the receptor has one. They fit if no more than the world's
  fit-bits columns disagree."
  (:require [clojure.string :as str]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as lab]
            [uix.core :as uix :refer [defui $]]))

(defn bits4 [v] (let [s (.toString (bit-and 15 v) 2)] (str (apply str (repeat (- 4 (count s)) "0")) s)))

(defn- traits-of [genome macros code]
  (binding [dna/*code* (not-empty code)]
    (dna/traits (dna/proteins (vec genome) macros))))

(def col 12)

(defui fit-glyph
  "A coat (key, on top) over a receptor (lock, below), one column per bit,
  the high bit on the left. Columns that disagree are shaded."
  [{:keys [coat receptor]}]
  ($ :svg {:class "fit-glyph" :width (* 4 col) :height 32 :role "img"
           :aria-label (str "coat " (bits4 coat) " over receptor " (bits4 receptor))}
     (for [i (range 4)
           :let [x (* i col) b (- 3 i)
                 c? (bit-test coat b) r? (bit-test receptor b)]]
       ($ :g {:key i}
          (when (not= c? r?) ($ :rect {:x x :y 0 :width col :height 32 :class "miss"}))
          ($ :rect {:x (+ x 1) :y 1 :width (- col 2) :height 6 :class "coat"})
          (when c? ($ :rect {:x (+ x 3) :y 7 :width (- col 6) :height 7 :class "coat"}))
          (if r?
            ($ :g
               ($ :rect {:x (+ x 1) :y 20 :width 2 :height 5 :class "receptor"})
               ($ :rect {:x (- (+ x col) 3) :y 20 :width 2 :height 5 :class "receptor"})
               ($ :rect {:x (+ x 1) :y 25 :width (- col 2) :height 6 :class "receptor"}))
            ($ :rect {:x (+ x 1) :y 18 :width (- col 2) :height 13 :class "receptor"}))))))

(defn- sites-text [what sites]
  (if (empty? sites)
    (str "no " what "s")
    (str what (when (< 1 (count sites)) "s") " "
         (str/join ", " (map #(str % " (" (bits4 %) ")") sites)))))

(defui binding-view
  "The bench's organism (`kind` :host or :virus, `genome`) against the
  other side of `sample`, read with `macros` and `code`."
  [{:keys [kind genome sample macros code fit-bits]}]
  (let [virus?  (= kind :virus)
        mine    (uix/use-memo #(traits-of genome macros code) [genome macros code])
        others  (uix/use-memo #(vec (for [o sample :when (= (:kind o) (if virus? :host :virus))]
                                      (traits-of (:genome o) macros code)))
                              [sample macros code virus?])
        report  (lab/binding-report kind mine others fit-bits)
        them    (if virus? "robots" "viruses")]
    ($ :div {:class "binding" :data-testid "binding"}
       ($ :p ($ :strong (if virus?
                          (sites-text "coat" (sort (:coats mine)))
                          (sites-text "receptor" (sort (:receptors mine))))))
       (if (empty? others)
         ($ :p {:class "muted"} (str "No " them " in the sample to try it against. Pull with Kind set to all."))
         ($ :<>
            ($ :p (if virus?
                    (str "Gets into " (:fits report) " of " (:of report) " robots here")
                    (str "Open to " (:fits report) " of " (:of report) " viruses here"))
               ($ :span {:class "muted"}
                  (str " (a coat fits a receptor up to " fit-bits " bit" (when (not= 1 fit-bits) "s") " off).")))
            ($ :ul {:class "binding-rows" :aria-label "Binding by site"}
               (for [{:keys [sites pair fits?] n :count} (take 8 (:rows report))]
                 ($ :li {:key (str sites) :class (if fits? "fits" "no-fit")}
                    (if pair
                      ($ fit-glyph {:coat (:coat pair) :receptor (:receptor pair)})
                      ($ :span {:class "fit-glyph none"} "–"))
                    ($ :span {:class "binding-text"}
                       ($ :span (str n " " (if (= 1 n) (if virus? "robot" "virus") them)
                                     " with " (sites-text (if virus? "receptor" "coat") sites)))
                       ($ :span {:class "muted"}
                          (cond
                            pair (str "closest: coat " (:coat pair) " on receptor " (:receptor pair) ", "
                                      (:off pair) " bit" (when (not= 1 (:off pair)) "s") " off")
                            (and virus? (empty? (:coats mine)) (empty? sites)) "no coat, no receptors"
                            (empty? sites) (if virus? "only a virus with no coat gets in" "no coat: it only gets into robots with no receptors")
                            :else (if virus? "it has no coat, so it only gets into robots with no receptors"
                                      "this robot has no receptors, so only coatless viruses get in")))
                       ($ :span {:class (if fits? "ok" "bad")} (if fits? "binds" "can't bind"))))))
            ($ :p {:class "muted small"}
               "Teeth on the coat (top) go into notches on the receptor (below); shaded columns disagree. Coats and receptors made on a timer aren't counted, and antivirus signatures or immunity can still keep a virus out after it binds."))))))

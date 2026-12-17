(ns gensymbiosis.life.names
  "Names and personalities for robots, read from their genomes.

  A name is two syllables and an ending, each picked by a third of the
  genome (the bytes of that third summed), so a mutation changes at most
  one part and relatives sound alike: Tavo, Tavek, Tamek. A robot is named
  once, at birth; a virus written into it later doesn't rename it.

  Traits are a few plain words for what its genes are mostly about, each
  with the reason, for the profile card."
  (:require [clojure.string :as str]
            [gensymbiosis.life.lab :as lab]))

(def onsets ["t" "v" "k" "m" "n" "r" "l" "s" "b" "d" "p" "z" "f" "g" "sh" "th"])
(def vowels ["a" "e" "i" "o" "u" "a" "o" "e"])
(def endings ["" "k" "n" "r" "s" "l" "x" "m"])

(defn- byte-of [x]
  (if (int? x) (bit-and x 255) (bit-and (hash x) 255)))

(defn- thirds
  "The sums of the three thirds of `genome`, each 0-255."
  [genome]
  (let [g (vec genome)
        n (count g)
        cut (fn [i] (quot (* i n) 3))]
    (for [i (range 3)]
      (bit-and (reduce + 0 (map byte-of (subvec g (cut i) (cut (inc i))))) 255))))

(defn- syllable [v]
  (str (onsets (bit-and (bit-shift-right v 4) 15)) (vowels (bit-and (bit-shift-right v 1) 7))))

(defn name?
  "Is `x` usable as a robot's name: a string of 1 to 40 characters?"
  [x]
  (and (string? x) (<= 1 (count x) 40)))

(defn robot-name
  "A pronounceable name for a robot with `genome` (bytes)."
  [genome]
  (if (empty? genome)
    "Nemo"
    (let [[a b c] (thirds genome)
          s (str (syllable a) (syllable b) (endings (bit-and (bit-xor c (bit-shift-right c 3)) 7)))]
      (str (str/upper-case (subs s 0 1)) (subs s 1)))))

;; ---------------------------------------------------------------------------
;; Personality

(def ^:private trait-rules
  "[word why (fn [class counts] -> bool)], in the order they're tried."
  [["a dreamer"         "it carries words the world dreamt up"           #(pos? (:dream % 0))]
   ["haunted"           "it carries viral genes, an old infection"       #(pos? (:viral % 0))]
   ["wary"              "it has antivirus or careful-copying genes"      #(pos? (:defence % 0))]
   ["hard to catch"     "it has no receptors a virus could use"          #(zero? (:entry % 0))]
   ["trusting"          "it has many receptors, so viruses get in easily" #(>= (:entry % 0) 3)]
   ["a creature of habit" "some of its genes work on a timer"            #(pos? (:timer % 0))]
   ["restless"          "it has several movement and control programs"   #(>= (:behaviour % 0) 2)]
   ["fertile"           "it has more than one reproduction gene"         #(>= (:reproduction % 0) 2)]
   ["a big eater"       "it has several digestion genes"                 #(>= (:metabolism % 0) 2)]
   ["sturdy"            "it builds many body parts"                      #(>= (:body % 0) 3)]])

(defn gene-counts
  "How many of `genome`'s genes are of each lab/gene-classes class."
  ([genome] (gene-counts genome nil))
  ([genome macros]
   (if (every? int? genome)
     (frequencies (map lab/gene-class (if macros (lab/annotate genome macros) (lab/annotate genome))))
     {})))

(defn traits
  "Up to `n` (default 3) traits of a robot with `genome`: [{:word :why}]."
  ([genome] (traits genome 3))
  ([genome n]
   (let [counts (gene-counts genome)
         found  (for [[word why ok?] trait-rules :when (ok? counts)] {:word word :why why})]
     (vec (take n (or (seq found) [{:word "plain" :why "nothing in its genes stands out"}]))))))

(defn mood
  "A word or two for how a robot is doing, from its state and energy."
  [{:keys [state energy alive]}]
  (let [e (or energy 12)]
    (cond
      (false? alive)          "gone"
      (= :I (keyword state))  (if (< e 4) "sick and hungry" "unwell")
      (< e 4)                 "hungry"
      (= :R (keyword state))  "getting over an infection"
      (> e 20)                "well fed"
      :else                   "content")))

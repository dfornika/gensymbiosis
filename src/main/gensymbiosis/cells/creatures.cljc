(ns gensymbiosis.cells.creatures
  "A storm of four colours (gensymbiosis.cells.storm/in-colours).

  The cells come in four colours, which are their types, and the weather is
  which creature they make: each spell's genome was found by searching for
  bodies with a clear part for each colour that hold together under fire.

  The pilot carries two of the four bolts into a stage. A bolt that hits a
  cell of its own colour sinks into the cells round it, whatever they are,
  and any other bolt works slowly: it's the part that's hit that counts. Young cells take a
  parent's colour, but for a few strays, so what the pilot leaves alive is
  what the storm becomes. The strays also see to it that no colour is ever
  quite lost, since a body needs all its parts."
  (:require [gensymbiosis.cells.sim :as sim]))

(def hues
  "The colours, each at its number as a cell type."
  [:amber :blue :pink :green])

(def cfg
  "What's different in cfg for a storm of four colours."
  {:hues? true
   :per-side 4 :start-per-side 200
   :hue-right 1.5      ;; how much of a bolt's charge gets in at its own colour
   :hue-wrong 0.35     ;; and any other
   :hue-own 0.3        ;; how much more of it goes to its own colour than to others
   :stray 0.2          ;; the share of young of any colour at all
   ;; a small splash, so a bolt is about the part it hits
   :soak 0.05 :soak-most 8
   ;; a bolt is as strong as the meter is full, from the first of these to
   ;; the second
   :strength [0.7 1.5]
   :recharge 4.0
   ;; left full for :brew-after seconds the meter starts on a power shot, ready
   ;; :brew seconds later. Its charge is this many bolts', for more cells
   :brew-after 0.3 :brew 1.5
   :power-shot 8.0 :power-soak 0.09 :power-most 24
   ;; it goes faster and further, and pushes the ship back this fast
   :power-speed 1.6 :power-life 0.5 :recoil 0.1
   ;; what a cell gives those within reach as it burns out
   :scorch 0.1 :scorch-reach 0.07
   ;; a chain of so many cells is worth this much more for each, and one of
   ;; so many set off by a single power shot, and nothing else, this much
   :chain-least 50 :chain-bonus 20
   :shot-least 20 :shot-bonus 40
   ;; bodies need plenty of cells about to grow from
   :sparse 130 :trickle 16
   :form-steps 3       ;; how much faster than life they grow before a stage
   :shy -0.8})         ;; and how the ship's place pushes them off meanwhile

(def spells
  "The creatures, as weather."
  (update-vals
   {:caterpillars {:label "Caterpillars" :say "Bands from end to end"
                   :within [[0.38 0.27 0.04 0.96] [0.59 0.99 0.54 -0.21] [-0.10 0.80 0.68 0.72] [1.00 -0.83 0.30 1.00]]
                   :cells 60 :smell 0.2}
    :stacks       {:label "Stacks" :say "Short and sturdy"
                   :within [[0.02 -1.00 1.00 0.85] [-0.85 0.30 0.77 1.00] [0.22 -0.58 0.91 1.00] [-0.30 0.49 1.00 0.98]]
                   :cells 60 :smell 0.2}
    :beetles      {:label "Beetles" :say "A core between two wings"
                   :within [[0.67 0.63 1.00 -0.56] [-0.15 -0.17 1.00 0.58] [-0.29 0.73 0.17 0.67] [-0.79 0.77 -0.14 0.90]]
                   :cells 60 :smell 0.3}
    :worms        {:label "Worms" :say "They join end to end"
                   :within [[0.71 0.72 -0.18 0.85] [-0.94 0.76 0.80 0.01] [-0.54 0.40 0.55 0.54] [0.35 0.32 0.90 0.54]]
                   :cells 60 :smell 0.2}
    :eels         {:label "Eels" :say "Long, and hard to break"
                   :within [[0.38 0.32 -0.54 0.80] [0.42 0.99 0.46 -0.21] [-0.09 0.72 0.87 0.98] [0.16 -0.51 0.12 0.79]]
                   :cells 60 :smell 0.3}}
   (fn [{:keys [within] :as spell}]
     (-> spell (dissoc :within) (assoc :hues? true :genome {:within within :rival [0.0 0.0 0.0 0.0] :drive 0.0})))))

(def stages
  "What each stage changes in cfg, and its weather after what it :starts
  with. A body takes ten seconds or more to grow, so each creature stays for
  half a stage, more of its cells coming in part way. The sturdiest are
  last, when the colours are least even."
  [{:tune {:run-seconds 60.0 :hunter-first 20.0 :hunters-by [[0.0 1]] :starts :beetles}
    :script [:beetles :stacks :stacks]}
   {:tune {:run-seconds 60.0 :hunter-first 10.0 :hunters-by [[0.0 1] [25.0 2]] :starts :worms}
    :script [:worms :caterpillars :caterpillars]}
   {:tune {:run-seconds 60.0 :hunter-first 6.0 :hunters-by [[0.0 2] [30.0 3]] :starts :stacks}
    :script [:stacks :eels :eels]}])

(defn coming
  "The creatures of stage `n` (from 1), in order."
  [n]
  (let [{:keys [tune script]} (nth stages (dec n))]
    (vec (distinct (cons (:starts tune) script)))))

(defn lets-in
  "How much of a bolt's charge gets in where it hits a cell of type `t`."
  [{:keys [hue-right hue-wrong]} t bolt]
  (if (= bolt (nth hues t)) hue-right hue-wrong))

(defn takes
  "What a cell of type `t` takes of what gets in, 1 on the whole. It's what
  turns the storm from the colours that are fired at it."
  [{:keys [hue-own]} t bolt]
  (if (= bolt (nth hues t)) (+ 1.0 hue-own) (- 1.0 hue-own)))

(defn breeders
  "The type of each cell of `world` that `ok?` (of its number)."
  [world ok?]
  (into [] (comp (filter ok?) (map #(int (aget ^ints (:types world) %)))) (range (sim/live-count world))))

(defn breed!
  "Make each of `cells` (numbers of cells of `world`) the young of one of
  `parents`, at random."
  [{:keys [stray]} world parents cells]
  (let [pick (fn [xs] (nth xs (int (* (count xs) (sim/rand! world)))))]
    (doseq [i cells]
      (aset ^ints (:types world) i
            (int (if (or (empty? parents) (< (sim/rand! world) stray)) (pick [0 1 2 3]) (pick parents)))))))

(defn tally
  "How many of `parents` there are of each colour."
  [parents]
  (let [n (frequencies parents)]
    (into {} (map-indexed (fn [t hue] [hue (get n t 0)])) hues)))

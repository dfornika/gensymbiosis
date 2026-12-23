(ns gensymbiosis.cells.strains
  "How the cells of a storm in stages breed (gensymbiosis.cells.storm).

  Each cell has a coat: a number from -1 to 1, amber above 0 and blue
  below. A bolt works best on a coat of its own colour, and the thicker the
  coat the less a bolt of the other colour gets in, though some always does.
  No coat is good against both, so a storm shot at with one colour turns
  into the other.

  A cell's type, which is what other cells go by, is what its coat looks
  like: amber, bare or blue. Like sticks to like (`sorted`), so a clump is
  mostly of one colour and the pilot can tell which bolt it calls for.

  Every cell that arrives is the young of one that's alive, with its coat a
  little changed. A cell has young only once it has lived a while, and
  nothing else decides who breeds, so what the pilot leaves alive is what
  the storm becomes.

  A strain is the cells descended from one founder with much the same coat.
  A cell whose coat has come far enough from its strain's founds a new one.
  The strains are a vector of {:id :parent :stage :at :coat}, each :id its
  own place in it, and :at the seconds flown when it began. A cell's coat
  and strain are in the world's :coat and :strain arrays."
  (:require [gensymbiosis.cells.sim :as sim]))

(def cfg
  {:coat-holds 2.2     ;; a full coat lets in e^-this of the other bolt's charge,
   :coat-least 0.3     ;; but never less than this,
   :coat-weak  1.5     ;; and at most this many times its own
   :coat-drift 0.2     ;; the most a coat usually changes from parent to young
   :coat-leap  0.08    ;; the share of young that change by up to
   :leap-most  0.5     ;; this much instead
   :grown      10.0    ;; seconds a cell must live before it has young
   :stranger   -0.5    ;; how amber and blue cells take to each other
   :mingle     0.25    ;; how much of a spell's pull there is between bare and coated
   :coat-shows 0.12    ;; a coat thinner than this looks bare
   :strain-apart 0.3   ;; a coat this far from its strain's founds another
   :founders [[0.0 0.5] [0.35 0.25] [-0.35 0.25]]})  ;; coats, and shares

(defn lets-in
  "How much of a bolt's charge gets through `coat`. Bolts are :amber or
  :blue."
  [{:keys [coat-holds coat-least coat-weak]} coat bolt]
  (max coat-least (min coat-weak (Math/exp (* coat-holds coat (if (= :blue bolt) -1.0 1.0))))))

(defn looks
  "What a cell with this coat passes for, as a cell type: 0 amber, 1 bare,
  2 blue."
  [{:keys [coat-shows]} coat]
  (cond (> coat coat-shows) 0 (< coat (- coat-shows)) 2 :else 1))

(defn sorted
  "A spell's genome for cells that keep to their own kind: amber and blue
  push each other away, and both mind the bare ones less than usual."
  [{:keys [stranger mingle]} genome]
  (let [[[own nxt prv]] (:within genome)
        bare (* mingle nxt) coated (* mingle prv)]
    (assoc genome :within [[own bare stranger] [coated own coated] [stranger bare own]])))

(defn- dress! [cfg world i strain coat]
  (aset ^doubles (:strain world) i (double strain))
  (aset ^doubles (:coat world) i (double coat))
  (aset ^ints (:types world) i (int (looks cfg coat))))

(defn- drifted [{:keys [coat-drift coat-leap leap-most]} world coat]
  (let [most (if (< (sim/rand! world) coat-leap) leap-most coat-drift)]
    (-> (+ coat (* most (- (* 2.0 (sim/rand! world)) 1.0))) (max -1.0) (min 1.0))))

(defn found!
  "Give every cell of a new storm the coat of one of the founders. Returns
  their strains."
  [{:keys [founders] :as cfg} world]
  (dotimes [i (sim/live-count world)]
    (let [r (sim/rand! world)
          s (loop [s 0 r r]
              (let [share (second (nth founders s))]
                (if (or (< r share) (= s (dec (count founders)))) s (recur (inc s) (- r share)))))]
      (dress! cfg world i s (first (nth founders s)))))
  (vec (map-indexed (fn [s [coat _]] {:id s :parent nil :stage 1 :at 0.0 :coat coat}) founders)))

(defn breeders
  "The [strain coat] of each cell of `world` that `ok?` (of its number)."
  [world ok?]
  (into [] (comp (filter ok?) (map (fn [i] [(int (aget ^doubles (:strain world) i)) (aget ^doubles (:coat world) i)])))
        (range (sim/live-count world))))

(defn breed!
  "Make each of `cells` (numbers of cells of `world`) the young of one of
  `parents`, at random. Returns `strains` with any they found, stamped with
  `birth` ({:stage :at}). Young of one wave that leave the same strain the
  same way found one strain together."
  [{:keys [strain-apart] :as cfg} world strains parents cells birth]
  (loop [[i & more] (seq cells) strains strains made {}]
    (if (nil? i)
      strains
      (let [[s was] (nth parents (int (* (count parents) (sim/rand! world))))
            coat    (drifted cfg world was)
            apart   (- coat (:coat (nth strains s)))
            way     [s (pos? apart)]
            new?    (> (abs apart) strain-apart)
            id      (cond (not new?) s (made way) (made way) :else (count strains))]
        (dress! cfg world i id coat)
        (if (= id (count strains))
          (recur more (conj strains (merge birth {:id id :parent s :coat coat})) (assoc made way id))
          (recur more strains made))))))

(defn tally
  "How many of `parents` are of each strain, {id n}."
  [parents]
  (frequencies (map first parents)))

(defn worn
  "How many of `breeders` wear a coat thick enough to notice, by colour."
  [{:keys [coat-shows]} breeders]
  {:amber (count (filter #(> (second %) coat-shows) breeders))
   :blue  (count (filter #(< (second %) (- coat-shows)) breeders))})

(defn mean-coat [parents]
  (if (seq parents) (/ (reduce + (map second parents)) (count parents)) 0.0))

;; ---------------------------------------------------------------------------
;; The family tree

(defn tree
  "The strains worth showing, for drawing: those that were ever at least
  `share` of the storm, and the ones they came from. `census` is a vector of
  {:at :counts} through the run. In an order that keeps families together,
  each strain with its :depth, :peak (its greatest share), :until (when it was
  last seen) and :sizes ([at share] through its life)."
  [strains census share]
  (let [total  (mapv #(max 1 (reduce + (vals (:counts %)))) census)
        sizes  (fn [id] (into [] (keep (fn [[{:keys [at counts]} n]]
                                         (when-let [c (get counts id)] [at (/ (double c) n)])))
                              (map vector census total)))
        lives  (mapv #(let [z (sizes (:id %))]
                        (assoc % :sizes z :peak (reduce max 0.0 (map second z)) :until (or (first (peek z)) (:at %))))
                     strains)
        shown  (reduce (fn [out {:keys [id peak]}]
                         (if (< peak share)
                           out
                           (loop [out out id id]
                             (if (or (nil? id) (out id)) out (recur (conj out id) (:parent (nth strains id)))))))
                       #{} lives)
        young  (group-by :parent (filter (comp shown :id) lives))]
    (letfn [(walk [depth s] (cons (assoc s :depth depth) (mapcat #(walk (inc depth) %) (young (:id s)))))]
      (vec (mapcat #(walk 0 %) (young nil))))))

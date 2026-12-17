(ns gensymbiosis.life.genes
  "Genes and genomes, as data, for the hosts and the (computer) viruses.

  A gene is a small list, such as (map (+ 3)) or (tag odd? :virion), from a
  fixed vocabulary. Each gene stands for a transducer. A genome is a vector
  of genes, and expressing it composes their transducers in order and runs
  a batch of inputs through them. So reordering genes changes what an
  organism does, and mutation, crossover, inversion and a virus splicing
  itself in are all plain vector operations.

  Genes are never eval'd: `gene->xf` builds each transducer from the data
  by hand, and anything it doesn't recognise is a dud gene that does
  nothing (it is still carried, and can still mutate into something). So a
  genome from anywhere, a browser included, is safe to express.
  gensymbiosis.life.schema says exactly which genes are viable.

  The vocabulary (n is a whole number):
    (map F)          F on every number: inc, dec, (+ n), (- n), (* n),
                     (mod n), (quot n)
    (filter P)       keep the numbers where P holds: even?, odd?, pos?,
    (remove P)       neg?, zero?, (< n), (> n), (= n)
    (take n)         the first n items, (drop n) all but the first n
    (dedupe)         no item twice in a row
    (repeat n)       every item n times (n is 1 to 3)
    (sum n)          add up the numbers n at a time (n is 2 to 4)
    (tag P K)        after each number where P holds, also emit K, a
                     token: :divide or :virion

  Numbers flow in and numbers and tokens flow out. What they mean is up to
  the world (gensymbiosis.world): numbers are food, :divide asks to
  reproduce, :virion makes a virus, if the host has one in it. Genes that
  work on numbers let tokens pass by.

  Expression has a budget: every item crossing from one gene to the next
  costs a step, and when the steps run out the batch stops there."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]))

;; ---------------------------------------------------------------------------
;; The vocabulary

(def limit
  "Numbers stay within plus or minus this."
  10000)

(def tokens #{:divide :virion})

(def gene-ops '#{map filter remove take drop dedupe repeat sum tag})

(def max-arg 100)

(defn- clamp [x] (max (- limit) (min limit x)))

(defn- small-int? [n lo hi]
  (and (int? n) (<= lo n hi)))

(defn num-fn
  "A function on numbers from its form, or nil."
  [f]
  (cond
    (= f 'inc) inc
    (= f 'dec) dec
    (and (seq? f) (= 2 (count f)))
    (let [[op n] f]
      (case op
        + (when (small-int? n (- max-arg) max-arg) #(+ % n))
        - (when (small-int? n (- max-arg) max-arg) #(- % n))
        * (when (small-int? n (- max-arg) max-arg) #(* % n))
        mod (when (small-int? n 1 max-arg) #(mod % n))
        quot (when (small-int? n 1 max-arg) #(quot % n))
        nil))
    :else nil))

(defn pred
  "A predicate on numbers from its form, or nil."
  [p]
  (cond
    (= p 'even?) even?
    (= p 'odd?) odd?
    (= p 'pos?) pos?
    (= p 'neg?) neg?
    (= p 'zero?) zero?
    (and (seq? p) (= 2 (count p)))
    (let [[op n] p]
      (when (small-int? n (- limit) limit)
        (case op
          < #(< % n)
          > #(> % n)
          = #(= % n)
          nil)))
    :else nil))

(defn- on-numbers [f] (fn [x] (if (number? x) (clamp (f x)) x)))

(defn- sum-chunk [chunk]
  (let [nums (filter number? chunk)]
    (cond-> (vec (remove number? chunk))
      (seq nums) (conj (clamp (reduce + nums))))))

(defn gene->xf
  "The transducer a gene stands for, or nil for a dud."
  [gene]
  (when (and (seq? gene) (contains? gene-ops (first gene)))
    (let [[op a b] gene
          n (count gene)]
      (case op
        map    (when (= n 2) (when-let [f (num-fn a)] (map (on-numbers f))))
        filter (when (= n 2) (when-let [p (pred a)] (filter #(or (not (number? %)) (p %)))))
        remove (when (= n 2) (when-let [p (pred a)] (filter #(or (not (number? %)) (not (p %))))))
        take   (when (and (= n 2) (small-int? a 0 16)) (take a))
        drop   (when (and (= n 2) (small-int? a 0 16)) (drop a))
        dedupe (when (= n 1) (dedupe))
        repeat (when (and (= n 2) (small-int? a 1 3)) (mapcat #(repeat a %)))
        sum    (when (and (= n 2) (small-int? a 2 4)) (comp (partition-all a) (mapcat sum-chunk)))
        tag    (when (and (= n 3) (contains? tokens b))
                 (when-let [p (pred a)]
                   (mapcat #(if (and (number? %) (p %)) [% b] [%]))))
        nil))))

(defn dud? [gene] (nil? (gene->xf gene)))

;; ---------------------------------------------------------------------------
;; Expression

(def default-budget 256)
(def max-out 32)

(defn- metered
  "A transducer that charges one step per item and stops the batch when
  the budget (a volatile) runs out."
  [left]
  (fn [rf]
    (fn
      ([] (rf))
      ([acc] (rf acc))
      ([acc x]
       (if (neg? (vswap! left dec))
         (reduced acc)
         (rf acc x))))))

(defn express
  "Run `inputs` through `genome`. Returns {:out [...] :steps n :spent? bool},
  where :spent? means the budget ran out before the batch was through."
  ([genome inputs] (express genome inputs {}))
  ([genome inputs {:keys [budget] :or {budget default-budget}}]
   (let [left (volatile! budget)
         xfs  (keep gene->xf genome)
         xf   (apply comp (concat (mapcat (fn [g] [(metered left) g]) xfs)
                                  [(metered left) (take max-out)]))
         out  (into [] xf inputs)]
     {:out out :steps (- budget (max 0 @left)) :spent? (neg? @left)})))

;; ---------------------------------------------------------------------------
;; Making genes up, and changing them

(def max-genes 24)

(defn- rand-arg [lo hi] (+ lo (rand-int (inc (- hi lo)))))

(defn random-num-fn []
  (case (rand-int 7)
    0 'inc
    1 'dec
    2 (list '+ (rand-arg 1 12))
    3 (list '- (rand-arg 1 12))
    4 (list '* (rand-arg 2 3))
    5 (list 'mod (rand-arg 2 20))
    6 (list 'quot (rand-arg 2 4))))

(defn random-pred []
  (case (rand-int 8)
    0 'even?
    1 'odd?
    2 'pos?
    3 'zero?
    4 (list '< (rand-arg 0 20))
    5 (list '> (rand-arg 0 20))
    6 (list '= (rand-arg 0 20))
    7 'neg?))

(defn random-gene
  "A random viable gene."
  []
  (case (rand-int 12)
    (0 1 2) (list 'map (random-num-fn))
    3 (list 'filter (random-pred))
    4 (list 'remove (random-pred))
    5 (list 'take (rand-arg 2 12))
    6 (list 'drop (rand-arg 1 4))
    7 (list 'dedupe)
    8 (list 'repeat (rand-arg 2 3))
    9 (list 'sum (rand-arg 2 4))
    10 (list 'tag (random-pred) :divide)
    11 (list 'tag (random-pred) :virion)))

(defn- nudge [n lo hi]
  (max lo (min hi (+ n (rand-nth [-3 -2 -1 1 2 3])))))

(defn mutate-gene
  "A small change to one gene: nudge a number, swap a function or a
  predicate, or (rarely) a whole new gene."
  [gene]
  (if (or (not (seq? gene)) (< (rand) 0.15))
    (random-gene)
    (let [[op a b] gene
          tweak-fn (fn [f]
                     (if (and (seq? f) (int? (second f)) (< (rand) 0.7))
                       (let [[o n] f
                             lo (if ('#{mod quot} o) 1 (- max-arg))]
                         (list o (nudge n lo max-arg)))
                       (random-num-fn)))
          tweak-pred (fn [p]
                       (if (and (seq? p) (int? (second p)) (< (rand) 0.7))
                         (list (first p) (nudge (second p) (- max-arg) max-arg))
                         (random-pred)))]
      (case op
        map    (list 'map (tweak-fn a))
        filter (list (rand-nth '[filter remove]) (tweak-pred a))
        remove (list (rand-nth '[filter remove]) (tweak-pred a))
        take   (list (rand-nth '[take drop]) (if (int? a) (nudge a 0 16) 4))
        drop   (list (rand-nth '[take drop]) (if (int? a) (nudge a 0 16) 1))
        repeat (list 'repeat (rand-arg 1 3))
        sum    (list 'sum (rand-arg 2 4))
        tag    (if (< (rand) 0.2)
                 (list 'tag a (if (= b :divide) :virion :divide))
                 (list 'tag (tweak-pred a) b))
        (random-gene)))))

(defn- cap [genome] (vec (take max-genes genome)))

(defn point-mutate [genome]
  (if (empty? genome)
    [(random-gene)]
    (update (vec genome) (rand-int (count genome)) mutate-gene)))

(defn insert-gene [genome]
  (let [g (vec genome) i (rand-int (inc (count g)))]
    (cap (concat (subvec g 0 i) [(random-gene)] (subvec g i)))))

(defn delete-gene [genome]
  (let [g (vec genome)]
    (if (<= (count g) 1)
      g
      (let [i (rand-int (count g))]
        (into (subvec g 0 i) (subvec g (inc i)))))))

(defn duplicate-gene [genome]
  (let [g (vec genome)]
    (if (empty? g)
      g
      (let [i (rand-int (count g))]
        (cap (concat (subvec g 0 (inc i)) [(nth g i)] (subvec g (inc i))))))))

(defn swap-genes
  "Swap two neighbours: same genes, another order."
  [genome]
  (let [g (vec genome)]
    (if (< (count g) 2)
      g
      (let [i (rand-int (dec (count g)))]
        (assoc g i (nth g (inc i)) (inc i) (nth g i))))))

(defn invert
  "Reverse the order of a stretch of genes."
  [genome]
  (let [g (vec genome) n (count g)]
    (if (< n 2)
      g
      (let [i (rand-int (dec n))
            j (+ i 2 (rand-int (- n i 1)))]
        (vec (concat (subvec g 0 i) (reverse (subvec g i j)) (subvec g j)))))))

(def mutations
  "What can happen to a genome as it's copied, and how often (out of the
  total)."
  [[point-mutate 5] [insert-gene 2] [delete-gene 2] [duplicate-gene 1]
   [swap-genes 2] [invert 1]])

(defn mutate
  "Copy a genome with, on average, `rate` changes."
  ([genome] (mutate genome 0.6))
  ([genome rate]
   (let [total (reduce + (map second mutations))
         pick  (fn []
                 (loop [r (rand total) [[f w] & more] mutations]
                   (if (or (< r w) (empty? more)) f (recur (- r w) more))))]
     (loop [g (vec genome) left rate]
       (cond
         (<= left 0) (cap g)
         (< (rand) (min 1 left)) (recur ((pick) g) (dec left))
         :else (cap g))))))

(defn crossover
  "One-point crossover: the start of `a` and the end of `b`."
  [a b]
  (let [a (vec a) b (vec b)]
    (if (or (empty? a) (empty? b))
      (vec (or (not-empty a) b))
      (let [i (rand-int (inc (count a)))
            j (rand-int (inc (count b)))
            child (cap (concat (subvec a 0 i) (subvec b j)))]
        (if (empty? child) [(rand-nth (into a b))] child)))))

;; ---------------------------------------------------------------------------
;; Viruses

(defn splice
  "Insert `segment` into `genome` at index `at` (clamped)."
  [genome segment at]
  (let [g (vec genome) at (max 0 (min (count g) at))]
    (cap (concat (subvec g 0 at) segment (subvec g at)))))

(defn find-segment
  "Where `segment` starts in `genome`, or nil."
  [genome segment]
  (let [g (vec genome) s (vec segment) n (count s)]
    (when (pos? n)
      (first (for [i (range (inc (- (count g) n)))
                   :when (= s (subvec g i (+ i n)))]
               i)))))

(defn excise
  "`genome` without the first copy of `segment` (unchanged if it isn't
  there any more: then it stays, as part of the host)."
  [genome segment]
  (if-let [i (find-segment genome segment)]
    (let [g (vec genome)]
      (into (subvec g 0 i) (subvec g (+ i (count segment)))))
    (vec genome)))

(defn pick-up
  "A virus copied out of a host: its genes, and sometimes the host gene
  next to them, as it was spliced in."
  [genome segment rate]
  (let [g (vec genome) s (vec segment)]
    (if-let [i (when (< (rand) rate) (find-segment g s))]
      (let [before (when (pos? i) (nth g (dec i)))
            after  (when (< (+ i (count s)) (count g)) (nth g (+ i (count s))))]
        (cond
          (and before (or (nil? after) (< (rand) 0.5))) (into [before] s)
          after (conj s after)
          :else s))
      s)))

(defn similarity
  "How alike two genomes are: shared genes over all genes (0 to 1)."
  [a b]
  (let [a (set a) b (set b) all (count (into a b))]
    (if (zero? all) 0 (/ (count (filter a b)) all))))

(defn describe
  "A genome as one line of text."
  [genome]
  (apply str (interpose " " (map pr-str genome))))

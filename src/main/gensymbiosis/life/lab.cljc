(ns gensymbiosis.life.lab
  "The repair bench's tools for byte genomes, on the server and the page:
  finding and annotating genes, MinHash sketches (as in Mash) for quick
  distances, Smith-Waterman local alignment, and a small BLAST-like
  search (seeds, then alignment) over a set of genomes.

  Scores know the opcode table: the same byte scores best, a synonym (a
  different byte for the same opcode, a silent change) nearly as well, a
  byte from the same family a little, anything else counts against."
  (:require [clojure.string :as str]
            [gensymbiosis.life.dna :as dna]))

;; ---------------------------------------------------------------------------
;; Genes and what they're for

(defn- program-writes [p]
  (set (keep (fn [ins] (when (and (seq? ins) (= 'st (first ins))) (second ins))) (rest p))))

(defn function-of
  "A few words for what a protein does."
  [p]
  (let [op (when (seq? p) (first p))]
    (case op
      program   (let [w (program-writes p)]
                  (cond (w 'divide) "reproduction" (w 'move) "movement" (w 'shed) "virion production"
                        (w 'rest) "rest" (w 'eat) "appetite" :else "control"))
      part      "body"
      receptor  "receptor"
      coat      "coat"
      signature "antivirus signature"
      fidelity  "copy fidelity"
      integrase "integrase"
      timed     (str "timed " (str/join ", " (distinct (map function-of (drop 3 p)))))
      tag       (if (= :virion (last p)) "virion production" "reproduction")
      "digestion")))

(defn replicator?
  "Do these proteins make virions themselves? A virus whose own genes
  don't is a parasite: it spreads only from a host whose firmware (or
  another virus in it) does the copying."
  [proteins]
  (boolean (some #(str/includes? (function-of %) "virion production") proteins)))

(defn annotate
  "The genes of `bytes`, in order: {:from :to :proteins :function}, and
  macros outside genes (each makes a gene of its own) with :macro."
  ([bytes] (annotate bytes dna/default-macros))
  ([bytes macros]
   (let [genes (for [[a b] (dna/orfs bytes macros)
                     :let [ps (dna/proteins (subvec (vec bytes) a b) macros)]]
                 {:from a :to b :proteins ps
                  :function (str/join ", " (distinct (map function-of ps)))})
         loose (for [{:keys [at asm gene hex]} (dna/disassemble bytes macros)
                     :when (and (nil? gene) (seq? asm) (= 'macro (first asm)))
                     :let [n  (count (str/split hex #" "))
                           ps (dna/proteins (subvec (vec bytes) at (min (count bytes) (+ at n))) macros)]]
                 {:from at :to (+ at n) :macro (second asm) :proteins ps
                  :function (str/join ", " (distinct (map function-of ps)))})]
     (vec (sort-by :from (concat genes loose))))))

;; ---------------------------------------------------------------------------
;; Sketches

(def k 4)
(def sketch-size 32)

(defn- kmer-hash [kmer]
  (reduce (fn [h b] (mod (+ (* h 257) (long b) 1) 2147483629)) 7 kmer))

(defn sketch
  "The `sketch-size` smallest hashes of `bytes`' k-mers (Mash's bottom
  sketch)."
  [bytes]
  (into (sorted-set) (take sketch-size) (sort (distinct (map kmer-hash (partition k 1 bytes))))))

(defn jaccard
  "Estimated Jaccard similarity of two sketches."
  [a b]
  (let [union (take sketch-size (sort (distinct (concat a b))))
        both  (count (filter #(and (contains? a %) (contains? b %)) union))]
    (if (empty? union) 0.0 (/ both (double (count union))))))

(defn distance
  "Mash distance between two sketches: about the share of bytes that
  differ, 0 to 1."
  [a b]
  (let [j (jaccard a b)]
    (if (zero? j) 1.0
        (min 1.0 (max 0.0 (- (* (/ 1.0 k) (Math/log (/ (* 2 j) (+ 1 j))))))))))

;; ---------------------------------------------------------------------------
;; Alignment

(defn- family [b] (bit-shift-right (long b) 5))

(defn score
  "How well byte x lines up with byte y."
  [x y]
  (cond (= x y) 3
        (= (dna/opcode x) (dna/opcode y)) 2
        (= (family x) (family y)) 0
        :else -2))

(def gap -3)

(defn align
  "Smith-Waterman local alignment of byte vectors a and b. ->
  {:score :a [from to] :b [from to] :pairs [[i j] ...] (nil for a gap)
   :identity (share of aligned pairs that are the same opcode)}"
  [a b]
  (let [a (vec a) b (vec b) n (count a) m (count b)
        w (inc m)
        H #?(:clj (long-array (* (inc n) w)) :cljs (let [arr (js/Array. (* (inc n) w))] (.fill arr 0) arr))
        h (fn [i j] (aget H (+ (* i w) j)))
        best (volatile! [0 0 0])]
    (doseq [i (range 1 (inc n)) j (range 1 (inc m))]
      (let [v (max 0
                   (+ (h (dec i) (dec j)) (score (a (dec i)) (b (dec j))))
                   (+ (h (dec i) j) gap)
                   (+ (h i (dec j)) gap))]
        (aset H (+ (* i w) j) #?(:clj (long v) :cljs v))
        (when (> v (first @best)) (vreset! best [v i j]))))
    (let [[s bi bj] @best]
      (loop [i bi j bj pairs ()]
        (let [here (h i j)]
          (if (or (zero? here) (zero? i) (zero? j))
            (let [ps (vec pairs)
                  matched (filter (fn [[x y]] (and x y)) ps)]
              {:score s :a [i bi] :b [j bj] :pairs ps
               :identity (if (empty? matched) 0.0
                             (/ (count (filter (fn [[x y]] (= (dna/opcode (a x)) (dna/opcode (b y)))) matched))
                                (double (count matched))))})
            (cond
              (= here (+ (h (dec i) (dec j)) (score (a (dec i)) (b (dec j)))))
              (recur (dec i) (dec j) (conj pairs [(dec i) (dec j)]))
              (= here (+ (h (dec i) j) gap))
              (recur (dec i) j (conj pairs [(dec i) nil]))
              :else
              (recur i (dec j) (conj pairs [nil (dec j)])))))))))

(defn- hex2 [b] (let [s #?(:clj (Integer/toHexString b) :cljs (.toString b 16))] (if (= 1 (count s)) (str "0" s) s)))

(defn alignment-text
  "An alignment as three lines: a's bytes, a marker line (| same byte,
  : synonym, . same family) and b's bytes."
  [a b {:keys [pairs]}]
  (let [cell (fn [g i] (if i (hex2 (nth g i)) "--"))
        mark (fn [[i j]] (cond (not (and i j)) "  "
                               (= (nth a i) (nth b j)) "||"
                               (= (dna/opcode (nth a i)) (dna/opcode (nth b j))) "::"
                               (= (family (nth a i)) (family (nth b j))) ".."
                               :else "  "))]
    (str/join "\n" [(str/join " " (map (fn [[i _]] (cell a i)) pairs))
                    (str/join " " (map mark pairs))
                    (str/join " " (map (fn [[_ j]] (cell b j)) pairs))])))

;; ---------------------------------------------------------------------------
;; Search

(defn- opcode-kmers
  "k-mers of opcodes (so synonyms seed too), with where they start."
  [g]
  (map-indexed vector (partition k 1 (map dna/opcode g))))

(defn search
  "Genomes in `db` ([{:id :genome} ...]) like `query`: seeds are shared
  runs of 4 opcodes, and every genome with one is aligned. Best first, at
  most `n` (default 10). -> [{:id :score :identity :seeds :alignment} ...]"
  ([query db] (search query db {}))
  ([query db {:keys [n min-score] :or {n 10 min-score 12}}]
   (let [q     (vec query)
         qk    (set (map second (opcode-kmers q)))]
     (->> db
          (keep (fn [{:keys [genome] :as o}]
                  (let [seeds (count (filter #(contains? qk (second %)) (opcode-kmers (vec genome))))]
                    (when (pos? seeds) (assoc o ::seeds seeds)))))
          ;; Only the 40 with the most seeds get aligned.
          (sort-by (comp - ::seeds))
          (take 40)
          (keep (fn [{:keys [genome] :as o}]
                  (let [g  (vec genome)
                        al (align q g)]
                    (when (>= (:score al) min-score)
                      (assoc (select-keys o [:id :kind :state :hue])
                             :score (:score al) :identity (:identity al) :seeds (::seeds o)
                             :query (:a al) :subject (:b al)
                             :alignment (alignment-text q g al))))))
          (sort-by (comp - :score))
          (take n)
          vec))))

;; ---------------------------------------------------------------------------
;; Family trees

(defn upgma
  "A tree joining `n` things by `dist` (a fn of two indices -> distance),
  the closest pair first, as UPGMA does: each join sits at half the
  average distance between everything on its two sides.
  -> {:leaf i :height 0 :size 1}, or {:height h :size n :kids [a b]};
  nil for nothing."
  [n dist]
  (when (pos? n)
    (let [k2 (fn [x y] [(min x y) (max x y)])]
      (loop [cs   (into {} (map (fn [i] [i {:leaf i :height 0.0 :size 1}])) (range n))
             d    (into {} (for [i (range n) j (range (inc i) n)] [[i j] (double (dist i j))]))
             next n]
        (if (<= (count cs) 1)
          (val (first cs))
          (let [[[a b] dab] (apply min-key val d)
                na (cs a) nb (cs b) sa (:size na) sb (:size nb)
                node {:height (max (/ dab 2) (:height na) (:height nb)) :size (+ sa sb) :kids [na nb]}
                others (remove #{a b} (keys cs))
                d' (into {} (remove (fn [[[x y] _]] (or (= x a) (= x b) (= y a) (= y b)))) d)
                d' (into d' (for [o others]
                              [[o next] (/ (+ (* sa (d (k2 a o))) (* sb (d (k2 b o)))) (+ sa sb))]))]
            (recur (-> cs (dissoc a b) (assoc next node)) d' (inc next))))))))

(defn tree-layout
  "Where to draw a tree as a dendrogram: one row per leaf in the order
  they're met, and lines in (height, row) units, where height is how far
  from the leaves (0) toward the root. -> {:leaves [[i row] ...]
  :lines [[h1 row1 h2 row2] ...] :height root-height}"
  [tree]
  (when tree
    (let [walk (fn walk [{:keys [rows leaves lines] :as acc} t]
                 (if (contains? t :leaf)
                   [(-> acc (update :rows inc) (update :leaves conj [(:leaf t) rows])) [0.0 rows]]
                   (let [[acc pts] (reduce (fn [[acc pts] kid] (let [[acc p] (walk acc kid)] [acc (conj pts p)]))
                                           [acc []] (:kids t))
                         h  (:height t)
                         ys (map second pts)
                         lo (apply min ys) hi (apply max ys)]
                     [(update acc :lines into (conj (mapv (fn [[x y]] [h y x y]) pts) [h lo h hi]))
                      [h (/ (+ lo hi) 2)]])))
          [acc _] (walk {:rows 0 :leaves [] :lines []} tree)]
      (assoc (select-keys acc [:leaves :lines]) :height (:height tree)))))

;; ---------------------------------------------------------------------------
;; The genome map

(def gene-classes
  "The kinds of gene the map colours, in the order a gene's proteins are
  checked: the first that fits names the gene."
  [[:dream        "learnt word" "a macro the world dreamt up, outside any gene"]
   [:timer        "timed"       "expressed on a timer"]
   [:viral        "viral"       "integrase or virion production"]
   [:entry        "coat / receptor" "how viruses get in"]
   [:reproduction "reproduction" "division"]
   [:defence      "defence"     "antivirus signatures, copy fidelity"]
   [:behaviour    "behaviour"   "movement, rest, appetite, control programs"]
   [:body         "body"        "body parts"]
   [:metabolism   "metabolism"  "enzymes that digest food"]
   [:other        "other"       "makes nothing recognisable"]])

(defn- dream-name? [x] (str/starts-with? (str x) "dream"))

(defn gene-class
  "The class of an annotated gene ({:function :macro}), one of the keys of
  `gene-classes`."
  [{:keys [function macro]}]
  (let [f   (str function)
        has #(str/includes? f %)]
    (cond
      (and macro (dream-name? macro)) :dream
      (str/starts-with? f "timed") :timer
      (or (has "integrase") (has "virion")) :viral
      (or (has "coat") (has "receptor")) :entry
      (has "reproduction") :reproduction
      (or (has "antivirus") (has "fidelity")) :defence
      (or (has "movement") (has "rest") (has "appetite") (has "control")) :behaviour
      (has "body") :body
      (has "digestion") :metabolism
      :else :other)))

(defn genome-map
  "What the lab's genome map draws for `bytes`:
    :length  the number of bytes
    :rows    one per instruction, as the ribosome decodes them: {:at :n
             :hex :asm :gene :mark}, with :mark :start or :stop on those
    :genes   annotate's genes, each with its :class, its :rows and how
             many learnt (dream) words it holds (:dream-words)
  Bind dna/*code* around it for a world's own genetic code."
  ([bytes] (genome-map bytes dna/default-macros))
  ([bytes macros]
   (let [rows  (mapv (fn [{:keys [hex asm] :as r}]
                       (assoc r :n (count (str/split hex #" "))
                              :mark (case asm start :start stop :stop nil)))
                     (dna/disassemble bytes macros))
         words (fn [rs] (count (filter #(and (seq? (:asm %)) (= 'macro (first (:asm %)))
                                             (dream-name? (second (:asm %))))
                                       rs)))]
     {:length (count bytes)
      :rows   rows
      :genes  (mapv (fn [{:keys [from to] :as g}]
                      (let [rs (filterv #(and (<= from (:at %)) (< (:at %) to)) rows)]
                        (assoc g :class (gene-class g) :rows rs :dream-words (words rs))))
                    (annotate bytes macros))})))

;; ---------------------------------------------------------------------------
;; Binding: coats against receptors

(defn bits-off
  "How many of the four site bits differ between coat `c` and receptor `r`."
  [c r]
  (let [x (bit-xor (bit-and 15 (long c)) (bit-and 15 (long r)))]
    (count (filter #(bit-test x %) (range 4)))))

(defn binds?
  "Can a virus with these `coats` get into a host with these `receptors`,
  when a coat may be `fit-bits` bits off a receptor? As the world decides
  it: no coat gets into a host with no receptors, and only there."
  [coats receptors fit-bits]
  (if (empty? coats)
    (empty? receptors)
    (boolean (some (fn [c] (some #(<= (bits-off c %) fit-bits) receptors)) coats))))

(defn best-pair
  "The coat and receptor that come closest: {:coat :receptor :off}, or nil
  if either side has none."
  [coats receptors]
  (when (and (seq coats) (seq receptors))
    (apply min-key :off (for [c (sort coats) r (sort receptors)]
                          {:coat c :receptor r :off (bits-off c r)}))))

(defn binding-report
  "How the organism on the bench meets the other side in a sample.
  `mine` is its traits; `others` the traits of the other side (hosts for a
  virus, viruses for a host). Rows group the others by their sites (their
  receptors, or coats), most common first: {:sites :count :pair :fits?}.
  Also :fits, how many of the others it binds."
  [kind mine others fit-bits]
  (let [virus? (= kind :virus)
        side   (if virus? :receptors :coats)
        groups (frequencies (map (comp set side) others))
        rows   (for [[sites n] groups
                     :let [[coats receptors] (if virus? [(:coats mine) sites] [sites (:receptors mine)])]]
                 {:sites (vec (sort sites)) :count n
                  :pair (best-pair coats receptors)
                  :fits? (binds? coats receptors fit-bits)})]
    {:rows (vec (sort-by (juxt (comp - :count) (comp str :sites)) rows))
     :fits (reduce + (map :count (filter :fits? rows)))
     :of   (count others)}))

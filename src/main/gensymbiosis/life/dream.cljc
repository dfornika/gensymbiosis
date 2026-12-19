(ns gensymbiosis.life.dream
  "Dream cycles: library learning over a population's firmware.

  At night a world looks over a sample of its robots' genomes for runs of
  instructions that keep coming up, the way DreamCoder and Stitch look
  for common subprograms. The best run becomes a new macro opcode with a
  gensym'd name (a word the world has learnt), and every genome that
  holds the run is rewritten to use it. What the robots make doesn't
  change (the macro expands to the same bytes), but their genomes get
  shorter, which is cheaper to carry, and a mutation can now land on the
  word as a whole.

  A candidate is a run of 2 to `max-run` whole instructions, with no
  macro inside it and nothing cut short. It may have one hole: an
  instruction's single operand left open, filled from the byte after the
  macro opcode, so (cmpi 22) and (cmpi 30) can share a word. A run's
  worth is minimum description length, roughly: every use saves its bytes
  less the opcode and the hole, and the word itself costs its bytes once.

    gain = uses x (bytes - 1 - holes) - bytes

  Only runs that turn up in at least `min-genomes` different genomes
  count. Everything here is pure; the world decides when to dream."
  (:require [gensymbiosis.life.dna :as dna]))

(def defaults
  {:max-run     6    ; most instructions in one word
   :min-genomes 3    ; distinct genomes a run must turn up in
   :min-gain    12   ; bytes a word must save, net, to be learnt
   :max-bytes   24}) ; longest word (as macros may be)

(defn- plain? [ins]
  (and (not= 'macro (:op ins)) (not (:short? ins))))

(defn- whole?
  "Do these instructions account for every byte of `genome`, in order?"
  [genome inss]
  (= (vec genome) (into [] (mapcat :bytes) inss)))

(defn- templates
  "The words a run of instructions could be: its bytes as they are, and
  each version with one single-operand instruction's operand left open."
  [run]
  (let [plain (into [] (mapcat :bytes) run)]
    (cons {:bytes plain :holes 0}
          (keep-indexed
           (fn [j ins]
             (when (= 2 (count (:bytes ins)))
               (let [off (reduce + (map (comp count :bytes) (take j run)))]
                 {:bytes (assoc plain (inc off) :_) :holes 1})))
           run))))

(defn- matches? [template bs]
  (and (= (count template) (count bs))
       (every? true? (map #(or (= :_ %1) (= %1 %2)) template bs))))

(defn candidates
  "Every word worth counting in `genomes` (each read with `macros`):
  {template {:genomes #{i ...} :uses n}}, uses counted once per start.
  The hot loop of a dream, so it keeps one transient map of
  [genomes uses] and stops lengthening a run at the first instruction
  that can't be in a word."
  [genomes macros {:keys [max-run max-bytes] :or {max-run 6 max-bytes 24}}]
  (let [count-run (fn [acc gi run]
                    (reduce (fn [acc {:keys [bytes]}]
                              (if (> (count bytes) max-bytes)
                                acc
                                (let [[gs uses] (get acc bytes)]
                                  (assoc! acc bytes [(conj (or gs #{}) gi) (inc (or uses 0))]))))
                            acc (templates run)))
        acc (reduce
             (fn [acc [gi genome]]
               (let [inss (dna/decode genome macros)]
                 (if-not (whole? genome inss)
                   acc
                   (let [v (vec inss)
                         n (count v)]
                     (reduce
                      (fn [acc i]
                        (if-not (plain? (v i))
                          acc
                          ;; Runs from i of length 2, 3, ... while every
                          ;; instruction in them is plain.
                          (loop [acc acc k 2]
                            (if (and (<= k max-run) (<= (+ i k) n) (plain? (v (+ i k -1))))
                              (recur (count-run acc gi (subvec v i (+ i k))) (inc k))
                              acc))))
                      acc
                      (range n))))))
             (transient {})
             (map-indexed vector genomes))]
    (persistent!
     (reduce-kv (fn [m t [gs uses]] (assoc! m t {:genomes gs :uses uses}))
                (transient {})
                (persistent! acc)))))

(defn holes [template] (count (filter #{:_} template)))

(defn gain [template uses]
  (- (* uses (- (count template) 1 (holes template))) (count template)))

(defn best
  "The word that would save the most in `genomes`, or nil:
  {:bytes template :uses n :genomes n :gain g}."
  ([genomes macros] (best genomes macros defaults))
  ([genomes macros opts]
   (let [{:keys [min-genomes min-gain] :as opts} (merge defaults opts)]
     (->> (candidates genomes macros opts)
          (keep (fn [[t {gs :genomes uses :uses}]]
                  (when (>= (count gs) min-genomes)
                    {:bytes t :uses uses :genomes (count gs) :gain (gain t uses)})))
          (filter #(>= (:gain %) min-gain))
          ;; Most saved; then fewer holes, then longer, then by bytes, so
          ;; the same population always learns the same word.
          (sort-by (juxt (comp - :gain) (comp holes :bytes) (comp - count :bytes)
                         #(mapv (fn [b] (if (= :_ b) -1 b)) (:bytes %))))
          first))))

(defn compress
  "`genome` with every run that fits `template` replaced by the macro in
  `slot`, left to right. The genome as it was when it can't be read
  whole."
  [genome macros slot template]
  (let [inss (vec (dna/decode genome macros))
        k    (count (dna/decode (mapv #(if (= :_ %) 0 %) template) macros))]
    (if-not (whole? genome inss)
      (vec genome)
      (loop [i 0 out []]
        (if (>= i (count inss))
          out
          (let [run (when (<= (+ i k) (count inss)) (subvec inss i (+ i k)))
                bs  (into [] (mapcat :bytes) run)]
            (if (and run (every? plain? run) (matches? template bs))
              (recur (+ i k)
                     (into (conj out (+ dna/macro-base slot))
                           (keep (fn [[t b]] (when (= :_ t) b)) (map vector template bs))))
              (recur (inc i) (into out (:bytes (nth inss i)))))))))))

(defn inline
  "`genome` with the macro in `slot` written out again, as the bytes it
  stands for (a word forgotten, or taken somewhere that doesn't know it)."
  [genome macros slot]
  (let [inss (dna/decode genome macros)
        m    (get macros slot)]
    (if (or (nil? m) (not (whole? genome inss)))
      (vec genome)
      (into [] (mapcat (fn [ins]
                         (if (and (= 'macro (:op ins)) (= slot (:id ins)) (not (:short? ins)))
                           (loop [[t & ts] (:bytes m) args (:args ins) out []]
                             (cond (nil? t) out
                                   (= :_ t) (recur ts (rest args) (conj out (or (first args) 0)))
                                   :else (recur ts args (conj out t))))
                           (:bytes ins))))
            inss))))

(defn uses
  "How many times `genome` says the macro in `slot`."
  [genome macros slot]
  (count (filter #(and (= 'macro (:op %)) (= slot (:id %))) (dna/decode genome macros))))

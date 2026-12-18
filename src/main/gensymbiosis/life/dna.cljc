(ns gensymbiosis.life.dna
  "Genomes as bytes, and the ribosome that reads them.

  A genome is a vector of bytes (0 to 255) and does nothing by itself. The
  ribosome reads it, like a CPU fetching instructions, and makes proteins:

    bytes --decode--> instructions --expand macros--> --translate--> proteins

  Decoding is a linear sweep from byte 0. Each byte is an opcode; some
  opcodes take the bytes after them as operands. The opcode table maps the
  256 bytes onto about 50 opcodes:

    bits 7 6 5   the family (eight of them)
    bits 4 3 2   the member within the family
    bits 1 0     wobble: the four bytes that differ only here mean the same

  So a quarter of single bit flips change nothing (silent), and most of
  the rest land in the same family (map becomes another map, ld becomes
  st). Common opcodes take two member slots, so a flip often lands on the
  same one. The top 16 bytes (240 to 255) are macro opcodes, one macro
  each, from a table that maps each to a sequence of bytes (with holes for
  operands); expanding them is like RNA processing between gene and
  protein. A few opcodes are illegal: halt jams the ribosome, skip eats the
  next byte (a frameshift on purpose), echo makes the last protein again.

  Translation: `start` opens a gene, `stop` closes it, and bytes outside a
  gene make nothing. Inside a gene, each enzyme or structural opcode makes
  one protein, and the CPU instructions are gathered into one program
  protein for the gene. An insertion or deletion shifts the reading frame,
  so operands are read as opcodes and the rest of the gene is garbled. A
  lost stop runs the gene on into the next.

  Proteins are plain data forms:
    enzymes     the gene vocabulary of gensymbiosis.life.genes, which
                digest food: (map (+ 6)), (filter (> 3)), (tag even? :divide)
    structural  (part :antenna) (receptor 3) (coat 3) (signature 1 2 3)
                (fidelity 5) (integrase)
    program     (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide))
                which runs each tick on the robot's CPU (gensymbiosis.life.cpu)

  Also here: an assembler and a disassembler (mnemonics to bytes and back),
  mutation and recombination on bytes, and distances between genomes."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [clojure.string :as str]
            [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]
            #?(:clj [clojure.edn] :cljs [cljs.reader])))

;; ---------------------------------------------------------------------------
;; The opcode table

(def families
  "Eight families of eight members. A byte's top three bits pick the
  family, the next three the member."
  '[[nop      start    start      stop       stop       halt       skip      echo]
    [map-inc  map-dec  map-add    map-add    map-sub    map-sub    map-mul   map-mod]
    [map-quot filter   filter     remove     remove     take       drop      dedupe]
    [repeat   sum      tag-divide tag-divide tag-virion tag-virion timer     nop]
    [part     part     receptor   receptor   coat       coat       signature fidelity]
    [ld       ld       ldi        ldi        st         st         add       sub]
    [addi     subi     cmpi       cmpi       blt        bge        beq       jmp]
    [rnd      end      end        integrase  macro      macro      macro     macro]])

(def macro-base
  "Bytes from here up are macro opcodes, one macro each."
  240)

(def opcode
  "The opcode of every byte."
  (vec (for [b (range 256)]
         (get-in families [(bit-shift-right b 5) (bit-and (bit-shift-right b 2) 7)]))))

;; ---------------------------------------------------------------------------
;; Variant genetic codes

(def codes
  "Genetic codes a world can use, by number. Each reads a few bytes as
  another opcode than the standard table does, the way mitochondria read
  UGA as tryptophan instead of stop. A world that changes its code has its
  robots and viruses recoded (see `recoding`), so they make the same
  proteins as before; newcomers through a portal aren't, and read some of
  their own bytes differently. Ochre is named after the E. coli strain
  whose recoded genome turns away viruses: here the coat bytes 144-147
  read as receptors, so a virus written in the standard code arrives with
  no coat and can't get in, while viruses born on the spot use 148-151."
  {0 {:name "standard" :doc "the table above" :reassign {}}
   1 {:name "ochre" :doc "coat bytes 144-147 read as receptors"
      :reassign (zipmap (range 144 148) (repeat 'receptor))}
   2 {:name "mirror" :doc "map-inc and map-dec swap (bytes 32-39)"
      :reassign (merge (zipmap (range 32 36) (repeat 'map-dec))
                       (zipmap (range 36 40) (repeat 'map-inc)))}
   3 {:name "marker" :doc "a spare nop (bytes 124-127) reads as mark and a spare end (232-235) as seek, so programs jump by label, as Tierra does"
      :reassign (merge (zipmap (range 124 128) (repeat 'mark))
                       (zipmap (range 232 236) (repeat 'seek)))}})

(def ^:dynamic *code*
  "The reassigned bytes in force while reading (byte -> opcode), or nil for
  the standard code. Worlds bind it to their own code."
  nil)

(defn reassignments
  "The reassigned bytes of code number `n` (unknown numbers are standard)."
  [n]
  (:reassign (get codes (long (or n 0))) {}))

(defn op-of
  "The opcode of byte `b` under the code in force (or under `code`)."
  ([b] (op-of *code* b))
  ([code b] (or (get code b) (opcode b))))

(defn- ones [x]
  (loop [x x n 0] (if (zero? x) n (recur (bit-and x (dec x)) (inc n)))))

(defn recoding
  "A table (256 bytes) that rewrites a genome written in code `from` so it
  reads the same in code `to`: every byte whose opcode differs between the
  two becomes the nearest byte (fewest bits apart) that means it in `to`.
  Byte by byte, like a recoded genome; an operand that happens to be one
  of those bytes changes too."
  [from to]
  (vec (for [b (range 256)
             :let [op (op-of from b)]]
         (if (= op (op-of to b))
           b
           (or (first (sort-by #(ones (bit-xor b %))
                               (filter #(= op (op-of to %)) (range macro-base))))
               b)))))

(defn recode
  "`g` (bytes, or a macro template with :_ holes) through `table`."
  [table g]
  (mapv #(if (int? %) (nth table %) %) g))

(def operands
  "What each opcode reads after it."
  '{skip       [:any]
    map-add    [:small] map-sub [:small] map-mul [:mul] map-mod [:div] map-quot [:div]
    filter     [:pred] remove [:pred] tag-divide [:pred] tag-virion [:pred]
    take       [:count] drop [:count] repeat [:times] sum [:chunk]
    part       [:part] receptor [:site] coat [:site] fidelity [:level]
    signature  [:any :any :any]
    timer      [:byte :byte]
    ld         [:addr] st [:addr] add [:addr] sub [:addr]
    ldi        [:byte] addi [:byte] subi [:byte] cmpi [:byte]
    blt        [:skip] bge [:skip] beq [:skip] jmp [:jump]
    mark       [:site] seek [:site]})

(def enzyme-ops '#{map-inc map-dec map-add map-sub map-mul map-mod map-quot filter remove
                   take drop dedupe repeat sum tag-divide tag-virion})
(def structural-ops '#{part receptor coat signature fidelity integrase})
(def cpu-ops '#{ld ldi st add sub addi subi cmpi blt bge beq jmp rnd end mark seek})
(def control-ops '#{nop start stop halt skip echo timer})

(def parts [:wheel :tread :legs :arm :antenna :dish :panel :tank])

(def ports
  "The robot CPU's addresses: eight sensors, five motors, three cells of
  memory that keep their values from tick to tick."
  '[energy food age infected viruses clock crowd random
    eat move divide shed rest m0 m1 m2])

(def preds '[even? odd? pos? zero? neg? < > =])

(def max-bytes 192)
(def max-virus-bytes 48)

;; Operand codes: byte -> value, and value -> the plain byte for it.

(defn- clamp [lo hi x] (max lo (min hi x)))

(defn- read-operand [kind b]
  (case kind
    :any   b
    :byte  b
    :small (inc (bit-and b 15))
    :mul   (+ 2 (bit-and b 1))
    :div   (+ 2 (bit-and b 15))
    :count (bit-and b 15)
    :times (inc (mod b 3))
    :chunk (+ 2 (mod b 3))
    :part  (nth parts (bit-and b 7))
    :site  (bit-and b 15)
    :level (bit-and b 7)
    :addr  (nth ports (bit-and b 15))
    :skip  (bit-and b 7)
    :jump  (- (bit-and b 15) 8)
    :pred  (let [p (nth preds (bit-and b 7))]
             (if ('#{< > =} p) (list p (bit-shift-right b 3)) p))))

(defn- index-of [xs x] (first (keep-indexed #(when (= x %2) %1) xs)))

(defn- write-operand
  "The byte for `v` as an operand of `kind`, or throws."
  [kind v]
  (let [bad #(throw (ex-info (str "can't encode " (pr-str v) " as " (name kind)) {:kind kind :value v}))
        n   #(if (number? v) (long v) (bad))]
    (case kind
      (:any :byte) (bit-and (n) 255)
      :small (dec (clamp 1 16 (n)))
      :mul   (- (clamp 2 3 (n)) 2)
      :div   (- (clamp 2 17 (n)) 2)
      :count (clamp 0 15 (n))
      :times (dec (clamp 1 3 (n)))
      :chunk (- (clamp 2 4 (n)) 2)
      :part  (or (index-of parts (keyword v)) (bad))
      :site  (bit-and (n) 15)
      :level (clamp 0 7 (n))
      :addr  (cond (symbol? v) (or (index-of ports v) (bad))
                   (keyword? v) (or (index-of ports (symbol (name v))) (bad))
                   :else (bit-and (n) 15))
      :skip  (clamp 0 7 (n))
      :jump  (+ 8 (clamp -8 7 (n)))
      :pred  (cond
               (seq? v) (let [[op x] v
                              k (index-of preds op)]
                          (if (and k (>= k 5) (number? x))
                            (bit-or k (bit-shift-left (clamp 0 31 (long x)) 3))
                            (bad)))
               :else (or (index-of preds v) (bad))))))

;; ---------------------------------------------------------------------------
;; Macros

(def default-macros
  "The macro opcodes everyone starts with, by byte - 240. Each is a name,
  the bytes it stands for (:_ marks a hole filled from the bytes after the
  macro opcode) and what it's for. Dream cycles will add more, named with
  gensym; a virus may one day carry its own."
  {0 {:name 'reproduce
      :doc "a gene whose program divides once energy reaches the operand"
      ;; start (ld energy) (cmpi _) (blt 2) (ldi 1) (st divide) stop
      :bytes [4 160 0 200 :_ 208 2 168 1 176 10 12]}
   1 {:name 'forage
      :doc "a gene that adds the operand plus one to every number, then drops those of 4 and under"
      ;; start (map (+ _)) (filter (> 4)) stop
      :bytes [4 40 :_ 68 38 12]}})

(defn macro-name->id [macros sym]
  (some (fn [[id m]] (when (= sym (:name m)) id)) macros))

(defn- holes [m] (count (filter #{:_} (:bytes m))))

;; ---------------------------------------------------------------------------
;; Decoding: bytes -> instructions

(defn- arity [macros b]
  (let [op (op-of b)]
    (if (= 'macro op)
      (if-let [m (get macros (- b macro-base))] (holes m) 0)
      (count (operands op)))))

(defn- instruction [macros at bs]
  (let [b  (first bs)
        op (op-of b)]
    (if (= 'macro op)
      {:op 'macro :id (- b macro-base) :args (vec (rest bs)) :at at :bytes bs
       :name (:name (get macros (- b macro-base)))}
      {:op op :args (mapv read-operand (operands op) (rest bs)) :at at :bytes bs})))

(defn decode-xf
  "A transducer from bytes to instructions ({:op :args :at :bytes}). A
  last instruction cut short by the end of the genome comes out with
  :short? true."
  ([macros] (decode-xf macros 0))
  ([macros offset]
   (fn [rf]
     (let [pending (volatile! nil)
           at      (volatile! offset)]
       (fn
         ([] (rf))
         ([acc]
          (rf (if-let [{:keys [start bs]} @pending]
                (unreduced (rf acc (assoc (instruction macros start bs) :short? true)))
                acc)))
         ([acc b]
          (let [i @at]
            (vswap! at inc)
            (if-let [{:keys [start bs need]} @pending]
              (let [bs (conj bs b)]
                (if (= (count bs) (inc need))
                  (do (vreset! pending nil) (rf acc (instruction macros start bs)))
                  (do (vreset! pending {:start start :bs bs :need need}) acc)))
              (let [need (arity macros b)]
                (if (zero? need)
                  (rf acc (instruction macros i [b]))
                  (do (vreset! pending {:start i :bs [b] :need need}) acc)))))))))))

(defn decode
  "The instructions in `bytes`, as the ribosome sees them before macros."
  ([bytes] (decode bytes default-macros))
  ([bytes macros] (into [] (decode-xf macros) bytes)))

;; ---------------------------------------------------------------------------
;; Macro expansion

(def max-macro-depth 3)

(defn- fill [template args]
  (loop [[t & ts] template args args out []]
    (cond
      (nil? t) out
      (= :_ t) (recur ts (rest args) (conj out (or (first args) 0)))
      :else (recur ts args (conj out t)))))

(defn expand
  "One instruction with its macros expanded (to `depth` levels), as a
  vector of instructions. An unknown macro expands to nothing."
  [macros depth ins]
  (if (and (= 'macro (:op ins)) (pos? depth))
    (if-let [m (get macros (:id ins))]
      (into [] (comp (map #(assoc % :at (:at ins) :from (:name m)))
                     (mapcat #(expand macros (dec depth) %)))
            (decode (fill (:bytes m) (:args ins)) macros))
      [])
    [ins]))

(defn expand-xf [macros]
  (mapcat #(expand macros max-macro-depth %)))

;; ---------------------------------------------------------------------------
;; Translation: instructions -> proteins

(defn protein-form
  "The protein an enzyme or structural instruction makes."
  [{:keys [op args]}]
  (let [[a b c] args]
    (case op
      map-inc  '(map inc)
      map-dec  '(map dec)
      map-add  (list 'map (list '+ a))
      map-sub  (list 'map (list '- a))
      map-mul  (list 'map (list '* a))
      map-mod  (list 'map (list 'mod a))
      map-quot (list 'map (list 'quot a))
      filter   (list 'filter a)
      remove   (list 'remove a)
      take     (list 'take a)
      drop     (list 'drop a)
      dedupe   '(dedupe)
      repeat   (list 'repeat a)
      sum      (list 'sum a)
      tag-divide (list 'tag a :divide)
      tag-virion (list 'tag a :virion)
      part     (list 'part a)
      receptor (list 'receptor a)
      coat     (list 'coat a)
      signature (list 'signature a b c)
      fidelity (list 'fidelity a)
      integrase '(integrase)
      nil)))

(defn instruction-form
  "A CPU instruction as data: (ld energy), (cmpi 22), (rnd)."
  [{:keys [op args]}]
  (apply list op args))

(defn translate-xf
  "A transducer from instructions to proteins: genes from start to stop.
  A gene with a `(timer period jitter)` in it comes out as one protein,
  `(timed period jitter protein ...)`: its proteins only work part of the
  time (see `window`)."
  []
  (fn [rf]
    (let [orf?    (volatile! false)
          program (volatile! [])
          gene    (volatile! [])
          timer   (volatile! nil)
          last-p  (volatile! nil)
          flush   (fn [acc]
                    (let [p @program
                          g (cond-> @gene (seq p) (conj (apply list 'program p)))
                          t @timer]
                      (vreset! program [])
                      (vreset! gene [])
                      (vreset! timer nil)
                      (cond
                        (empty? g) acc
                        t (rf acc (apply list 'timed (first t) (second t) g))
                        :else (reduce (fn [acc p] (let [acc (rf acc p)] (if (reduced? acc) (reduced acc) acc)))
                                      acc g))))]
      (fn
        ([] (rf))
        ([acc] (rf (unreduced (if @orf? (flush acc) acc))))
        ([acc {:keys [op short? args] :as ins}]
         (cond
           short? acc
           (not @orf?) (do (when (= 'start op) (vreset! orf? true)) acc)
           (= 'stop op) (do (vreset! orf? false) (flush acc))
           (= 'halt op) (reduced (flush acc))
           (= 'timer op) (do (vreset! timer (vec (:args ins))) acc)
           (= 'echo op) (do (when-let [p @last-p] (vswap! gene conj p)) acc)
           (cpu-ops op) (do (vswap! program conj (instruction-form ins)) acc)
           :else (do (when-let [p (protein-form ins)]
                       (vreset! last-p p)
                       (vswap! gene conj p))
                     acc)))))))

(defn window
  "When a timed gene works: every `period` x 16 ticks (at least 32), for a
  sixth of that (at least 10 ticks), starting at an offset of up to
  `jitter` x 16 ticks that each organism takes from its `phase`. With no
  jitter a whole lineage keeps time together. -> true while it's on."
  [period jitter phase tick]
  (let [P   (max 32 (* 16 (long period)))
        on  (max 10 (quot P 6))
        off (mod (long phase) (max 1 (* 16 (long jitter))))]
    (< (mod (+ (long tick) off) P) on)))

(def default-budget
  "Bytes (expanded) the ribosome reads before it gives up."
  1024)

(defn- metered [left]
  (fn [rf]
    (fn
      ([] (rf))
      ([acc] (rf acc))
      ([acc x] (if (neg? (vswap! left dec)) (reduced acc) (rf acc x))))))

(defn translate
  "Read `bytes` into proteins. -> {:proteins [...] :steps n :spent? bool}"
  ([bytes] (translate bytes {}))
  ([bytes {:keys [macros budget] :or {macros default-macros budget default-budget}}]
   (let [left (volatile! budget)
         xf   (comp (metered left) (decode-xf macros) (expand-xf macros)
                    (map (fn [ins] (vswap! left - (if (:from ins) (count (:bytes ins)) 0)) ins))
                    (translate-xf))
         ps   (into [] xf bytes)]
     {:proteins ps :steps (- budget (max 0 @left)) :spent? (neg? @left)})))

(defn proteins
  ([bytes] (:proteins (translate bytes)))
  ([bytes macros] (:proteins (translate bytes {:macros macros}))))

(defn traits
  "What the proteins add up to: the enzymes (in order), the programs, and
  the structural proteins sorted out."
  [proteins]
  (reduce (fn [t p]
            (let [op (when (seq? p) (first p))]
              (case op
                program   (update t :programs conj (vec (rest p)))
                part      (update t :parts conj (second p))
                receptor  (update t :receptors conj (second p))
                coat      (update t :coats conj (second p))
                signature (update t :signatures conj (vec (rest p)))
                fidelity  (assoc t :fidelity (second p))
                integrase (assoc t :integrase? true)
                timed     (update t :timed conj {:period (nth p 1) :jitter (nth p 2) :proteins (vec (drop 3 p))})
                (update t :enzymes conj p))))
          {:enzymes [] :programs [] :parts [] :receptors #{} :coats #{} :signatures []
           :fidelity nil :integrase? false :timed []}
          proteins))

;; ---------------------------------------------------------------------------
;; Genes on the raw bytes

(defn orfs
  "Where the genes are in `bytes`, before macros: [[from to] ...], from the
  start byte to just past the stop (or the end)."
  ([bytes] (orfs bytes default-macros))
  ([bytes macros]
   (loop [[ins & more] (decode bytes macros) open nil acc []]
     (cond
       (nil? ins) (cond-> acc open (conj [open (count bytes)]))
       (and (nil? open) (= 'start (:op ins))) (recur more (:at ins) acc)
       (and open (= 'stop (:op ins))) (recur more nil (conj acc [open (+ (:at ins) (count (:bytes ins)))]))
       :else (recur more open acc)))))

(defn boundaries
  "Places between genes, where a virus can write itself in without
  breaking one."
  ([bytes] (boundaries bytes default-macros))
  ([bytes macros]
   (if (every? int? bytes)
     (vec (sort (into #{0 (count bytes)} (mapcat identity) (orfs bytes macros))))
     ;; Genes from before bytes: anywhere between two of them.
     (vec (range (inc (count bytes)))))))

(defn read-limit
  "How far into `bytes` the ribosome reads: the place of the first halt
  inside a gene (it jams there, and nothing after it is made), or the
  end. A virus written in past it would never be read."
  ([bytes] (read-limit bytes default-macros))
  ([bytes macros]
   (if-not (every? int? bytes)
     (count bytes)
     (loop [[ins & more] (decode bytes macros) open? false]
       (cond
         (nil? ins) (count bytes)
         (and (not open?) (= 'start (:op ins))) (recur more true)
         (and open? (= 'stop (:op ins))) (recur more false)
         (and open? (= 'halt (:op ins))) (:at ins)
         :else (recur more open?))))))

;; ---------------------------------------------------------------------------
;; The assembler

(declare assemble-item)

(defn- op-byte
  "The plain byte for an opcode: the first byte of its first slot (in
  the code in force)."
  [op]
  (or (if *code* (first (filter #(= op (op-of %)) (range 256))) (index-of opcode op))
      (throw (ex-info (str "no opcode " op) {:op op}))))

(defn- ins [op & args]
  (into [(op-byte op)] (map write-operand (operands op) args)))

(defn- assemble-num-fn [f]
  (cond
    (= 'inc f) (ins 'map-inc)
    (= 'dec f) (ins 'map-dec)
    (and (seq? f) (number? (second f)))
    (let [[o n] f]
      (case o
        + (cond (pos? n) (ins 'map-add n) (neg? n) (ins 'map-sub (- n)) :else [])
        - (cond (pos? n) (ins 'map-sub n) (neg? n) (ins 'map-add (- n)) :else [])
        * (if (= 1 n) [] (ins 'map-mul n))
        mod (ins 'map-mod n)
        quot (if (= 1 n) [] (ins 'map-quot n))
        (throw (ex-info (str "can't assemble (map " (pr-str f) ")") {:form f}))))
    :else (throw (ex-info (str "can't assemble (map " (pr-str f) ")") {:form f}))))

(defn- assemble-form [macros form]
  (let [[op a b c] form
        bad #(throw (ex-info (str "can't assemble " (pr-str form)) {:form form}))]
    (case op
      map       (assemble-num-fn a)
      filter    (ins 'filter a)
      remove    (ins 'remove a)
      take      (ins 'take a)
      drop      (ins 'drop a)
      dedupe    (ins 'dedupe)
      repeat    (ins 'repeat a)
      sum       (ins 'sum a)
      tag       (case b :divide (ins 'tag-divide a) :virion (ins 'tag-virion a) (bad))
      (part receptor coat fidelity) (ins op a)
      signature (ins 'signature a b c)
      integrase (ins 'integrase)
      timer     (ins 'timer a b)
      timed     (assemble-item macros (list* 'gene (list 'timer a b) (drop 3 form)))
      skip      (ins 'skip (or a 0))
      (ld st add sub ldi addi subi cmpi blt bge beq jmp mark seek) (ins op a)
      (rnd end nop start stop halt echo) (ins op)
      gene      (vec (concat (ins 'start) (mapcat #(assemble-item macros %) (rest form)) (ins 'stop)))
      program   (vec (mapcat #(assemble-item macros %) (rest form)))
      bytes     (mapv #(bit-and (long %) 255) (rest form))
      macro     (if-let [id (if (number? a) a (macro-name->id macros a))]
                  (into [(+ macro-base id)] (map #(bit-and (long %) 255) (drop 2 form)))
                  (throw (ex-info (str "no macro " (pr-str a)) {:form form})))
      (bad))))

(defn- assemble-item [macros x]
  (cond
    (int? x)    (if (<= 0 x 255) [x] (throw (ex-info (str "a byte is 0 to 255, not " x) {:item x})))
    (symbol? x) (assemble-form macros (list x))
    (vector? x) (vec (mapcat #(assemble-item macros %) x))
    (seq? x)    (assemble-form macros x)
    :else (throw (ex-info (str "can't assemble " (pr-str x)) {:item x}))))

(defn assemble
  "Bytes from assembly: a vector of
    start stop nop halt echo        control (bare symbols)
    (map (+ 6)) (tag even? :divide) enzymes, as in gensymbiosis.life.genes
    (receptor 3) (coat 3) (part :wheel) (signature 1 2 3) (fidelity 5) (integrase)
    (ld energy) (cmpi 22) (blt 2) (st divide) (rnd) (end)   CPU instructions
    (gene ...)                      start, what's inside, stop
    (macro reproduce 22)            a macro opcode and the bytes for its holes
    (bytes 1 2 3), 7, [...]         raw bytes, and nested vectors spliced in
  Numbers are clamped to what the byte code can say. Throws ex-info on
  anything it can't read."
  ([asm] (assemble asm default-macros))
  ([asm macros] (vec (assemble-item macros (vec asm)))))

(defn encode-proteins
  "Bytes that translate back into these proteins (or the nearest the byte
  code can say): each run of enzymes and structural proteins in one gene,
  each program in a gene of its own. For genomes from before bytes."
  [proteins]
  (let [timed? #(and (seq? %) (= 'timed (first %)))
        runs (partition-by #(cond (timed? %) (gensym) (and (seq? %) (= 'program (first %))) :program :else :run) proteins)]
    (vec (mapcat (fn [run]
                   (cond
                     (timed? (first run))
                     (let [[_ a b & inner] (first run)]
                       (assemble [(list* 'gene (list 'timer a b) inner)]))
                     (and (seq? (first run)) (= 'program (ffirst run)))
                     (mapcat #(assemble (list (cons 'gene (rest %)))) run)
                     :else (assemble [(cons 'gene (filter seq? run))])))
                 runs))))

;; ---------------------------------------------------------------------------
;; The disassembler

(defn- hex2 [b]
  (let [s #?(:clj (Integer/toHexString b) :cljs (.toString b 16))]
    (if (< b 16) (str "0" s) s)))

(defn hex
  "Bytes as hex, two digits each, spaced."
  [bytes]
  (str/join " " (map hex2 bytes)))

(defn parse-hex
  "Bytes from hex text (spaces optional), or nil if it isn't hex."
  [s]
  (let [s (str/replace (str s) #"[\s,]" "")]
    (when (and (seq s) (even? (count s)) (re-matches #"[0-9a-fA-F]+" s))
      (mapv #(#?(:clj Integer/parseInt :cljs js/parseInt) (apply str %) 16) (partition 2 s)))))

(defn asm-form
  "An instruction as the assembler would write it."
  [{:keys [op args bytes name] :as i}]
  (cond
    (= 'macro op) (apply list 'macro (or name (:id i)) args)
    (control-ops op) (case op skip (list 'skip (first args)) timer (apply list 'timer args) op)
    (cpu-ops op) (instruction-form i)
    :else (or (protein-form i) op)))

(defn disassemble
  "A listing of `bytes`: one row per instruction, before macros, with
  where it is, its bytes, its assembly and whether it's inside a gene
  (:gene, counting from 1). Cut-short instructions come back as raw
  bytes."
  ([bytes] (disassemble bytes default-macros))
  ([bytes macros]
   (loop [[i & more] (decode bytes macros) gene 0 open? false acc []]
     (if (nil? i)
       acc
       (let [starts? (and (not open?) (= 'start (:op i)))
             gene    (if starts? (inc gene) gene)
             inside? (or open? starts?)
             row     {:at (:at i) :hex (hex (:bytes i))
                      :asm (if (:short? i) (apply list 'bytes (:bytes i)) (asm-form i))
                      :gene (when inside? gene)}]
         (recur more gene (and inside? (not= 'stop (:op i))) (conj acc row)))))))

(defn disassemble-asm
  "Assembly for `bytes`: assembling it gives bytes that translate the same."
  ([bytes] (disassemble-asm bytes default-macros))
  ([bytes macros] (mapv :asm (disassemble bytes macros))))

(defn listing
  "The disassembly as text, one line per instruction:
    0004  28 05     (map (+ 6))
  \".\" marks bytes outside a gene, which make nothing; \"+\" marks a
  macro outside a gene, which makes a gene of its own."
  ([bytes] (listing bytes default-macros))
  ([bytes macros]
   (str/join "\n"
             (for [{:keys [at hex asm gene]} (disassemble bytes macros)]
               (let [a (str "000" #?(:clj (Integer/toHexString at) :cljs (.toString at 16)))]
                 (str (subs a (- (count a) 4)) "  " hex (apply str (repeat (max 1 (- 12 (count hex))) " "))
                      (cond gene "  " (and (seq? asm) (= 'macro (first asm))) "+ " :else ". ")
                      (pr-str asm)))))))

;; ---------------------------------------------------------------------------
;; Mutation and recombination

(defn- rand-range [lo hi] (+ lo (rand-int (inc (- hi lo)))))

(defn- cap [n g] (vec (take n g)))

(defn flip-bit [g]
  (if (empty? g) [(rand-int 256)]
      (update (vec g) (rand-int (count g)) #(bit-xor % (bit-shift-left 1 (rand-int 8))))))

(defn substitute [g]
  (if (empty? g) [(rand-int 256)]
      (assoc (vec g) (rand-int (count g)) (rand-int 256))))

(defn insert-bytes [g]
  (let [g (vec g) i (rand-int (inc (count g)))]
    (vec (concat (subvec g 0 i) (repeatedly (rand-range 1 3) #(rand-int 256)) (subvec g i)))))

(defn delete-bytes [g]
  (let [g (vec g) n (count g)]
    (if (<= n 4) g
        (let [k (rand-range 1 (min 12 (- n 4))) i (rand-int (- n k))]
          (into (subvec g 0 i) (subvec g (+ i k)))))))

(defn duplicate [g]
  (let [g (vec g) n (count g)]
    (if (< n 2) g
        (let [k (rand-range 2 (min 12 n)) i (rand-int (inc (- n k)))]
          (vec (concat (subvec g 0 (+ i k)) (subvec g i (+ i k)) (subvec g (+ i k))))))))

(defn invert [g]
  (let [g (vec g) n (count g)]
    (if (< n 2) g
        (let [k (rand-range 2 (min 12 n)) i (rand-int (inc (- n k)))]
          (vec (concat (subvec g 0 i) (reverse (subvec g i (+ i k))) (subvec g (+ i k))))))))

(def mutations
  "What can happen to the bytes as they're copied, and how often (out of
  the total): mostly bit flips."
  [[flip-bit 6] [substitute 2] [insert-bytes 1] [delete-bytes 1] [duplicate 1] [invert 1]])

(defn mutate
  "Copy a genome with, on average, `rate` changes, at most `max-len` bytes."
  ([g] (mutate g 1.0))
  ([g rate] (mutate g rate max-bytes))
  ([g rate max-len]
   (let [total (reduce + (map second mutations))
         pick  (fn [] (loop [r (rand total) [[f w] & more] mutations]
                        (if (or (< r w) (empty? more)) f (recur (- r w) more))))]
     (loop [g (vec g) left rate]
       (if (and (pos? left) (< (rand) (min 1 left)))
         (recur ((pick) g) (dec left))
         (cap max-len g))))))

(def seed-k 4)

(defn- kmers [k g]
  (let [g (vec g)]
    (for [i (range (inc (- (count g) k)))] [(subvec g i (+ i k)) i])))

(defn crossover
  "Homologous recombination: find a run of `seed-k` bytes the two share,
  and join the start of `a` to the end of `b` there. Genomes with nothing
  in common don't cross: you get `a` back."
  [a b]
  (let [a (vec a) b (vec b)
        in-b (reduce (fn [m [s j]] (update m s (fnil conj []) j)) {} (kmers seed-k b))
        hits (for [[s i] (kmers seed-k a) j (get in-b s)] [i j])]
    (if-let [hits (seq hits)]
      (let [[i j] (rand-nth (vec hits))]
        (cap max-bytes (concat (subvec a 0 i) (subvec b j))))
      a)))

(defn similarity
  "How alike two genomes are: shared runs of three bytes over all of them
  (0 to 1)."
  [a b]
  (let [ka (set (map first (kmers 3 a))) kb (set (map first (kmers 3 b)))
        all (count (into ka kb))]
    (if (zero? all) (if (= (vec a) (vec b)) 1 0) (/ (count (filter ka kb)) all))))

(defn edit-distance
  "Levenshtein distance between two byte strings."
  [a b]
  (let [a (vec a) b (vec b)]
    (peek (reduce (fn [prev x]
                    (reduce (fn [row [j y]]
                              (conj row (min (inc (peek row)) (inc (nth prev (inc j)))
                                             (+ (nth prev j) (if (= x y) 0 1)))))
                            [(inc (first prev))]
                            (map-indexed vector b)))
                  (vec (range (inc (count b))))
                  a))))

(defn find-segment
  "Where `segment` starts in `g`, or nil."
  [g segment]
  (let [g (vec g) s (vec segment) n (count s)]
    (when (pos? n)
      (first (for [i (range (inc (- (count g) n))) :when (= s (subvec g i (+ i n)))] i)))))

(defn contains-run? [g run] (some? (find-segment g run)))

(defn splice
  "Write `segment` into `g` at `at` (clamped), at most `max-bytes` in all."
  [g segment at]
  (let [g (vec g) at (max 0 (min (count g) at))]
    (cap max-bytes (concat (subvec g 0 at) segment (subvec g at)))))

(defn excise
  "`g` without the first copy of `segment` (unchanged if it isn't there)."
  [g segment]
  (if-let [i (find-segment g segment)]
    (let [g (vec g)] (into (subvec g 0 i) (subvec g (+ i (count segment)))))
    (vec g)))

;; ---------------------------------------------------------------------------
;; Reading genomes from anywhere

(defn byte-genome? [g] (and (vector? g) (seq g) (every? #(and (int? %) (<= 0 % 255)) g)))

(defn as-bytes
  "A genome as bytes, from bytes, hex text, assembly (with start or gene in
  it) or a vector of proteins from before bytes (gensymbiosis.life.genes
  forms, which are wrapped into genes). -> bytes, or {:error ...}"
  ([g] (as-bytes g default-macros))
  ([g macros]
   (try
     (let [g (if (string? g)
               (or (parse-hex g)
                   (#?(:clj clojure.edn/read-string :cljs cljs.reader/read-string) g))
               g)]
       (cond
         (byte-genome? g) g
         (not (sequential? g)) {:error "a genome is bytes, hex, or a vector of assembly or proteins"}
         (empty? g) {:error "a genome needs at least one byte"}
         (some #(or (#{'start 'gene} %) (and (seq? %) (#{'gene 'macro} (first %)))
                    (int? %) (vector? %))
               g)
         (assemble (vec g) macros)
         :else (encode-proteins (vec g))))
     (catch #?(:clj Exception :cljs :default) e
       {:error (str "not a genome: " (ex-message e))}))))

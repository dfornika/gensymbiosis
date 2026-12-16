(ns gensymbiosis.life.dna-test
  "Byte genomes: the opcode table, the ribosome, macros, the assembler and
  disassembler, mutation and recombination."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.cpu :as cpu]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.life.schema :as schema]))

(defn- rand-genome [n] (vec (repeatedly n #(rand-int 256))))

(deftest the-opcode-table
  (is (= 256 (count dna/opcode)))
  (is (<= 40 (count (disj (set dna/opcode) 'macro)) 60) "about fifty opcodes")
  (testing "bytes that differ only in the two low bits mean the same"
    (is (every? (fn [b] (= (dna/opcode b) (dna/opcode (bit-xor b 1)) (dna/opcode (bit-xor b 2))))
                (range dna/macro-base))))
  (testing "most single bit flips are silent or stay in the family"
    (let [flips (for [b (range 256) k (range 8)] [b (bit-xor b (bit-shift-left 1 k))])
          share (fn [f] (/ (count (filter f flips)) (count flips)))]
      (is (< 0.25 (share (fn [[a b]] (= (dna/opcode a) (dna/opcode b))))))
      (is (<= 0.6 (share (fn [[a b]] (or (= (dna/opcode a) (dna/opcode b))
                                         (= (bit-shift-right a 5) (bit-shift-right b 5)))))))))
  (testing "every opcode can be written"
    (is (every? #(some #{%} dna/opcode)
                (concat dna/enzyme-ops dna/structural-ops dna/cpu-ops dna/control-ops)))))

(deftest the-ribosome
  (let [g (dna/assemble '[(gene (map (+ 6)) (filter (> 3)) (tag (> 12) :divide))
                          7 7 7
                          (gene (receptor 3) (part :wheel) (signature 1 2 3)
                                (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide))])]
    (testing "start to stop makes proteins; bytes between genes make nothing"
      (is (= '[(map (+ 6)) (filter (> 3)) (tag (> 12) :divide)
               (receptor 3) (part :wheel) (signature 1 2 3)
               (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide))]
             (dna/proteins g))))
    (testing "the enzymes are the gene vocabulary, and run"
      (let [t (dna/traits (dna/proteins g))]
        (is (every? (complement genes/dud?) (:enzymes t)))
        (is (= [15 :divide 7] (:out (genes/express (:enzymes t) [9 1]))))
        (is (= #{3} (:receptors t)))
        (is (= [[1 2 3]] (:signatures t)))))
    (testing "a deletion shifts the frame and garbles the rest of the gene"
      (let [broken (into (subvec g 0 2) (subvec g 3))]
        (is (not= (take 3 (dna/proteins g)) (take 3 (dna/proteins broken))))))
    (testing "a lost stop runs one gene on into the next"
      (let [stop (dna/find-segment g [12])
            fused (assoc g stop 0)]
        (is (= (count (dna/orfs g)) (inc (count (dna/orfs fused)))))))
    (testing "halt jams the ribosome"
      (is (= '[(map inc)] (dna/proteins (dna/assemble '[(gene (map inc) halt (map dec))])))))
    (testing "echo makes the last protein again; skip eats a byte"
      (is (= '[(map inc) (map inc)] (dna/proteins (dna/assemble '[(gene (map inc) echo)]))))
      (is (= '[(map dec)] (dna/proteins (dna/assemble '[(gene (skip 32) (map dec))])))))
    (testing "a budget"
      (let [r (dna/translate (vec (apply concat (repeat 200 (dna/assemble '[(gene (map inc))])))) {:budget 50})]
        (is (:spent? r))
        (is (< (count (:proteins r)) 20))))
    (testing "random bytes are safe to read"
      (dotimes [_ 200]
        (let [ps (dna/proteins (rand-genome 64))
              t  (dna/traits ps)]
          (is (every? (complement genes/dud?) (:enzymes t)))
          (is (map? (cpu/run (:programs t) {}))))))))

(deftest macros
  (testing "a macro opcode expands into its bytes, holes filled from what follows"
    (is (= '[(program (ld energy) (cmpi 30) (blt 2) (ldi 1) (st divide))]
           (dna/proteins (dna/assemble '[(macro reproduce 30)]))))
    (is (= '[(map (+ 6)) (filter (> 4))] (dna/proteins (dna/assemble '[(macro forage 5)])))))
  (testing "the table is the world's to grow"
    (let [m (assoc dna/default-macros 2 {:name 'g__123 :bytes [4 32 32 12]})]
      (is (= '[(map inc) (map inc)] (dna/proteins (dna/assemble '[(macro g__123)] m) m)))
      (is (= [] (dna/proteins [(+ dna/macro-base 2)])) "unknown macros make nothing")))
  (testing "the default macros' bytes read back as written"
    (is (= '[start (ld energy) (cmpi 0) (blt 2) (ldi 1) (st divide) stop]
           (dna/disassemble-asm (mapv #(if (= :_ %) 0 %) (get-in dna/default-macros [0 :bytes])))))))

(deftest assembler-and-disassembler
  (testing "assembling, disassembling and assembling again"
    (doseq [g (concat (vals modules/host-genomes) (vals modules/virus-genomes))]
      (is (= g (dna/assemble (dna/disassemble-asm g))))))
  (testing "any bytes disassemble into assembly that reads the same"
    (dotimes [_ 100]
      (let [g (rand-genome 48)]
        (is (= (dna/proteins g) (dna/proteins (dna/assemble (dna/disassemble-asm g))))))))
  (testing "a listing"
    (is (re-find #"0000  04 +start" (dna/listing (:worm modules/virus-genomes)))))
  (testing "genomes from anywhere"
    (is (= [4 32 12] (dna/as-bytes "04 20 0c")))
    (is (= [4 32 12] (dna/as-bytes "[start (map inc) stop]")))
    (is (= '[(map (+ 5)) (tag (> 12) :divide)]
           (dna/proteins (dna/as-bytes '[(map (+ 5)) (tag (> 12) :divide)])))
        "enzymes from before bytes are wrapped into a gene")
    (is (:error (dna/as-bytes "[(eval 1)]")))
    (is (:error (dna/as-bytes "nonsense ((")))
    (is (schema/genome? (dna/as-bytes "04 20 0c")))))

(deftest mutation-and-recombination
  (let [g (:tinker modules/host-genomes)]
    (testing "mutants are bytes, and some change nothing"
      (let [ms (repeatedly 300 #(dna/flip-bit g))]
        (is (every? dna/byte-genome? ms))
        (is (some #(= (dna/proteins g) (dna/proteins %)) ms) "silent")
        (is (some #(not= (dna/proteins g) (dna/proteins %)) ms))))
    (testing "every kind of change"
      (doseq [[f] dna/mutations]
        (is (every? dna/byte-genome? (repeatedly 50 #(f g))))))
    (testing "genomes stay within bounds"
      (is (every? #(<= 1 (count %) dna/max-bytes) (take 50 (iterate #(dna/mutate % 5) g)))))
    (testing "recombination needs shared sequence"
      (let [a (:tinker modules/host-genomes) b (:drifter modules/host-genomes)]
        (is (every? dna/byte-genome? (repeatedly 50 #(dna/crossover a b))))
        (is (= [1 1 1 1 1] (dna/crossover [1 1 1 1 1] [2 2 2 2 2])) "nothing in common, no cross")))
    (testing "distances"
      (is (= 1 (dna/similarity g g)))
      (is (< (dna/similarity g (:worm modules/virus-genomes)) 0.5))
      (is (= 1 (dna/edit-distance [1 2 3] [1 3]))))))

(deftest the-cpu
  (let [prog (fn [asm] (first (:programs (dna/traits (dna/proteins (dna/assemble [(cons 'gene asm)]))))))
        run  (fn [asm mem] (:mem (cpu/run [(prog asm)] mem)))]
    (testing "branches"
      (is (= 1 (get (run '[(ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide)] '{energy 30}) 'divide)))
      (is (nil? (get (run '[(ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide)] '{energy 10}) 'divide))))
    (testing "sensors can't be written; memory keeps"
      (is (= 5 (get (run '[(ldi 99) (st energy)] '{energy 5}) 'energy)))
      (is (= 3 (get (run '[(ld m0) (addi 1) (st m0)] '{m0 2}) 'm0))))
    (testing "arithmetic wraps at a byte"
      (is (= 1 (get (run '[(ldi 255) (addi 2) (st m1)] {}) 'm1))))
    (testing "loops stop at the budget"
      (let [r (cpu/run [(prog '[(ld m0) (addi 1) (st m0) (jmp -4)])] {} 40)]
        (is (:spent? r))
        (is (= 40 (:steps r)))))))

(deftest timed-genes
  (let [g (dna/assemble '[(gene (map inc)) (gene (timer 8 2) (tag pos? :virion) (program (ldi 1) (st shed)))])
        ps (dna/proteins g)]
    (is (= '[(map inc) (timed 8 2 (tag pos? :virion) (program (ldi 1) (st shed)))] ps))
    (is (= [{:period 8 :jitter 2 :proteins '[(tag pos? :virion) (program (ldi 1) (st shed))]}]
           (:timed (dna/traits ps))))
    (is (= '[(map inc)] (:enzymes (dna/traits ps))) "a timed gene's proteins aren't on all the time")
    (is (= ps (dna/proteins (dna/encode-proteins ps))) "and they round-trip")
    (testing "the window: a sixth of every period x 16 ticks, shifted by the phase"
      (let [on (filter #(dna/window 8 0 0 %) (range 128))]
        (is (= 21 (count on)))
        (is (= 0 (first on))))
      (is (not= (filter #(dna/window 8 2 0 %) (range 128)) (filter #(dna/window 8 2 7 %) (range 128)))))))

(deftest variant-codes-read-some-bytes-their-own-way
  (let [ochre (dna/reassignments 1)
        g     (dna/assemble '[start (coat 3) (receptor 2) stop])
        t     (dna/recoding {} ochre)]
    (is (= '[(coat 3) (receptor 2)] (dna/proteins g)))
    (is (= '[(receptor 3) (receptor 2)] (binding [dna/*code* ochre] (dna/proteins g)))
        "under ochre, the standard coat byte reads as a receptor")
    (is (= '[(coat 3) (receptor 2)] (binding [dna/*code* ochre] (dna/proteins (dna/recode t g))))
        "recoded, it reads as before")
    (is (= (range 256) (dna/recoding ochre ochre)) "the same code changes nothing")
    (is (= 'map-dec (dna/op-of (dna/reassignments 2) 32)) "the mirror code swaps map-inc and map-dec")))

(ns gensymbiosis.life.lab-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.cpu :as cpu]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.life.modules :as modules]))

(def tinker (:tinker modules/host-genomes))

(deftest annotation-finds-the-genes
  (let [fs (lab/annotate tinker)]
    (is (seq fs))
    (is (every? #(< (:from %) (:to %)) fs))
    (is (some #(re-find #"reproduction" (:function %)) fs))
    (is (some #(re-find #"movement|body|receptor" (:function %)) fs))))

(deftest the-genome-map
  (let [bytes (dna/assemble '[nop start (coat 3) stop nop (macro reproduce 12) start (integrase) (map (+ 2)) stop (ldi 5)])
        {:keys [length rows genes]} (lab/genome-map bytes)]
    (is (= (count bytes) length))
    (testing "every byte is in exactly one instruction, in order"
      (is (= (range length) (mapcat #(range (:at %) (+ (:at %) (:n %))) rows))))
    (testing "starts and stops are marked"
      (is (= [:start :stop :start :stop] (keep :mark rows))))
    (testing "genes get a class, and their own rows"
      (is (= [:entry :reproduction :viral] (map :class genes)))
      (is (= '[start (coat 3) stop] (map :asm (:rows (first genes)))))
      (is (every? #(zero? (:dream-words %)) genes))))
  (testing "a gene's class goes by the first kind that fits"
    (is (= :dream (lab/gene-class {:macro 'dream28222 :function "digestion"})))
    (is (= :timer (lab/gene-class {:function "timed reproduction"})))
    (is (= :viral (lab/gene-class {:function "coat, virion production"})))
    (is (= :behaviour (lab/gene-class {:function "movement"})))
    (is (= :other (lab/gene-class {:function ""})))
    (is (every? (set (map first lab/gene-classes))
                (map lab/gene-class [{:function "body"} {:function "antivirus signature"} {:function "digestion"}])))))

(deftest coats-meet-receptors
  (is (= 0 (lab/bits-off 5 5)))
  (is (= 1 (lab/bits-off 5 4)))
  (is (= 4 (lab/bits-off 0 15)))
  (is (= 0 (lab/bits-off 21 5)) "only the low four bits are the site")
  (is (lab/binds? #{5} #{4} 1))
  (is (not (lab/binds? #{5} #{4} 0)))
  (is (lab/binds? #{} #{} 1) "no coat gets into a host with no receptors")
  (is (not (lab/binds? #{} #{3} 1)))
  (is (not (lab/binds? #{3} #{} 4)))
  (is (= {:coat 5 :receptor 4 :off 1} (lab/best-pair #{5 0} #{4 10})))
  (testing "the report groups the other side by its sites"
    (let [hosts [{:receptors #{4}} {:receptors #{4}} {:receptors #{10}} {:receptors #{}}]
          r (lab/binding-report :virus {:coats #{5}} hosts 1)]
      (is (= 2 (:fits r)))
      (is (= 4 (:of r)))
      (is (= [[4] 2 true] ((juxt :sites :count :fits?) (first (:rows r)))))
      (is (= #{[] [4] [10]} (set (map :sites (:rows r)))))))
  (testing "and the world agrees on every pair"
    (doseq [c (range 16) r (range 16) bits [0 1 2]]
      (is (= (lab/binds? #{c} #{r} bits) (<= (Integer/bitCount (bit-xor c r)) bits))))))

(deftest sketches-tell-near-from-far
  (let [s  (lab/sketch tinker)
        m  (lab/sketch (update (vec tinker) 10 bit-xor 1))
        far (lab/sketch (:worm modules/virus-genomes))]
    (is (= 0.0 (lab/distance s s)))
    (is (< (lab/distance s m) (lab/distance s far)))
    (is (<= 0.0 (lab/distance s far) 1.0))))

(deftest alignment-lines-up-a-genome-with-itself
  (let [al (lab/align tinker tinker)]
    (is (= (* 3 (count tinker)) (:score al)))
    (is (= 1.0 (:identity al)))
    (is (= [0 (count tinker)] (:a al))))
  (testing "a synonym scores almost as well as the same byte"
    (let [b (first (filter #(and (not= % 16) (= (dna/opcode %) (dna/opcode 16))) (range 256)))]
      (when b (is (= 2 (lab/score 16 b))))))
  (testing "the text has three lines"
    (is (= 3 (count (clojure.string/split-lines
                     (lab/alignment-text tinker tinker (lab/align tinker tinker))))))))

(deftest search-ranks-the-closest-first
  (let [db (concat [{:id "same" :genome tinker}
                    {:id "mutant" :genome (-> (vec tinker) (update 10 bit-xor 1) (update 20 bit-xor 1))}]
                   (for [[k g] modules/host-genomes :when (not= k :tinker)] {:id (name k) :genome g}))
        hits (lab/search tinker db)]
    (is (= "same" (:id (first hits))))
    (is (some #(= "mutant" (:id %)) hits))
    (is (apply >= (map :score hits)))))

(deftest parasites-cant-copy-themselves
  (let [mods gensymbiosis.life.modules/virus-genomes
        macros (merge dna/default-macros (gensymbiosis.life.modules/virus-macros :phage))]
    (is (lab/replicator? (dna/proteins (:worm mods))))
    (is (lab/replicator? (dna/proteins (:rootkit mods))))
    (is (lab/replicator? (dna/proteins (:phage mods) macros)) "the phage's macro makes virions")
    (is (not (lab/replicator? (dna/proteins (:satellite mods)))) "the satellite is only a coat")))

(deftest family-trees
  (let [pts  [0 1 10 11 30]
        t    (lab/upgma 5 (fn [i j] (Math/abs (- (pts i) (pts j)))))
        lay  (lab/tree-layout t)
        side #(set (keep :leaf (tree-seq :kids :kids %)))]
    (is (= 5 (:size t)))
    (is (= #{#{0 1 2 3} #{4}} (set (map side (:kids t)))) "the odd one out joins last")
    (is (= 5 (count (:leaves lay))))
    (is (= #{0 1 2 3 4} (set (map first (:leaves lay)))))
    (is (every? (fn [[h1 _ h2 _]] (>= h1 h2)) (:lines lay)) "lines run from a join toward its leaves")
    (is (= {:leaf 0 :height 0.0 :size 1} (lab/upgma 1 (constantly 0))))
    (is (nil? (lab/upgma 0 (constantly 0))))))

(deftest the-classics-do-what-they-say
  (let [ms dna/default-macros
        imp (dna/proteins (:imp modules/classic-genomes) ms)
        dwarf (:dwarf modules/classic-genomes)
        gemini (dna/proteins (:gemini modules/classic-genomes) ms)]
    (is (some #{'(tag pos? :virion)} imp) "the imp sheds on every positive number")
    (is (some #{'(integrase)} gemini))
    (is (not (lab/replicator? gemini)) "the gemini never sheds by itself")
    (testing "the dwarf, landing after its host's divide program, stops it dividing"
      (let [host (dna/assemble [(modules/reproduce 22)])
            run  (fn [g] (get (:mem (cpu/run (:programs (dna/traits (dna/proteins g ms)))
                                            {'energy 200 'divide 0}))
                              'divide))]
        (is (= 1 (run host)))
        (is (= 0 (run (into host dwarf))))
        (is (= 1 (run (into (vec dwarf) host))) "landing first, it does nothing")))))

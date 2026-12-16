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
                    {:id "mutant" :genome (dna/mutate tinker 3)}]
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

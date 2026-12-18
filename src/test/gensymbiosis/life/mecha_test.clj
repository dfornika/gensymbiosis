(ns gensymbiosis.life.mecha-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.mecha :as mecha]
            [gensymbiosis.life.modules :as modules]))

(defn- parts-of [g] (:parts (dna/traits (dna/proteins g))))

(defn- mutate
  "`g` with byte `i` changed."
  [g i]
  (update (vec g) i #(mod (+ 37 %) 256)))

(deftest a-mecha-is-drawn-from-its-genome
  (let [g (modules/host-genomes :tinker)
        o {:genome g :hue 200 :faction "marsh" :state :S}
        m (mecha/of o)]
    (is (= [120 150] [(:w m) (:h m)]))
    (is (seq (:shapes m)))
    (is (every? #(or (string? (:d %)) (= 3 (count (:circle %)))) (:shapes m)) "every shape is a path or a circle")
    (is (every? #(re-matches #"#[0-9a-f]{6}" (:fill %)) (:shapes m)) "colours are plain hex, for any renderer")
    (testing "the same robot always looks the same"
      (is (= m (mecha/of o))))
    (testing "its state shows in its eyes, not its shape"
      (let [sick (mecha/of (assoc o :state :I))]
        (is (= (:plan m) (:plan sick)))
        (is (not= (:eye (:colours m)) (:eye (:colours sick))))))
    (testing "its faction shows in its trim"
      (is (not= (:trim (:colours m)) (:trim (:colours (mecha/of (assoc o :faction "dunes"))))))
      (is (= "#8cff5a" (:trim (:colours m)))))
    (testing "a genome that isn't bytes still gets a body"
      (is (seq (:shapes (mecha/of {:genome '[(map inc)] :hue 3})))))))

(deftest a-silhouette-never-repeats-a-point
  ;; A repeated point is a zero-length side: PixiJS gives it NaN corners,
  ;; which some phone GPUs draw as long lines to the world's corner.
  (let [same? (fn [[x1 y1] [x2 y2]] (and (< (abs (- x1 x2)) 1e-9) (< (abs (- y1 y2)) 1e-9)))]
    (doseq [kind [:tinker :forager :soldier]
            :let [g (modules/host-genomes kind)]
            :when g
            parts [[] [:antenna] [:wheel] [:legs] [:tread] [:antenna :dish :tank]]
            poly  (mecha/silhouette (mecha/plan g parts) 1)]
      (is (<= 3 (count poly)))
      (is (not-any? (fn [[a b]] (same? a b)) (partition 2 1 (conj poly (first poly))))
          (str kind " " parts)))))

(deftest parts-come-from-proteins
  (let [plan (fn [parts] (mecha/plan (modules/host-genomes :tinker) parts))]
    (is (:horns (plan [:antenna])) "antennae grow horns")
    (is (nil? (:horns (plan []))))
    (is (:dish (plan [:dish])))
    (is (:tanks (plan [:tank])))
    (is (:lights (plan [:panel])))
    (is (= :heavy (:arms (plan [:arm]))))
    (is (= :light (:arms (plan []))))
    (is (= :tread (:stance (plan [:tread :legs]))) "it stands on the first of tread, wheel or legs")
    (is (= :hover (:stance (plan []))))))

(deftest relatives-look-alike
  (let [g      (vec (modules/host-genomes :drifter))
        parts  (parts-of g)
        p      (mecha/plan g parts)
        region {0 #{:head :horns :dish :brow} 1 #{:torso :chest :vents :lights :tanks}
                2 #{:shoulders :pauldron :stripe} 3 #{:arms :stance :leg :knee :limb}}]
    (testing "a child with one byte changed differs in one region at most"
      (doseq [i (range 0 (count g) 7)]
        (let [q       (mecha/plan (mutate g i) parts)
              changed (set (filter #(not= (p %) (q %)) (keys p)))
              in      (quot (* 4 i) (count g))]
          (is (every? (region in) changed) (str "byte " i " changed " changed)))))
    (testing "an unrelated robot looks different"
      (is (not= p (mecha/plan (vec (modules/host-genomes :warden)) parts))))))

(deftest the-tactical-glyph
  (let [p     (mecha/plan (modules/host-genomes :drifter) [:antenna :legs])
        polys (mecha/silhouette p 30)]
    (is (= 5 (count polys)) "head, body, legs and two horns")
    (is (every? (fn [pts] (every? (fn [[x y]] (and (<= -18 x 18) (<= -16 y 16))) pts)) polys)
        "it fits in its size, centred")))

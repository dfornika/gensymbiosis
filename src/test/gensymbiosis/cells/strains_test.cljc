(ns gensymbiosis.cells.strains-test
  "How a storm in stages breeds (gensymbiosis.cells.strains), and the stages
  themselves (gensymbiosis.cells.storm)."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm]
            [gensymbiosis.cells.strains :as strains]))

(def cfg storm/cfg)

(defn- fly [cfg g secs input]
  (reduce (fn [g _] (storm/advance cfg g input)) g (range (Math/round (/ secs (:dt cfg))))))

(defn- coats [{:keys [world]}] (mapv #(aget ^doubles (:coat world) %) (range (sim/live-count world))))

(defn- to-stage-end
  "`g` flown through the last second of its stage by a pilot nothing can
  hurt."
  [g]
  (aset ^doubles (:clock (:world g)) 0 59.0)
  (let [cfg (assoc cfg :sting 0.0 :mire 0.0)]
    (loop [g g] (if (= :playing (:phase g)) (recur (storm/advance cfg g {})) g))))

(deftest a-bolt-works-best-on-its-own-colour
  (is (= 1.0 (strains/lets-in cfg 0.0 :amber) (strains/lets-in cfg 0.0 :blue)))
  (is (< 1.2 (strains/lets-in cfg 0.5 :amber)))
  (is (< 1.2 (strains/lets-in cfg -0.5 :blue)))
  (is (< (strains/lets-in cfg 0.4 :blue) (strains/lets-in cfg 0.2 :blue) 1.0))
  (is (= (:coat-least cfg) (strains/lets-in cfg 1.0 :blue) (strains/lets-in cfg -1.0 :amber))
      "but no bolt is useless"))

(deftest young-take-after-their-parents
  (let [{:keys [world strains]} (storm/in-stages cfg 5)
        grown (strains/breed! cfg world strains [[1 0.35]] (range (sim/live-count world)) {:stage 2 :at 60.0})
        young (strains/breeders world (constantly true))]
    (is (every? (fn [[_ c]] (<= -1.0 c 1.0)) young))
    (is (< 0.25 (strains/mean-coat young) 0.45))
    (is (every? (fn [[s c]] (<= (abs (- c (:coat (nth grown s)))) (:leap-most cfg))) young))
    (testing "and those that have changed enough are strains of their own"
      (let [new (drop (count strains) grown)]
        (is (<= 1 (count new) 2) "one each way at most from one wave")
        (is (every? #(= [1 2 60.0] ((juxt :parent :stage :at) %)) new))
        (is (= (range (count grown)) (map :id grown)))))))

(deftest the-tree-keeps-what-mattered-and-where-it-came-from
  (let [strains [{:id 0 :parent nil :at 0.0 :coat 0.0} {:id 1 :parent 0 :at 3.0 :coat 0.3}
                 {:id 2 :parent 1 :at 6.0 :coat 0.7} {:id 3 :parent 0 :at 6.0 :coat -0.3}]
        census  [{:at 0.0 :counts {0 100}} {:at 6.0 :counts {0 95 1 1 2 3 3 1}} {:at 9.0 :counts {0 40 2 60}}]
        t       (strains/tree strains census 0.1)]
    (is (= [0 1 2] (map :id t)) "the small one with no young is left out, the small ancestor isn't")
    (is (= [0 1 2] (map :depth t)))
    (is (= [9.0 6.0 9.0] (map :until t)))
    (is (= 0.6 (:peak (peek t))))))

(deftest coats-worn-are-counted-by-colour
  (is (= {:amber 2 :blue 1} (strains/worn cfg [[0 0.5] [0 0.2] [1 -0.4] [2 0.05]]))))

(deftest one-long-storm-has-no-coats
  (let [g (fly cfg (storm/start (storm/fresh cfg 3)) 12 {:fire? true :turn 1})]
    (is (every? zero? (coats g)))
    (is (nil? (:stage g)))
    (is (nil? (:strains g)))))

(deftest a-storm-in-stages-goes-on-from-what-was-left
  (let [g  (storm/start (storm/in-stages cfg 7))
        g1 (to-stage-end g)]
    (is (= [:between 1 2] [(:phase g1) (:stage g1) (count (set (:offer g1)))]))
    (is (= g1 (storm/next-stage cfg g1 :no-such-power)) "only what's offered can be taken")
    (let [left  (set (map first (strains/breeders (:world g1) (constantly true))))
          power (first (:offer g1))
          g2    (storm/next-stage cfg g1 power)]
      (is (= [:playing 2 [power]] ((juxt :phase :stage :taken) g2)))
      (is (zero? (storm/clock g2)))
      (is (= (:score g1) (:score g2)))
      (testing "its cells are the young of the ones that were left"
        (is (every? (fn [[s _]] (or (left s) (left (:parent (nth (:strains g2) s)))))
                    (strains/breeders (:world g2) (constantly true)))))
      (testing "and the third is the last"
        (let [g3 (to-stage-end g2)
              g3 (storm/next-stage cfg g3 (first (:offer g3)))
              g4 (to-stage-end g3)]
          (is (= [:over true 3] ((juxt :phase :won? :stage) g4)))
          (is (= [1 2 3] (map :stage (:record g4))))
          (is (apply <= (map :at (:census g4))))
          (is (= 180.0 (double (Math/round (double (:at (peek (:census g4))))))))
          (is (= 2 (count (set (:taken g4))))))))))

(deftest power-ups-change-the-game-they-are-taken-in
  (let [g {:stage 2 :taken []}]
    (doseq [[k _] storm/powers]
      (is (not= (storm/tuned cfg g) (storm/tuned cfg (assoc g :taken [k]))) (str k)))
    (is (= cfg (storm/tuned cfg {})) "and one long storm is as it was")))

(deftest bolts-go-by-the-kind-loaded
  (let [g (storm/start (storm/in-stages cfg 2))
        a (fly cfg g 0.1 {:fire? true})
        b (fly cfg a 0.3 {:fire? true :bolt :blue})]
    (is (= {:amber 1} (:shots a)))
    (is (= :blue (:loaded b)))
    (is (pos? (:blue (:shots b))))
    (is (= :blue (:loaded (fly cfg b 0.1 {}))) "and it stays loaded")))

(deftest a-storm-turns-into-the-colour-that-isnt-fired
  ;; the same storms, shot at with one bolt or the other by something that
  ;; hits everything alike: half its cells, soaked over and over
  (let [bred (fn [bolt seed]
               (let [{:keys [world strains]} (storm/in-stages cfg seed)
                     all    (strains/breeders world (constantly true))
                     lived  (filterv (fn [[_ c]] (< (strains/lets-in cfg c bolt) 0.9)) all)]
                 (strains/breed! cfg world strains lived (range (sim/live-count world)) {:stage 2 :at 60.0})
                 (strains/mean-coat (strains/breeders world (constantly true)))))]
    (doseq [seed (range 1 5)]
      (is (< (bred :amber seed) -0.2))
      (is (> (bred :blue seed) 0.2)))))

(deftest a-cell-looks-like-its-coat
  (is (= [0 1 1 2] (map #(strains/looks cfg %) [0.5 0.05 -0.05 -0.5])))
  (let [{:keys [world]} (storm/in-stages cfg 6)]
    (is (every? (fn [i] (= (aget ^ints (:types world) i) (strains/looks cfg (aget ^doubles (:coat world) i))))
                (range (sim/live-count world))))))

(deftest like-sticks-to-like
  (doseq [kind [:boulders :swarms :hungry]]
    (let [[[amber _ strangers] _ [strangers' _ blue]] (:within (strains/sorted cfg (:genome (storm/spells kind))))]
      (is (= amber blue))
      (is (pos? amber))
      (is (= strangers strangers'))
      (is (neg? strangers)))))

(deftest a-hit-says-how-much-got-in
  (let [hit (fn [coat bolt]
              (let [{:keys [world] :as g} (storm/start (storm/in-stages cfg 2))
                    w (assoc world :coat-was coat)]
                (aset ^ints (:n world) 0 (int 12))
                (dotimes [i 12]
                  (aset ^doubles (:xs w) i (+ 0.6 (* 0.002 i)))
                  (aset ^doubles (:ys w) i 0.5)
                  (aset ^doubles (:coat w) i (double (:coat-was w))))
                (->> (iterate #(storm/advance cfg % {:fire? true :aim 0.0 :bolt bolt}) (assoc-in g [:ship :heading] 0.0))
                     (take 40) (mapcat :blasts) (some :in))))]
    (is (< (hit 0.6 :blue) 0.5))
    (is (< 1.0 (hit 0.6 :amber)))
    (is (= 1.0 (hit 0.0 :amber)))))

(defn- dyed
  "A storm in stages with only two clumps, 20 cells each: amber at 0.8 0.8,
  blue `gap` to the left of it."
  [gap]
  (let [{:keys [world] :as g} (storm/start (storm/in-stages cfg 2))]
    (aset ^ints (:n world) 0 (int 40))
    (dotimes [i 40]
      (let [amber? (< i 20) a (* 2.4 i) r (* 0.03 (Math/sqrt (/ (+ (mod i 20) 0.5) 20)))]
        (aset ^doubles (:xs world) i (double (+ (if amber? 0.8 (- 0.8 gap)) (* r (Math/cos a)))))
        (aset ^doubles (:ys world) i (double (+ 0.8 (* r (Math/sin a)))))
        (aset ^doubles (:coat world) i (if amber? 0.4 -0.4))
        (aset ^ints (:types world) i (int (if amber? 0 2)))
        (aset ^ints (:nbrs world) i (int 14))))
    g))

(defn- in-hunter [{:keys [world hunters]}]
  (let [id (:id (peek hunters))]
    (frequencies (for [i (range (sim/live-count world)) :when (== id (aget ^doubles (:pack world) i))]
                   (if (pos? (aget ^doubles (:coat world) i)) :amber :blue)))))

(deftest every-other-hunter-has-two-sides
  (let [second-one #(storm/wake-hunter cfg (assoc % :hunter-id 1))]
    (is (= 1 (count (in-hunter (storm/wake-hunter cfg (dyed 0.18))))) "the first is of one colour")
    (let [g (second-one (dyed 0.18))]
      (is (= {:amber 13 :blue 13} (in-hunter g)))
      (let [{:keys [amber blue] :or {amber 0 blue 0}} (in-hunter (fly cfg (assoc g :script [] :hunter-at 1e9) 1.5 {}))]
        (is (<= 8 (min amber blue)) "and it holds together as it wakes")))
    (is (= 1 (count (in-hunter (second-one (dyed 0.4))))) "unless the other colour's too far off")
    (is (= 1 (count (in-hunter (storm/wake-hunter cfg (-> (dyed 0.18) (assoc :hunter-id 1) (dissoc :stage)))))) "and never in one long storm")))

(deftest a-bolt-can-match-a-coat
  (let [fired (fn [coat]
                (let [{:keys [world] :as g} (storm/start (storm/in-stages cfg 3))]
                  (aset ^ints (:n world) 0 (int 1))
                  (aset ^doubles (:xs world) 0 0.7)
                  (aset ^doubles (:ys world) 0 0.5)
                  (aset ^doubles (:vxs world) 0 0.0)
                  (aset ^doubles (:vys world) 0 0.0)
                  (aset ^doubles (:coat world) 0 (double coat))
                  (:kind (first (:bolts (storm/advance (assoc cfg :force-factor 0.0) (assoc-in g [:ship :heading] 0.0)
                                                       {:fire? true :aim 0.0 :bolt :match}))))))]
    (is (= [:amber :blue] (map fired [0.5 -0.5])))
    (testing "one long storm has only the one kind"
      (is (= :amber (:loaded (fly cfg (storm/start (storm/fresh cfg 3)) 2 {:fire? true :turn 1 :bolt :match})))))))

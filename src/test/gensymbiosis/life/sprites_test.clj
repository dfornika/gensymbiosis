(ns gensymbiosis.life.sprites-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.life.sprites :as sprites]))

(defn- valid? [{:keys [w h data palette]}]
  (and (= (* w h) (count data))
       (every? #(<= 0 % (count palette)) data)))

(deftest robots-are-drawn-from-their-genomes
  (let [g  (modules/host-genomes :tinker)
        s  (sprites/of {:kind :host :genome g :hue 200 :state :S})]
    (is (valid? s))
    (is (= [18 21] [(:w s) (:h s)]))
    (testing "the same genome gives the same sprite"
      (is (= s (sprites/of {:kind :host :genome g :hue 200 :state :S}))))
    (testing "state shows in the lights only"
      (is (= (:data s) (:data (sprites/of {:kind :host :genome g :hue 200 :state :I}))))
      (is (not= (:palette s) (:palette (sprites/of {:kind :host :genome g :hue 200 :state :I})))))
    (testing "different body parts make a different robot"
      (is (not= (:data s) (:data (sprites/of {:kind :host :genome (modules/host-genomes :warden) :hue 200 :state :S})))))
    (testing "a genome that isn't bytes still gets a body"
      (is (valid? (sprites/of {:kind :host :genome '[(map inc)] :hue 3}))))))

(deftest robots-come-apart-into-parts
  (let [o   {:kind :host :genome (modules/host-genomes :tinker) :hue 200 :state :S}
        r   (sprites/rig-of o)
        s   (sprites/of o)
        ps  (:parts r)]
    (is (every? (comp valid? :sprite) ps))
    (is (= #{:head :body :legs} (set (remove #{:arm-l :arm-r} (map :part ps)))) "every robot has a head, a body and something under it")
    (testing "the parts put back together make the whole sprite"
      (let [grid (reduce (fn [g {:keys [x y sprite]}]
                           (reduce (fn [g i]
                                     (let [v (nth (:data sprite) i)]
                                       (if (pos? v)
                                         (assoc g (+ x (mod i (:w sprite)) (* (:w s) (+ y (quot i (:w sprite))))) v)
                                         g)))
                                   g (range (count (:data sprite)))))
                         (vec (repeat (count (:data s)) 0)) ps)]
        (is (= (:data s) grid))))
    (testing "arms only come with an arm protein"
      (do
        (is (not (contains? (set (map :part (:parts (sprites/rig [1 2 3 4] [:wheel] 0 :S)))) :arm-l)))
        (is (contains? (set (map :part (:parts (sprites/rig [1 2 3 4] [:arm] 0 :S)))) :arm-l))))
    (testing "a change in the last quarter of the genome leaves the head alone"
      (let [g  (vec (range 40))
            g' (assoc g 39 200)
            head #(:sprite (first (filter (comp #{:head} :part) (:parts (sprites/rig % [:legs] 0 :S)))))]
        (is (= (head g) (head g')))))
    (testing "a virus has no rig"
      (is (nil? (sprites/rig-of {:kind :virus :genome [1 2 3]}))))))

(deftest viruses-are-packets
  (let [s (sprites/of {:kind :virus :genome (modules/virus-genomes :worm) :hue 40})]
    (is (valid? s))
    (is (= [5 5] [(:w s) (:h s)]))))

(deftest backdrops
  (doseq [[env kind] [["home" :station] ["marsh" :ocean] ["highlands" :ice] ["reef" :void]]]
    (let [b (sprites/backdrop env 64 36)]
      (is (= kind (:kind b)))
      (is (valid? b))
      (is (every? pos? (:data b)) "a floor has no holes"))))

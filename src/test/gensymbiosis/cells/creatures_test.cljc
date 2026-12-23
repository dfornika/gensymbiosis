(ns gensymbiosis.cells.creatures-test
  "A storm of four colours (gensymbiosis.cells.creatures)."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.creatures :as creatures]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm]))

(def cfg storm/cfg)

(defn- run [cfg g steps input]
  (reduce (fn [g _] (storm/advance cfg g input)) g (range steps)))

(defn- types [{:keys [world]}] (creatures/breeders world (constantly true)))

(defn- waiting [seed] (storm/start (storm/in-colours cfg seed)))

(defn- to-stage-end [g]
  (aset ^doubles (:clock (:world g)) 0 59.0)
  (let [cfg (assoc cfg :sting 0.0 :mire 0.0)]
    (loop [g g] (if (= :playing (:phase g)) (recur (storm/advance cfg g {})) g))))

(deftest creatures-are-of-four-colours
  (doseq [[kind {:keys [genome]}] creatures/spells]
    (is (= [4 4 4 4] (map count (:within genome))) (str kind))
    (is (every? #(<= -1.0 % 1.0) (flatten (:within genome)))))
  (doseq [n [1 2 3]]
    (is (= 2 (count (creatures/coming n))))
    (is (every? creatures/spells (creatures/coming n)))))

(deftest it-waits-for-two-bolts-while-they-grow
  (let [g  (waiting 3)
        g1 (run cfg g 100 {:fire? true :thrust 1})]
    (is (= :loading (:phase g1)))
    (is (zero? (storm/clock g1)) "the clock hasn't started")
    (is (= (:ship g) (:ship g1)))
    (is (empty? (:shots g1)))
    (is (= "between" (:phase (storm/snapshot cfg g1 false))))
    (doseq [no [nil [] [:pink] [:pink :pink] [:pink :mauve] [:pink :blue :green]]]
      (is (= :loading (:phase (storm/load-up g1 no))) (str no)))
    (let [g2 (storm/load-up g1 [:pink :green])]
      (is (= [:playing [:pink :green] :pink] ((juxt :phase :carry :loaded) g2)))
      (is (= {:pink 1} (:shots (run cfg g2 5 {:fire? true}))))
      (is (= {:green 1} (:shots (run cfg g2 5 {:fire? true :bolt :green})))))))

(deftest what-a-bolt-hits-is-what-counts
  (let [hit (fn [front behind bolt]
              ;; one cell in front of eleven others
              (let [{:keys [world] :as g} (storm/load-up (waiting 2) [:pink :green])]
                (aset ^ints (:n world) 0 (int 12))
                (dotimes [i 12]
                  (aset ^doubles (:xs world) i (if (zero? i) 0.6 (+ 0.62 (* 0.002 i))))
                  (aset ^doubles (:ys world) i 0.5)
                  (aset ^ints (:types world) i (int (if (zero? i) front behind))))
                (->> (iterate #(storm/advance (assoc cfg :force-factor 0.0) % {:fire? true :aim 0.0 :bolt bolt}) (assoc-in g [:ship :heading] 0.0))
                     (take 40) (mapcat :blasts) (some :in))))]
    (is (= 1.5 (hit 2 0 :pink)) "pink in front of amber takes a pink bolt")
    (is (= 0.35 (hit 0 2 :pink)) "and amber in front of pink doesn't")
    (is (= 0.35 (hit 2 0 :green)))))

(deftest young-take-a-parents-colour
  (let [{:keys [world] :as g} (waiting 5)
        tuned (storm/tuned cfg g)]
    (creatures/breed! tuned world [2 2 2] (range (sim/live-count world)))
    (let [{:keys [amber blue pink green]} (creatures/tally (types g))]
      (is (< 140 pink 190))
      (is (every? pos? [amber blue green]) "but no colour is lost"))
    (is (= 200 (reduce + (vals (creatures/tally (types g))))))))

(deftest the-stages-follow-one-another
  (let [g1 (to-stage-end (storm/load-up (waiting 7) [:amber :blue]))
        g2 (storm/next-stage cfg g1 (first (:offer g1)))]
    (is (= [:between 1] ((juxt :phase :stage) g1)))
    (is (= [:loading 2 true] ((juxt :phase :stage :hues?) g2)))
    (is (= (first (creatures/coming 2)) (:kind (:weather g2))))
    (is (= [:amber :blue] (keys (:shots (first (:record g1))))) "what was carried is on the record, fired or not")
    (let [g3 (to-stage-end (storm/load-up g2 [:pink :blue]))
          g3 (storm/next-stage cfg g3 (first (:offer g3)))
          g4 (to-stage-end (storm/load-up g3 [:green :blue]))]
      (is (= [:over true 3] ((juxt :phase :won? :stage) g4)))
      (is (= 180 (Math/round (double (:at (peek (:census g4))))))))))

(deftest a-stage-has-its-two-creatures
  (let [cfg (assoc cfg :sting 0.0 :mire 0.0)
        g   (storm/load-up (waiting 4) [:amber :blue])
        seen (loop [g g seen []]
               (if (= :playing (:phase g))
                 (recur (storm/advance cfg g {}) (if (= (peek seen) (:kind (:weather g))) seen (conj seen (:kind (:weather g)))))
                 seen))]
    (is (= (creatures/coming 1) seen))))

(deftest each-storm-has-its-own-weather
  (let [colours (storm/load-up (waiting 4) [:amber :blue])
        long    (storm/start (storm/fresh cfg 4))
        call    (fn [g kind] (storm/command (assoc cfg :weather-rest 0.0) g {:do "weather" :kind kind}))]
    (is (:game (call colours "eels")))
    (is (:error (call colours "swarms")))
    (is (:game (call long "swarms")))
    (is (:error (call long "eels")))))

(deftest a-storm-turns-from-the-colours-fired-at-it
  ;; each bolt puts more of its charge into cells of its own colour
  (let [{:keys [hue-own] :as tuned} (storm/tuned cfg (waiting 1))]
    (is (pos? hue-own))
    (is (> (creatures/takes tuned 2 :pink) 1.0 (creatures/takes tuned 2 :blue)))))

(deftest acid-helps-the-wrong-bolt-here-too
  (let [g (waiting 1)]
    (is (< (:hue-wrong (storm/tuned cfg g)) (:hue-wrong (storm/tuned cfg (assoc g :taken [:acid]))) 1.0))))

(deftest a-fuller-meter-fires-stronger-bolts
  (let [g      (storm/load-up (waiting 3) [:pink :green])
        tuned  (storm/tuned cfg g)
        power  (fn [charge] (:strength (first (:bolts (run cfg (assoc g :charge charge) 1 {:fire? true})))))
        [least most] (:strength tuned)]
    (is (= most (power 16.0)))
    (is (< least (power 2.0) (power 8.0) most))
    (is (= 1.0 (storm/strength cfg {:charge 1.0})) "in the other storms they're all alike")))

(deftest a-full-meter-left-alone-brews-a-power-shot
  ;; a game's world changes in place, so each case is a game of its own
  (let [calm  (assoc cfg :sting 0.0 :mire 0.0)
        after (fn [steps] (run calm (assoc (storm/load-up (waiting 3) [:pink :green]) :hunter-at 1e9) steps {}))
        tuned (storm/tuned cfg (waiting 3))
        fire  #(run calm % 1 {:fire? true})]
    (is (zero? (storm/brewed tuned (after 10))))
    (is (< 0.4 (storm/brewed tuned (after 50)) 0.6))
    (let [ready (after 160)]
      (is (= 1.0 (storm/brewed tuned ready)))
      (let [shot (fire ready)]
        (is (= [true (:power-shot tuned)] ((juxt :power? :strength) (first (:bolts shot)))))
        (is (= 15.0 (:charge shot)) "it takes one bolt like any other")
        (is (= [1 0.0] [(:power-shots shot) (storm/brewed tuned shot)]) "and it has to be brewed again")))
    (testing "a shot before it's ready is an ordinary one, and starts it over"
      (let [early (fire (after 50))]
        (is (= [false 0.0] [(:power? (first (:bolts early))) (storm/brewed tuned early)]))))
    (testing "the other storms have none"
      (let [g (run calm (storm/start (storm/in-stages cfg 3)) 300 {})]
        (is (zero? (storm/brewed (storm/tuned cfg g) g)))
        (is (= [false 1.0] ((juxt :power? :strength) (first (:bolts (run calm g 1 {:fire? true}))))))))))

(defn- facing-a-bug
  "A game with a pink bug of `n` cells, holding `warm` charge each, ahead of
  a ship with a power shot ready."
  [n warm]
  (let [{:keys [world] :as g} (storm/load-up (waiting 2) [:pink :green])]
    (aset ^ints (:n world) 0 (int n))
    (dotimes [i n]
      (let [a (* 2.4 i) r (* 0.03 (Math/sqrt (/ (+ i 0.5) n)))]
        (aset ^doubles (:xs world) i (double (sim/wrap-pos (+ 0.98 (* r (Math/cos a))))))
        (aset ^doubles (:ys world) i (double (+ 0.5 (* r (Math/sin a)))))
        (aset ^doubles (:charged world) i (double warm))
        (aset ^ints (:types world) i (int 2))))
    (-> g (assoc :full-since -10.0 :hunter-at 1e9) (assoc-in [:ship :heading] 0.0))))

(def ^:private still (assoc cfg :force-factor 0.0 :sting 0.0))

(deftest a-power-shot-goes-far-and-kicks
  (let [far   #(assoc-in (facing-a-bug 20 0.0) [:ship :x] 0.3)
        shot  (run still (far) 1 {:fire? true :aim 0.0})
        plain (run still (assoc (far) :full-since nil) 1 {:fire? true :aim 0.0})]
    (is (neg? (:vx (:ship shot))) "it pushes the ship back")
    (is (zero? (:vx (:ship plain))) "as others don't")
    (is (> (:vx (first (:bolts shot))) (* 1.5 (:vx (first (:bolts plain))))))
    (is (some :power? (mapcat :blasts (take 40 (iterate #(storm/advance still % {}) shot)))) "it reaches what's 0.65 away")
    (is (not-any? #(= :soak (:kind %)) (mapcat :blasts (take 60 (iterate #(storm/advance still % {}) plain)))) "and they don't")))

(deftest a-fast-shot-doesnt-jump-over-a-cell
  (doseq [x (map #(+ 0.7 (* 0.002 %)) (range 20))]
    (let [{:keys [world] :as g} (facing-a-bug 1 0.0)]
      (aset ^doubles (:xs world) 0 (double x))
      (aset ^doubles (:ys world) 0 0.512)
      (is (some :power? (mapcat :blasts (take 30 (iterate #(storm/advance still % {}) (run still g 1 {:fire? true :aim 0.0})))))))))

(deftest chains-earn-a-bonus
  (let [play  (fn [g inputs] (reduce #(storm/advance still %1 %2) g inputs))
        one   (cons {:fire? true :aim 0.0} (repeat 150 {}))
        paid  (juxt :power-shots :one-shots :reactions (comp :kind :bonus))
        ;; what the bonus was for each cell, a few of which are thrown clear
        each  (fn [{:keys [bonus burst]}] (when (= burst (:cells bonus)) (/ (:points bonus) burst)))]
    (let [g (play (facing-a-bug 30 0.2) one)]
      (is (= [1 1 nil :shot] (paid g)) "all of one power shot's doing")
      (is (= 40 (each g))))
    (let [g (play (facing-a-bug 60 0.2) one)]
      (is (= [1 1 1 :shot] (paid g)) "and a long one too")
      (is (= 60 (each g))))
    (is (nil? (:bonus (play (facing-a-bug 12 0.2) one))) "a short one earns nothing more")
    (testing "with ordinary bolts only a long one does"
      (let [near #(assoc (facing-a-bug % 0.4) :full-since nil :ship {:x 0.7 :y 0.5 :vx 0.0 :vy 0.0 :heading 0.0})
            fire (concat (repeat 60 {:fire? true :aim 0.0}) (repeat 150 {}))]
        (is (= [nil nil nil nil] (paid (play (near 30) fire))))
        (let [g (play (near 60) fire)]
          (is (= [nil nil 1 :chain] (paid g)))
          (is (= 20 (each g))))))
    (testing "one still going at the end of a stage is paid too"
      (let [g (play (facing-a-bug 30 0.2) (take 30 one))]
        (is (nil? (:bonus g)))
        (aset ^doubles (:clock (:world g)) 0 59.99)
        (let [g (play g [{}])]
          (is (= :between (:phase g)))
          (is (= 40 (each g))))))))

(deftest a-burning-cell-scorches-what-it-flies-past
  (let [charge (fn [scorch]
                 (let [{:keys [world] :as g} (facing-a-bug 2 0.0)
                       cfg (dissoc (assoc still :hunter-at 1e9) :scorch)]
                   ;; one burning, and one 0.03 from it
                   (aset ^doubles (:xs world) 0 0.2) (aset ^doubles (:ys world) 0 0.2)
                   (aset ^doubles (:xs world) 1 0.23) (aset ^doubles (:ys world) 1 0.2)
                   (aset ^doubles (:lit world) 0 0.001)
                   (with-redefs [creatures/cfg (assoc creatures/cfg :scorch scorch :sparse 0)]
                     (let [g (run cfg g 40 {})]
                       (is (= 1 (sim/live-count (:world g))))
                       (aget ^doubles (:charged world) 0)))))]
    (is (zero? (charge 0.0)))
    (is (< 0.04 (charge 0.1) 0.06))))

(deftest a-bolt-can-match-what-its-about-to-hit
  (let [scene (fn [cells]
                ;; [x y type] each, and a ship at the middle facing right
                (let [{:keys [world] :as g} (storm/load-up (waiting 2) [:pink :green])]
                  (aset ^ints (:n world) 0 (int (count cells)))
                  (doseq [[i [x y t]] (map-indexed vector cells)]
                    (aset ^doubles (:xs world) i (double x))
                    (aset ^doubles (:ys world) i (double y))
                    (aset ^doubles (:vxs world) i 0.0)
                    (aset ^doubles (:vys world) i 0.0)
                    (aset ^ints (:types world) i (int t)))
                  (-> g (assoc :hunter-at 1e9) (assoc-in [:ship :heading] 0.0))))
        fired (fn [cells] (:kind (first (:bolts (run still (scene cells) 1 {:fire? true :aim 0.0 :bolt :match})))))]
    (is (= :green (fired [[0.7 0.5 3] [0.75 0.5 2]])) "the first in the way decides")
    (is (= :pink (fired [[0.7 0.5 2] [0.75 0.5 3]])))
    (is (= :green (fired [[0.6 0.6 2] [0.7 0.5 3]])) "not one that's off to the side")
    (is (= :green (fired [[0.7 0.53 3]])) "a near miss still counts")
    (is (= :green (fired [[0.7 0.5 0] [0.72 0.5 3] [0.72 0.51 3]])) "one that's neither's goes by its neighbours")
    (is (= :pink (fired [[0.3 0.5 3]]) (fired [[0.7 0.5 0]])) "with nothing to go by, it stays as it was")
    (testing "and between shots the pilot sees what's loaded"
      (is (= :green (:loaded (run still (scene [[0.7 0.5 3]]) 1 {:aim 0.0 :bolt :match})))))))

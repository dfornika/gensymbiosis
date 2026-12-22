(ns gensymbiosis.cells.storm-test
  "The ship among the cells (gensymbiosis.cells.storm)."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm]))

(def cfg storm/cfg)

(defn- fly
  "Play `secs` of game `g`, holding `input`."
  [g secs input]
  (reduce (fn [g _] (storm/advance cfg g input)) g (range (Math/round (/ secs (:dt cfg))))))

(defn- near? [a b] (< (Math/abs (- (double a) (double b))) 1e-6))

(defn- cells-at!
  "Leave only `m` cells in the game's world, all in a small ring at x, y."
  [g m x y]
  (let [{:keys [xs ys n]} (:world g)]
    (aset ^ints n 0 (int m))
    (dotimes [i m]
      (let [a (* 2.0 Math/PI (/ i m))]
        (aset ^doubles xs i (double (+ x (* 0.008 (Math/cos a)))))
        (aset ^doubles ys i (double (+ y (* 0.008 (Math/sin a)))))))
    g))

(defn- playing [seed] (storm/start (storm/fresh cfg seed)))

(deftest nothing-starts-on-top-of-the-ship
  (let [{:keys [world ship] :as g} (storm/fresh cfg 4)
        {:keys [xs ys]} world]
    (is (= :ready (:phase g)))
    (is (every? (fn [i] (> (Math/sqrt (+ (Math/pow (- (aget ^doubles xs i) (:x ship)) 2)
                                         (Math/pow (- (aget ^doubles ys i) (:y ship)) 2)))
                           (- (:clear cfg) 1e-9)))
                (range (sim/live-count world))))
    (testing "and before the start the clock waits and the ship is safe"
      (let [g' (fly g 2 {:thrust 1 :fire? true})]
        (is (zero? (storm/clock g')))
        (is (= (:ship g) (:ship g')))
        (is (= (:health cfg) (:health g')))))))

(deftest the-ship-coasts-turns-and-wraps
  (let [g (cells-at! (playing 1) 1 0.1 0.1)
        a (fly g 0.6 {:thrust 1.0})
        b (fly a 0.4 {})]
    (is (neg? (:vy (:ship a))) "it starts pointing up")
    (is (< (:y (:ship b)) (:y (:ship a))) "and coasts on")
    (is (< (Math/abs (:vy (:ship b))) (Math/abs (:vy (:ship a)))) "slowing")
    (is (pos? (:vx (:ship (fly (fly g 0.35 {:turn 1}) 0.3 {:thrust 1})))) "a right turn goes right")
    (is (near? 0.0 (:heading (:ship (fly g 1 {:aim 0.0})))) "it turns to where the stick points"))
  (testing "it can fly one way and point another"
    (let [ship (:ship (fly (cells-at! (playing 1) 1 0.1 0.1) 0.5 {:thrust 1.0 :move 0.0 :aim Math/PI}))]
      (is (pos? (:vx ship)))
      (is (near? -1.0 (Math/cos (:heading ship))))))
  (let [ship (:ship (fly (cells-at! (playing 1) 1 0.1 0.5) 3 {:thrust 1.0}))]
    (is (and (<= 0.0 (:x ship)) (< (:x ship) 1.0) (<= 0.0 (:y ship)) (< (:y ship) 1.0)))))

(defn- clump!
  "Leave only `m` cells, still and evenly spread over a disc at x, y."
  [g m x y]
  (let [{:keys [xs ys] :as world} (:world (cells-at! g m x y))]
    (dotimes [i m]
      (let [a (* 2.4 i) r (* 0.035 (Math/sqrt (/ (+ i 0.5) m)))]
        (aset ^doubles xs i (double (+ x (* r (Math/cos a)))))
        (aset ^doubles ys i (double (+ y (* r (Math/sin a)))))))
    (assoc g :world world)))

(defn- charge-held [g]
  (let [{:keys [charged]} (:world g)]
    (reduce + (map #(aget ^doubles charged %) (range (sim/live-count (:world g)))))))

(deftest a-lone-cell-goes-at-one-bolt
  (let [g  (cells-at! (playing 2) 1 0.5 0.36)
        g' (fly g 0.4 {:fire? true})
        g2 (fly g' 0.8 {})]
    (is (= 1 (:burst g')))
    (is (= (:cell-points cfg) (:score g')))
    (is (zero? (sim/live-count (:world g2))) "it burns out and is cleared away")))

(deftest a-clump-soaks-up-bolts-until-it-goes
  (let [clump #(assoc (clump! (playing 2) 24 0.5 0.36) :script [])
        ;; exactly so many bolts, with no recharging
        after (fn [bolts] (with-redefs [cfg (assoc cfg :recharge 0.0)]
                            (fly (assoc (clump) :charge (double bolts)) 0.8 {:fire? true})))
        two   (after 2)
        held  (charge-held two)]
    (is (zero? (:burst two)) "two bolts aren't enough")
    (is (= 24 (sim/live-count (:world two))))
    (is (> held 1.5) "their charge is in the cells")
    (is (< (charge-held (fly two 7 {})) (* 0.6 held)) "and it leaks away")
    (let [g (fly (after 6) 1.0 {})]
      (is (>= (:best-chain g) 18) "a few more set nearly all of it off together")
      (is (<= (sim/live-count (:world g)) 6)))))

(deftest a-critical-cell-is-thrown-out
  (let [g      (clump! (playing 2) 24 0.2 0.2)
        spread (fn [g] (let [{:keys [xs ys]} (:world g) n (sim/live-count (:world g))
                             far #(Math/abs (double (sim/wrap-delta (- (double %) 0.2))))]
                         (/ (reduce + (map #(+ (far (aget ^doubles xs %)) (far (aget ^doubles ys %))) (range n))) n)))
        before (spread g)]
    (dotimes [i 24] (aset ^doubles (:charged (:world g)) i 1.0))
    (let [g (fly g 0.4 {})]
      (is (= 24 (:best-chain g)))
      (is (> (spread g) (* 2 before)))
      (is (zero? (sim/live-count (:world (fly g 0.4 {}))))))))

(deftest a-long-chain-is-worth-more
  (is (= (:cell-points cfg) (storm/chain-worth cfg 1)))
  (is (= (* (:chain-top cfg) (:cell-points cfg)) (storm/chain-worth cfg 1000)))
  (is (apply <= (map #(storm/chain-worth cfg %) (range 1 100)))))

(deftest charge-comes-back
  (let [g (fly (cells-at! (playing 2) 1 0.05 0.05) 7 {:fire? true})]
    (is (< (:charge g) 2.0) "holding the trigger runs it down")
    (is (= (:charge cfg) (:charge (fly g 6 {}))) "and letting go brings it back")))

(deftest cells-hurt-but-never-at-one-touch
  (let [after-grace (fn [m] (let [g (fly (cells-at! (playing 3) 1 0.02 0.02) (:grace cfg) {})]
                              (cells-at! g m (:x (:ship g)) (:y (:ship g)))))
        one  (:health (fly (after-grace 1) 0.2 {}))
        many (:health (fly (after-grace 12) 0.2 {}))]
    (is (< many one (:health cfg)))
    (is (> many (* 0.85 (:health cfg))) "a fifth of a second in a crowd is survivable"))
  (testing "sitting still among them ends the run"
    (let [g (fly (playing 1) 40 {})]
      (is (= :over (:phase g)))
      (is (false? (:won? g)))
      (is (= g (assoc (fly g 0.1 {:fire? true}) :world (:world g))) "and after that nothing moves"))))

(defn- hunter
  "A game with nothing in it but a waking hunter of `m` cells at x, y."
  [m x y]
  (let [g (-> (clump! (playing 2) m x y) (assoc :script [] :hunter-at 1e9))]
    ;; a step, for the cells to have counted their neighbours
    (storm/wake-hunter cfg (fly g 0.02 {}))))

(defn- to-ship [g]
  (let [{:keys [x y]} (first (:hunters g))]
    (Math/sqrt (+ (Math/pow (- x (:x (:ship g))) 2) (Math/pow (- y (:y (:ship g))) 2)))))

(defn- moods
  "The moods the first hunter goes through in `secs`, with nobody flying."
  [g secs]
  (->> (iterate #(fly % 0.02 {}) g)
       (take (Math/round (/ secs 0.02)))
       (map (comp :mood first :hunters))
       dedupe))

(deftest a-clump-wakes-and-hunts
  (let [g (hunter 24 0.5 0.05)
        d (to-ship g)]
    (is (= 1 (count (:hunters g))))
    (is (= 24 (:n (first (:hunters g)))))
    (let [g (fly g (- (:wake cfg) 0.1) {})]
      (is (< (Math/abs (- d (to-ship g))) 0.02) "it gives fair warning first")
      (is (< (to-ship (fly g 1.2 {})) (- d 0.1)) "then it comes"))
    (is (= [:waking :stalk :coil :lunge :spent :stalk] (take 6 (moods (hunter 24 0.5 0.05) 8)))))
  (is (nil? (storm/wake-hunter cfg (fly (assoc (cells-at! (playing 2) 4 0.5 0.05) :script []) 0.02 {})))
      "a few cells aren't a clump")
  (is (nil? (hunter 24 0.5 0.4)) "none wakes next to the ship"))

(deftest a-lunge-can-be-sidestepped
  (let [coiled (fn [] (first (drop-while #(not= :lunge (:mood (first (:hunters %))))
                                         (iterate #(fly % 0.02 {}) (hunter 24 0.5 0.05)))))
        hurt   (fn [input] (- 100.0 (:health (fly (coiled) (:lunge cfg) input))))]
    (is (< 5.0 (hurt {}) 50.0) "staying put hurts, but it's no one-hit kill")
    (is (zero? (hurt {:thrust 1 :move 0.0})))))

(deftest a-hunter-falls-to-a-chain
  (let [g (fly (hunter 24 0.5 0.1) 0.5 {})]
    (dotimes [i 24] (aset ^doubles (:charged (:world g)) i 1.0))
    (let [score (:score g)
          g (fly g 0.2 {})]
      (is (empty? (:hunters g)))
      (is (= 1 (:downed g)))
      (is (> (:score g) (+ score (:hunter-points cfg)))))))

(deftest weather-is-forecast-then-arrives
  (let [g  (storm/call-weather cfg (cells-at! (playing 5) 3 0.1 0.1) :squall :e)
        n  (sim/live-count (:world g))
        g1 (fly g (- (:warning cfg) 0.1) {})
        g2 (fly g1 0.2 {})]
    (is (= [:squall :e] ((juxt :kind :from) (:forecast g1))))
    (is (= :mist (:kind (:weather g1))) "the warning comes first")
    (is (= :squall (:kind (:weather g2))))
    (is (= (+ n (:cells (storm/spells :squall))) (sim/live-count (:world g2))) "and it brings cells")
    (testing "which it blows along"
      (let [vx (fn [g] (let [{:keys [vxs]} (:world g) n (sim/live-count (:world g))]
                         (/ (reduce + (map #(aget ^doubles vxs %) (range n))) n)))]
        (is (< (vx (fly g2 4 {})) -0.05)))))
  (is (nil? (storm/call-weather cfg (playing 5) :frogs)))
  (is (nil? (storm/call-weather cfg (playing 5) :squall :up)))
  (is (nil? (storm/call-weather cfg (storm/fresh cfg 5) :squall)) "not before the start"))

(deftest lasting-the-run-wins
  (let [short (assoc cfg :run-seconds 1.0)
        g (reduce (fn [g _] (storm/advance short g {})) (playing 6) (range 60))]
    (is (:won? g))
    (is (>= (:score g) (:finish-points cfg)))))

(deftest the-same-seed-and-input-give-the-same-game
  (let [play #(fly (playing 9) 9 {:turn 1 :fire? true :thrust 0.3})
        a (play) b (play)]
    (is (= (dissoc a :world) (dissoc b :world)))
    (is (sim/same-state? (:world a) (:world b)))
    (is (= (charge-held a) (charge-held b)))))

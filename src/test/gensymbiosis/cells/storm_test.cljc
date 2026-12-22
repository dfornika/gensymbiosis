(ns gensymbiosis.cells.storm-test
  "The ship among the cells (gensymbiosis.cells.storm)."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.sim :as sim]
            [gensymbiosis.cells.storm :as storm]))

(def cfg
  ;; no cells drifting in, for games with only the cells a test puts there
  (assoc storm/cfg :sparse 0))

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

(deftest nothing-from-a-blast-hurts
  (doseq [lit [12 24]
          :let [g (-> (clump! (playing 2) 24 0.5 0.38) (assoc :script [] :hunter-at 1e9))]]
    (aset ^doubles (:clock (:world g)) 0 3.0)
    (dotimes [i lit] (aset ^doubles (:charged (:world g)) i 1.0))
    (let [g (fly g 0.9 {})]
      (is (>= (:burst g) lit))
      (is (== (:health cfg) (:health g)) (str lit " of 24 lit"))))
  (testing "but a dazed cell comes round"
    (let [g (assoc (cells-at! (playing 2) 6 0.5 0.5) :script [])]
      (aset ^doubles (:clock (:world g)) 0 3.0)
      (dotimes [i 6] (aset ^doubles (:dazed (:world g)) i 3.2))
      (is (== (:health cfg) (:health (fly g 0.1 {}))))
      (is (< (:health (fly g 0.4 {})) (:health cfg))))))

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

(deftest a-hunter-only-grows-so-big
  (let [sizes (->> (iterate #(fly % 0.02 {})
                            ;; weather that holds a clump together
                            (assoc-in (hunter 130 0.5 0.05) [:weather :kind] :boulders))
                   (take 200)
                   (map (comp :n first :hunters)))]
    (is (= (:hunter-size cfg) (first sizes)))
    (is (= (:hunter-most cfg) (apply max sizes)) "however many are in reach")))

(deftest a-ship-caught-in-a-hunter-can-get-out
  (let [g      (fly (hunter 45 0.5 0.15) (:wake cfg) {})
        h      (first (:hunters g))
        caught (update g :ship assoc :x (:x h) :y (:y h))
        left   (fn [input] (:health (fly caught 3 input)))
        flee   (left {:thrust 1 :move 0.0 :aim 0.0})
        fight  (left {:thrust 1 :move 0.0 :aim Math/PI :fire? true})]
    (is (< 40 flee 95) "flying out costs, but not the ship")
    (is (> fight flee) "shooting back on the way out is better")))

(deftest a-lunge-can-be-sidestepped
  (let [coiled (fn [] (first (drop-while #(not= :lunge (:mood (first (:hunters %))))
                                         (iterate #(fly % 0.02 {}) (hunter 24 0.5 0.05)))))
        hurt   (fn [input] (- 100.0 (:health (fly (coiled) (+ (:lunge cfg) 0.3) input))))]
    (is (< 5.0 (hurt {}) 50.0) "staying put hurts, but it's no one-hit kill")
    (is (zero? (hurt {:thrust 1 :move 0.0})))
    (is (zero? (hurt {:thrust 1 :move (/ Math/PI 2)})) "backing off works too")))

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

(defn- ordered
  "The game after `order` is carried out, or the reason it wasn't."
  [g order]
  (let [{:keys [game error]} (storm/command cfg g order)] (or error game)))

(deftest orders-keep-the-warnings
  (testing "nothing happens unless someone is flying"
    (is (:error (storm/command cfg (storm/fresh cfg 5) {:do "weather" :kind "squall"}))))
  (testing "called weather is forecast like any other, one spell at a time"
    (let [g (fly (cells-at! (playing 5) 3 0.1 0.1) 5.5 {})
          g (ordered g {:do "weather" :kind "hungry" :from "e"})]
      (is (= [:hungry :e] ((juxt :kind :from) (:forecast g))))
      (is (= :mist (:kind (:weather g))))
      (is (string? (ordered g {:do "weather" :kind "squall"})))))
  (testing "nonsense is refused"
    (doseq [order [{:do "weather" :kind "frogs"} {:do "weather" :kind "squall" :from "up"} {:do "win"} {}
                   {:do "lure"} {:do "lure" :x 7 :y 0.5} {:do "lure" :x 0.5 :y 0.5} {:do "hunter" :how "hunt"}]]
      (is (string? (ordered (fly (playing 5) 5.5 {}) order)) (pr-str order)))))

(deftest a-clump-is-woken-by-order
  (let [ready #(-> (clump! (playing 2) 24 0.5 0.05) (assoc :script [] :hunter-at 1e9) (fly 0.02 {}))
        late  (assoc cfg :called-first 0.0)]
    (is (string? (ordered (ready) {:do "wake"})) "not in the first seconds")
    (is (:error (storm/command late (ready) {:do "wake" :x 0.1 :y 0.5})) "nor where there's no clump")
    (let [{g :game} (storm/command late (ready) {:do "wake" :x 0.5 :y 0.1})]
      (is (= [:waking] (map :mood (:hunters g))))
      (is (:error (storm/command late g {:do "wake"})) "nor two at once"))))

(deftest a-lure-draws-loose-cells
  (let [g     (assoc (cells-at! (playing 2) 1 0.2 0.2) :script [])
        lured (ordered g {:do "lure" :x 0.1 :y 0.1})
        g     (fly lured 2 {})]
    (is (< (aget ^doubles (:xs (:world g)) 0) 0.17))
    (is (nil? (:lure (fly g (:lure-seconds cfg) {}))) "for a while")))

(deftest hunters-do-as-they-are-told
  (let [stalking #(fly (hunter 24 0.5 0.05) (+ (:wake cfg) 0.1) {})
        told     (fn [order] (ordered (stalking) (assoc order :do "hunter")))]
    (testing "falling back"
      (let [g (assoc-in (told {:how "retreat"}) [:ship :y] 0.4)]
        (is (> (to-ship (fly g 0.4 {})) (to-ship g)))))
    (testing "guarding a spot"
      (let [{:keys [x y]} (first (:hunters (fly (told {:how "guard" :x 0.8 :y 0.05}) 4 {})))]
        (is (< (Math/abs (- x 0.8)) 0.05))
        (is (< (Math/abs (- y 0.05)) 0.05))))
    (testing "flanking comes round to the side asked for"
      (let [g (first (drop-while #(= :stalk (:mood (first (:hunters %))))
                                 (iterate #(fly % 0.02 {}) (told {:how "flank" :side "right"}))))]
        (is (= :coil (:mood (first (:hunters g)))))
        (is (> (:x (first (:hunters g))) 0.6) "the ship points up, so its right is x's way")))
    (testing "a strike still coils first, then it hunts as it likes"
      (let [g (told {:how "strike"})]
        (is (= [:stalk :coil :lunge :spent] (take 4 (moods g 5))))
        (is (nil? (:order (first (:hunters (fly g 4 {}))))))))
    (testing "leading goes for where the ship will be"
      (let [across (fn [order] (-> (iterate #(fly % 0.02 {}) (assoc-in (told order) [:ship :vx] 0.3))
                                   (->> (drop-while #(not= :lunge (:mood (first (:hunters %))))))
                                   first :hunters first :dir first))]
        (is (> (across {:how "strike" :lead true}) (across {:how "strike"})))))))

(deftest a-snapshot-is-plain-and-small
  (let [s (storm/snapshot cfg (fly (hunter 24 0.5 0.05) 1 {}) false)]
    (is (= "playing" (:phase s)))
    (is (= 24 (count (:xs s)) (count (:ys s)) (count (:types s)) (count (:charged s))))
    (is (every? integer? (concat (:xs s) (:ys s))))
    (is (= [{:id 1 :mood "waking" :order "hunt"}] (map #(select-keys % [:id :mood :order]) (:hunters s))))))

(deftest the-dish-never-stays-empty
  (let [g   (assoc (cells-at! (playing 5) 3 0.1 0.1) :script [])
        run (fn [g secs] (reduce (fn [g _] (storm/advance storm/cfg g {})) g (range (Math/round (/ secs (:dt cfg))))))
        g'  (run g 1.0)]
    (is (= (+ 3 (:trickle cfg)) (sim/live-count (:world g'))) "a few at a time")
    (is (<= (:sparse storm/cfg) (sim/live-count (:world (run g 12.0))) (+ (:sparse storm/cfg) (:trickle cfg)))
        "until there are enough")))

(deftest later-spells-bring-more
  (let [arrivals (fn [t]
                   (let [g (assoc (cells-at! (playing 5) 3 0.1 0.1) :script [])]
                     (aset ^doubles (:clock (:world g)) 0 (double t))
                     (sim/live-count (:world (fly (storm/call-weather cfg g :boulders :e) (+ (:warning cfg) 0.1) {})))))]
    (is (> (arrivals 120) (* 1.5 (arrivals 5))))))

(defn- pack!
  "Game `g` with `m` more cells in a clump at x, y, awake as another hunter."
  [g m x y]
  (let [{:keys [xs ys n energy nbrs pack] :as world} (:world g)
        from (sim/live-count world)]
    (aset ^ints n 0 (int (+ from m)))
    (dotimes [j m]
      (let [i (+ from j) a (* 2.4 j) r (* 0.035 (Math/sqrt (/ (+ j 0.5) m)))]
        (aset ^doubles energy i 1.0)
        (aset ^ints nbrs i (int 20))
        (aset ^doubles pack i 0.0)
        (aset ^doubles xs i (double (+ x (* r (Math/cos a)))))
        (aset ^doubles ys i (double (+ y (* r (Math/sin a)))))))
    (storm/wake-hunter cfg g [x y])))

(deftest hunters-take-turns
  (let [two   #(pack! (hunter 24 0.2 0.5) 24 0.8 0.5)
        moods (->> (iterate #(fly % 0.02 {}) (assoc (two) :health 1e6))
                   (take 600)
                   (map #(map :mood (:hunters %))))]
    (is (= 2 (count (first moods))))
    (is (some #(some #{:lunge} %) moods))
    (is (every? #(<= (count (filter #{:coil :lunge} %)) 1) moods) "never two at once")
    (testing "even when all are told to strike"
      (let [g (ordered (fly (two) (+ (:wake cfg) 0.1) {}) {:do "hunter" :how "strike"})
            moods (->> (iterate #(fly % 0.02 {}) (assoc g :health 1e6)) (take 300) (map #(map :mood (:hunters %))))]
        (is (every? #(<= (count (filter #{:coil :lunge} %)) 1) moods))))))

(deftest a-hunter-can-wake-with-orders
  (let [late  (assoc cfg :called-first 0.0)
        ready (-> (clump! (playing 2) 24 0.5 0.05) (assoc :script [] :hunter-at 1e9) (fly 0.02 {}))
        woken (fn [order] (storm/command late (-> (clump! (playing 2) 24 0.5 0.05) (assoc :script [] :hunter-at 1e9) (fly 0.02 {}))
                                         (assoc order :do "wake")))]
    (is (nil? (:order (first (:hunters (:game (storm/command late ready {:do "wake"})))))))
    (is (= [:flank :right true] ((juxt :how :side :lead?) (:order (first (:hunters (:game (woken {:how "flank" :side "right" :lead true}))))))))
    (is (< (Math/abs (- 0.5 (:x (:order (first (:hunters (:game (woken {:how "guard"})))))))) 0.05) "it guards where it woke")
    (is (:error (woken {:how "dance"})))))

(defn- echoing
  "A game with nothing in it but the ship's echo, formed."
  []
  (let [late (assoc cfg :echo-first 0.0 :clear 0.05)
        g    (assoc (clump! (playing 2) 40 0.5 0.08) :script [] :hunter-at 1e9)]
    (-> (:game (storm/command late g {:do "echo"}))
        (fly (+ (:echo-forms cfg) 0.1) {:thrust 1 :move 0.0})
        (assoc :health (:health cfg)))))

(defn- echo-gap [{{:keys [dx dy]} :echo}] (Math/sqrt (+ (* dx dx) (* dy dy))))

(deftest an-echo-is-refused-when-it-cannot-be
  (is (:error (storm/command cfg (playing 2) {:do "echo"})) "too soon")
  (let [late (assoc cfg :echo-first 0.0)]
    (is (:error (storm/command late (cells-at! (playing 2) 5 0.1 0.1) {:do "echo"})) "too few cells")
    (is (:error (storm/command late (echoing) {:do "echo"})) "one at a time")))

(deftest an-echo-flies-as-the-ship-does
  (let [g (echoing)
        d (echo-gap g)
        g (fly g 2 {:thrust 1 :move 1.0 :aim 1.0})]
    (is (>= (echo-gap g) (- d 0.01)) "it keeps off while the ship flies")
    (is (< (Math/abs (- 1.0 (:heading (:echo g)))) 0.1) "and points as it points")
    (is (zero? (- (:health cfg) (:health g))))))

(deftest an-echo-comes-for-a-ship-that-stands-still
  (let [g  (assoc-in (assoc-in (echoing) [:ship :vx] 0.0) [:ship :vy] 0.0)
        g1 (fly g 1.5 {})
        g2 (fly g1 5 {})]
    (is (< (echo-gap g1) (- (echo-gap g) 0.15)))
    (is (nil? (:echo g2)) "it breaks up once it's there")
    (is (every? #(zero? (aget ^doubles (:pack (:world g2)) %)) (range (sim/live-count (:world g2)))) "and lets its cells go")
    (is (< 60.0 (:health g2) (:health cfg)) "having hurt a little")))

(deftest an-echo-can-be-shot
  (let [g (echoing)]
    (dotimes [i 40] (aset ^doubles (:charged (:world g)) i 1.0))
    (let [score (:score g) g (fly g 0.3 {})]
      (is (nil? (:echo g)))
      (is (> (:score g) (+ score (:echo-points cfg)))))))

(deftest an-echo-throws-everything-clear-as-it-bursts
  (let [g     (assoc-in (assoc-in (echoing) [:ship :vx] 0.0) [:ship :vy] 0.0)
        g     (first (drop-while :echo (iterate #(fly % 0.02 {}) g)))
        world (:world g)
        near  (fn [r] (count (filter #(< (Math/sqrt (+ (Math/pow (sim/wrap-delta (- (aget ^doubles (:xs world) %) (:x (:ship g)))) 2)
                                                       (Math/pow (sim/wrap-delta (- (aget ^doubles (:ys world) %) (:y (:ship g)))) 2)))
                                         r)
                                     (range (sim/live-count world)))))
        before (near 0.08)
        hull   (:health g)
        dazed  (count (filter #(> (aget ^doubles (:dazed world) %) (+ (storm/clock g) 2.0)) (range (sim/live-count world))))]
    (is (<= (:echo-slots cfg) dazed) "none of its cells can sting for a while")
    (let [g (fly g 0.4 {})]
      (is (< (near 0.08) (/ before 2)) "and they leave a gap")
      (is (<= hull (:health g)) "so it does no more harm"))))

(ns gensymbiosis.cells.bench-test
  "The bench's pieces: repeatable runs, levers and gauges."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.gauges :as gauges]
            [gensymbiosis.cells.levers :as levers]
            [gensymbiosis.cells.sim :as sim]))

(def cfg config/bench)
(def g [config/bench-start])
(def scent [[0.3 0.4 1.0]])

(defn- close? [a b] (< (Math/abs (double (- a b))) 1e-9))

(deftest the-same-seed-makes-the-same-dish
  (let [a (sim/make-world cfg g 11)
        b (sim/make-world cfg g 11)
        c (sim/make-world cfg g 12)]
    (dotimes [_ 100] (sim/step! a cfg g scent) (sim/step! b cfg g scent) (sim/step! c cfg g scent))
    (is (sim/same-state? a b))
    (is (not (sim/same-state? a c)))))

(deftest a-restored-snapshot-replays-exactly
  (let [w (sim/make-world cfg g 3)]
    (dotimes [_ 50] (sim/step! w cfg g scent))
    (let [snap (sim/snapshot w)]
      (dotimes [_ 200] (sim/step! w cfg g scent))
      (let [after (sim/snapshot w)]
        (is (not (sim/same-state? after snap)) "the run moved on")
        (sim/restore! w snap)
        (is (sim/same-state? w snap) "restoring brings it back")
        (dotimes [_ 200] (sim/step! w cfg g scent))
        (is (sim/same-state? w after) "and the rerun lands in the same place, bit for bit")
        (testing "a hair's breadth changes the rerun"
          (sim/restore! w snap)
          (aset ^doubles (:xs w) 0 (+ 1e-6 (aget ^doubles (:xs w) 0)))
          (dotimes [_ 200] (sim/step! w cfg g scent))
          (is (not (sim/same-state? w after))))))))

(deftest the-random-numbers-are-in-range
  (let [w (sim/make-world cfg g 5)
        xs (repeatedly 2000 #(sim/rand! w))]
    (is (every? #(and (<= 0.0 %) (< % 1.0)) xs))
    (is (< 0.45 (/ (reduce + xs) 2000) 0.55))))

(deftest levers-read-and-set
  (let [g0 config/bench-start]
    (doseq [lever [[:row 0] [:row 2] [:col 1] [:self 1] [:cohesion] [:spread] [:chase] [:cell 1 2]]]
      (let [g1 (levers/set-lever g0 lever 0.3)]
        (is (close? 0.3 (levers/read-lever g1 lever)) (str lever))))
    (testing "cohesion keeps the overall pull"
      (let [g1 (levers/set-lever g0 [:cohesion] 0.4)]
        (is (close? (levers/read-lever g0 [:spread]) (levers/read-lever g1 [:spread])))))
    (testing "a row lever leaves the other rows alone"
      (let [g1 (levers/set-lever g0 [:row 0] 0.5)]
        (is (= (rest (:within g0)) (rest (:within g1))))))
    (testing "self moves only its own square of the diagonal"
      (let [g1 (levers/set-lever g0 [:self 1] 0.9)]
        (is (= 0.9 (get-in g1 [:within 1 1])))
        (is (= (assoc-in (:within g0) [1 1] 0.9) (:within g1)))))
    (testing "chase makes the matrix lopsided"
      (let [m (:within (levers/set-lever g0 [:chase] 0.4))]
        (is (> (get-in m [0 1]) (get-in m [1 0])))))
    (testing "values stay in range"
      (is (every? #(<= -1.0 % 1.0) (flatten (:within (levers/set-lever g0 [:spread] -5)))))))
  (testing "small changes are nearly free, big ones cost more than their size"
    (is (< (levers/cost cfg 0.05) 0.1))
    (is (> (levers/cost cfg 1.0) (* 2 (levers/cost cfg 0.5))))))

(deftest gauges-read-a-dish
  (let [w (sim/make-world cfg g 9)]
    (dotimes [_ 300] (sim/step! w cfg g))
    (let [r (gauges/read-dish w cfg)]
      (is (= (sim/live-count w) (:n r) (reduce + (:occ r))))
      (is (<= 0.0 (:order r) 1.0))
      (is (<= 0.0 (:clumping r) 1.0))
      (is (<= 0 (:colonies r)))))
  (testing "order: an even spread is 0, one spot is 1"
    (is (close? 0.0 (gauges/order [5 5 5 5])))
    (is (close? 1.0 (gauges/order [20 0 0 0]))))
  (testing "divergence: same is 0, apart is 1"
    (is (close? 0.0 (gauges/divergence [1 2 3] [2 4 6])))
    (is (close? 1.0 (gauges/divergence [4 0] [0 4])))))

(deftest counts-per-type
  (let [w (sim/make-world cfg g 4)
        r (gauges/read-dish w cfg)]
    (is (= 3 (count (:per-type r))))
    (is (= (sim/live-count w) (reduce + (:per-type r))))))

(deftest colonies-find-groups
  (let [w (sim/make-world (assoc cfg :start-per-side 12) g 1)]
    ;; two tight groups of six far apart
    (dotimes [i 12]
      (aset ^doubles (:xs w) i (+ (if (< i 6) 0.3 0.7) (* 0.005 (mod i 6))))
      (aset ^doubles (:ys w) i 0.5))
    (let [cs (sim/colonies w cfg)]
      (is (= [6 6] (mapv :n cs))))))

(defn- run-secs [w genome secs]
  (dotimes [_ (int (/ secs (:dt cfg)))] (sim/step! w cfg [genome]))
  w)

(defn- goal [id] (first (filter #(= id (:id %)) gauges/goals)))

(deftest the-starting-mist-isnt-stuck-together
  (let [w (run-secs (sim/make-world cfg g 7) config/bench-start 5)
        r (gauges/read-dish w cfg)]
    (is (not ((:test (goal :stick)) r cfg))
        (str "a mist has order " (:order r)))
    (testing "liking everyone gathers it into clumps"
      (let [g1 (reduce #(levers/set-lever %1 [:row %2] 0.3) config/bench-start (range 3))
            r1 (gauges/read-dish (run-secs w g1 8) cfg)]
        (is ((:test (goal :stick)) r1 cfg) (str "order " (:order r1)))))))

(deftest a-planted-patch-stays-put-and-counts-alone
  (let [w (run-secs (sim/make-world cfg g 7) config/bench-start 2)
        [x y] (sim/patch-spot w cfg)]
    (sim/plant-patch! w cfg x y)
    (is (sim/patch? w cfg 0))
    (is (not (sim/patch? w cfg 1)))
    (run-secs w config/bench-start 3)
    (is (close? x (aget ^doubles (get-in w [:food :xs]) 0)) "it doesn't wander")
    (is (<= (aget ^doubles (get-in w [:food :stock]) 0) (:patch-stock cfg)))
    (testing "on food counts only the patch while it's planted"
      (let [fx (get-in w [:food :xs]) fy (get-in w [:food :ys])]
        ;; move the other sources far from every cell's reach of the patch
        (doseq [f [1 2]] (aset ^doubles fx f x) (aset ^doubles fy f y))
        (let [a (gauges/at-food w cfg)]
          (doseq [f [1 2]] (aset ^doubles fx f 0.5) (aset ^doubles fy f 0.5))
          (is (close? a (gauges/at-food w cfg))))))
    (testing "and goes back to an ordinary source when released"
      (sim/release-patch! w cfg)
      (is (not (sim/patch? w cfg 0))))))

(deftest a-colony-on-the-wall-isnt-spinning
  (let [w   (sim/make-world cfg g 7)
        {:keys [xs ys vxs vys]} w
        put (fn [cx cy rr n]
              ;; a ring of cells round cx, cy turning anticlockwise
              (aset ^ints (:n w) 0 (int n))
              (dotimes [i n]
                (let [a (* 2 Math/PI (/ i n))]
                  (aset ^doubles xs i (+ cx (* rr (Math/cos a))))
                  (aset ^doubles ys i (+ cy (* rr (Math/sin a))))
                  (aset ^doubles vxs i (* -0.02 (Math/sin a)))
                  (aset ^doubles vys i (* 0.02 (Math/cos a))))))]
    (put 0.5 0.5 0.06 40)
    (is (:spinning (gauges/read-dish w cfg)) "in the middle it counts")
    ;; close enough together to be one colony all the way round
    (put 0.5 0.5 0.45 160)
    (is (= 1 (:colonies (gauges/read-dish w cfg))))
    (is (not (:spinning (gauges/read-dish w cfg))) "laps round the wall don't")))

(deftest adding-and-transmuting-cells
  (let [w  (sim/make-world cfg g 9)
        n0 (sim/live-count w)
        c0 (gauges/type-counts w cfg)]
    (testing "add drops new cells of one colour where you tap"
      (is (= 8 (sim/add-cells! w cfg g 1 0.5 0.5 8 0.04)))
      (is (= (+ n0 8) (sim/live-count w)))
      (is (= (update c0 1 + 8) (gauges/type-counts w cfg)))
      (let [i (dec (sim/live-count w))]
        (is (< (Math/hypot (- (aget ^doubles (:xs w) i) 0.5) (- (aget ^doubles (:ys w) i) 0.5)) 0.0401))))
    (testing "but never past the side's cap"
      (let [room (- (:side-cap cfg) (sim/live-count w))]
        (is (= room (sim/add-cells! w cfg g 0 0.5 0.5 (+ room 50) 0.04)))
        (is (zero? (sim/add-cells! w cfg g 0 0.5 0.5 5 0.04)))))
    (testing "transmute turns the nearest other-coloured cells"
      (let [before (gauges/type-counts w cfg)
            k      (sim/transmute! w cfg g 2 0.5 0.5 8 0.1)]
        (is (<= 1 k 8))
        (is (= (+ (nth before 2) k) (nth (gauges/type-counts w cfg) 2)))
        (is (= (reduce + before) (reduce + (gauges/type-counts w cfg))) "no cells made or lost")))
    (testing "both are deterministic"
      (let [a (sim/make-world cfg g 4) b (sim/make-world cfg g 4)]
        (doseq [x [a b]]
          (sim/add-cells! x cfg g 0 0.4 0.4 6 0.05)
          (sim/transmute! x cfg g 1 0.4 0.4 6 0.1)
          (dotimes [_ 50] (sim/step! x cfg g)))
        (is (sim/same-state? a b))))))

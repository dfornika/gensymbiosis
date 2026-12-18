(ns gensymbiosis.contest-test
  "The Replicator, the Command Deck and crowds."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.contest :as contest]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.life.station :as station]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- bury [s h cause] (update s :buried (fnil conj []) [(:id h) cause]))

(defn- steps [s n] (reduce (fn [s _] (battle/step s bury)) s (range n)))

(defn- bot [s id parts faction pos]
  (-> (first (vals (:hosts s)))
      (assoc :id id :faction faction :pos pos :vel [0.0 0.0] :traits {:parts parts} :energy 30.0)
      (dissoc :hp)))

(deftest the-command-deck-is-taken-by-standing-on-it-alone
  (let [take-s (get-in contest/config [:deck :take-s])
        run    (fn [deck on n] (reduce (fn [d t] (contest/deck-second d on t)) deck (range n)))]
    (testing "a side alone there with enough robots takes it in time"
      (is (= {:claim "marsh" :progress 10} (run {} {"marsh" 3} 10)))
      (is (= "marsh" (:holder (run {} {"marsh" 3} take-s))))
      (is (nil? (:claim (run {} {"marsh" 3} take-s)))))
    (testing "too few, contested, or nobody: no progress, and a claim fades"
      (is (= {} (run {} {"marsh" 2} take-s)))
      (is (= {} (run {} {"marsh" 5 "dunes" 1} take-s)))
      (is (= {:claim "marsh" :progress 6} (run (run {} {"marsh" 3} 10) {} 4))))
    (testing "the station's robots and the rebels can't take it"
      (is (= {} (run {} {"home" 9} take-s)))
      (is (= {} (run {} {"rebels" 9} take-s))))
    (testing "strong stay strong: the holder keeps it with nobody there, until another side takes it"
      (let [held (run {} {"marsh" 3} take-s)]
        (is (= "marsh" (:holder (run held {} 500))))
        (is (= "dunes" (:holder (run held {"dunes" 4} take-s))))))))

(deftest the-station-keeps-its-command-deck
  (let [s0   (assoc (world/seeded) :hosts {})
        deck (station/room-centre :command)
        s    (reduce (fn [s i] (assoc-in s [:hosts (str "h" i)] (bot (world/seeded) (str "h" i) [] "dunes" deck)))
                     s0 (range 1 5))
        take-s (get-in contest/config [:deck :take-s])
        end  (steps s (* 10 (+ take-s 2)))]
    (is (= "dunes" (get-in end [:deck :holder])) "four dunes robots alone on the deck take it")
    (is (= "dunes" (contest/holder end)))
    (is (= (contest/day-of (quot (System/currentTimeMillis) 1000)) (get-in end [:deck :day])))
    (is (<= 1 (get-in end [:deck :held "dunes"] 0) 3) "a holder starts counting its time")))

(deftest the-leaderboard-counts-time-held-and-starts-again-each-day
  (let [at    (fn [d h m s] (.toEpochSecond (java.time.ZonedDateTime/of 2026 12 d h m s 0
                                                                   (java.time.ZoneId/of (get-in contest/config [:board :zone])))))
        noon  (at 18 12 0 0)
        late  (at 18 23 59 58)
        next  (+ late 5)
        d0    (contest/hold-second {} noon)]
    (is (= "2026-12-18" (contest/day-of noon) (:day d0)))
    (is (= {} (:held d0)) "nobody holds it, nobody counts")
    (let [d (reduce (fn [d t] (contest/hold-second d t)) (assoc d0 :holder "marsh") (range noon (+ noon 90)))
          d (reduce (fn [d t] (contest/hold-second d t)) (assoc d :holder "dunes") (range noon (+ noon 30)))]
      (is (= {"marsh" 90 "dunes" 30} (:held d)))
      (is (= [["marsh" 90] ["dunes" 30]] (contest/board (:held d))))
      (let [d (contest/hold-second (contest/hold-second d late) next)]
        (is (= "2026-12-19" (:day d)))
        (is (= {"dunes" 1} (:held d)) "midnight starts everyone again")))))

(deftest a-planet-replicator-can-be-shot-down
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {})
        s1  (battle/step s0 bury)]
    (testing "a planet has one in its middle, its own side's"
      (is (= {:kind :replicator :faction "marsh" :pos [0.5 0.5]}
             (select-keys (get-in s1 [:builds "rep"]) [:kind :faction :pos])))
      (is (= 2 (nth (first (:builds (battle/snapshot s1 []))) 3)) "it shows as kind 2")
      (is (nil? (get-in (battle/step (assoc (world/seeded) :hosts {}) bury) [:builds "rep"])) "the station has none")
      (is (= "kind" (second (battle/build s1 "marsh" :replicator [0.3 0.3]))) "nobody builds one")
      (is (some? (get-in (battle/unbuild s1 "marsh" "rep") [:builds "rep"])) "nor takes it down"))
    (testing "shot down, it's gone a while: no production, then it's back"
      (let [them (bot (world/seeded) "h9" [:dish :dish :wheel] "dunes" [0.6 0.5])
            s    (-> s1 (assoc-in [:builds "rep" :hp] 5.0) (assoc-in [:hosts "h9"] them))
            down (steps s 60)
            back (get-in contest/config [:replicator :down-s])]
        (is (nil? (get-in down [:builds "rep"])))
        (is (battle/replicator-down? down))
        (is (< (- back 7) (battle/replicator-back-in down) (inc back)))
        (is (= [(battle/replicator-back-in down) back] (:rep-down (battle/snapshot down []))))
        (let [ticked (-> down (assoc-in [:params :production] 600) (assoc-in [:params :min-hosts] 20)
                         (assoc-in [:params :max-age] 100000) world/step world/step world/step)]
          (is (not-any? #(and (= "marsh" (:faction %)) (nil? (:parent %))) (vals (:hosts ticked)))
              "no new marsh robots while it's down"))
        (let [later (-> down (update :hosts dissoc "h9") (assoc :frame (:replicator-back down)) (battle/step bury))]
          (is (= (get-in contest/config [:replicator :hp]) (get-in later [:builds "rep" :hp])) "rebuilt whole")
          (is (not (battle/replicator-down? later))))))))

(deftest crowds-spread-viruses
  (testing "nothing below a few neighbours, more with more, capped, doubled on the deck"
    (let [{:keys [free most]} (:crowd contest/config)]
      (is (zero? (world/crowd-chance free false)))
      (is (< (world/crowd-chance (+ free 2) false) (world/crowd-chance (+ free 6) false)))
      (is (= most (world/crowd-chance 1000 false)))
      (is (= (* 2 (world/crowd-chance 6 false)) (world/crowd-chance 6 true)))))
  (testing "a packed room catches a virus far more than a spread-out one"
    (let [base (world/seeded)
          other (get-in base [:hosts (first (keys (:hosts base)))])
          ;; An infected robot whose virus can get into the others.
          fits? (fn [st h] (let [inf (:infection h)
                                 v   (#'world/read-organism st (assoc (#'world/new-virus (:genes inf) :hue (:virus-hue inf)
                                                                                          :macros (:macros inf))
                                                                     :id (:virus inf)))]
                             (#'world/binds? (:params st) other v)))
          sick (some (fn [st] (first (filter #(and (:infection %) (:genes (:infection %)) (fits? st %)) (vals (:hosts st)))))
                     (take 400 (iterate world/step base)))]
      (is sick "a seeded world has an infected robot to start from")
      (when sick
        (let [n     24
              crowd (fn [spread]
                      (let [s (assoc base :hosts {} :viruses {})
                            s (assoc-in s [:hosts "h0"] (assoc sick :id "h0" :pos [0.5 0.5] :state :I))
                            s (reduce (fn [s i]
                                        (assoc-in s [:hosts (str "h" i)]
                                                  (-> (get-in base [:hosts (first (keys (:hosts base)))])
                                                      (assoc :id (str "h" i) :state :S :faction "home"
                                                             :pos [(+ 0.5 (* spread (- (mod i 5) 2))) (+ 0.5 (* spread (- (quot i 5) 2)))])
                                                      (dissoc :infection :provirus))))
                                      s (range 1 n))
                            s (update s :params assoc :recovery 0.0 :contact 0.0 :max-age 100000 :min-hosts 0 :infected-cost 0.0)]
                        (:crowded (nth (iterate world/step s) 40) 0)))]
          (let [packed (crowd 0.004) apart (crowd 0.2)]
            (is (pos? packed))
            (is (> packed apart) (str packed " packed, " apart " apart"))))))))

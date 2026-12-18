(ns gensymbiosis.battle-test
  "The robots of a world moving and fighting."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.contest :as contest]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- bury [s h cause] (update s :buried (fnil conj []) [(:id h) cause]))

(defn- steps [s n] (reduce (fn [s _] (battle/step s bury)) s (range n)))

(defn- with-parts
  "A seeded robot whose parts are `parts` (its genome is a starter's, so
  only the parts and faction matter here)."
  [s parts faction pos]
  (-> (first (vals (:hosts s)))
      (assoc :faction faction :pos pos :vel [0.0 0.0] :traits {:parts parts})
      (dissoc :hp)))

(deftest robots-get-a-place-and-keep-to-the-floor
  (let [s (steps (world/seeded) 50)]
    (is (every? :pos (vals (:hosts s))))
    (is (every? (fn [{[x y] :pos}] (station/walkable? x y)) (vals (:hosts s)))
        "on the station, nobody walks through walls")
    (is (= 50 (:frame s)))))

(deftest weapons-come-from-parts
  (is (= 2 (:lasers (battle/kit [:dish :dish :wheel]))))
  (is (= 1 (:arms (battle/kit [:arm]))))
  (is (= 0.5 (:armour (battle/kit [:panel :panel]))))
  (is (= 0.6 (:armour (battle/kit [:panel :panel :panel :panel]))) "armour tops out")
  (is (> (:max-hp (battle/kit [:tank])) (:max-hp (battle/kit []))))
  (is (> (:range (battle/kit [:dish :antenna])) (:range (battle/kit [:dish]))))
  (is (> (:speed (battle/kit [:wheel])) (:speed (battle/kit [])))))

(deftest enemies-fight-and-leave-wrecks
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {})
        a   (assoc (with-parts (world/seeded) [:dish :dish :tank :wheel] "marsh" [0.45 0.3]) :id "h1" :energy 5.0)
        b   (assoc (with-parts (world/seeded) [] "highlands" [0.55 0.3]) :id "h2")
        s   (-> s0 (assoc-in [:hosts "h1"] a) (assoc-in [:hosts "h2"] b))
        end (reduce (fn [s _] (if (get-in s [:hosts "h2"]) (battle/step s bury) (reduced s))) s (range 400))]
    (is (nil? (get-in end [:hosts "h2"])) "the unarmed robot is shot to nothing")
    (is (some? (get-in end [:hosts "h1"])))
    (is (= [["h2" "destroyed by a marsh robot"]] (:buried end)))
    (is (= 1 (count (get-in end [:events :wrecks]))))
    (is (seq (get-in end [:events :shots])) "lasers fired")
    (is (> (get-in end [:hosts "h1" :energy]) 5.0) "the winner loots the wreck")))

(deftest friends-dont-shoot-each-other
  (let [s0 (assoc (world/seeded) :faction "marsh" :hosts {})
        s  (reduce (fn [s i]
                     (assoc-in s [:hosts (str "h" i)]
                               (assoc (with-parts (world/seeded) [:dish :arm] "marsh" [(+ 0.4 (* 0.02 i)) 0.5])
                                      :id (str "h" i))))
                   s0 (range 6))
        end (steps s 100)]
    (is (= 6 (count (:hosts end))))
    (is (empty? (get-in end [:events :shots])))))

(deftest robots-walk-out-through-gates
  (let [s0 (-> (world/seeded) (assoc :faction "marsh" :hosts {}))
        h  (assoc (with-parts (world/seeded) [:wheel] "marsh" [0.5 0.5]) :id "h1")
        s  (-> s0 (assoc-in [:hosts "h1"] h) (battle/send-to-gate "home"))
        end (reduce (fn [s _] (if (seq (:departures s)) (reduced s) (battle/step s bury))) s (range 600))
        [end gone] (battle/take-departures end)]
    (is (= "home" (:exit (get-in s [:hosts "h1"]))))
    (is (= ["h1"] (mapv :id gone)))
    (is (empty? (:hosts end)))
    (is (nil? (:departures end)))))

(deftest a-virus-can-break-a-weapon-gene
  (let [s     (world/seeded)
        h     (first (filter #(some #{:dish} (get-in % [:traits :parts])) (vals (:hosts s))))
        v     (first (vals (:viruses s)))
        sites (world/weapon-sites s (:genome h))
        g     (dna/splice (:genome h) (:genome v) (first sites))
        sick  (world/read-organism s (assoc h :genome g))
        well  (world/read-organism s (assoc h :genome (dna/excise g (:genome v))))]
    (is (seq sites))
    (is (not-any? #{:dish} (get-in sick [:traits :parts])) "the dish is gone while the virus is in")
    (is (some #{:dish} (get-in well [:traits :parts])) "and back once it's cut out")))

(deftest knockout-infections-disarm
  (let [s   (-> (world/seeded) (assoc-in [:params :knockout] 1.0) (assoc-in [:params :contact] 1.0)
                (assoc-in [:params :cross-immunity] 2.0))
        armed (fn [s] (count (filter #(some #{:dish :arm} (get-in % [:traits :parts]))
                                     (filter :infection (vals (:hosts s))))))
        s'  (world/step s)]
    (is (pos? (count (filter :infection (vals (:hosts s'))))) "some got infected")
    (is (zero? (armed s')) "and no infected robot still has its weapon")))

(deftest snapshots-are-compact
  (let [s    (steps (world/seeded) 5)
        [rs known] (battle/looks-to-send s {})
        snap (battle/snapshot s rs)]
    (is (= (* 4 (count (:hosts s))) (count (:robots snap))))
    (is (every? int? (:robots snap)))
    (is (= (count (:hosts s)) (count (:looks snap))) "a page that knows nobody gets every look")
    (is (every? #(contains? % :parts) (:looks snap)))
    (let [[again _] (battle/looks-to-send (update s :frame inc) known)]
      (is (< (count again) (count (:hosts s))) "then only a tenth or so"))))

(deftest robots-keep-their-faction-through-gates
  (let [es (environments/create (world/create))]
    (environments/define! es environments/home environments/home-source)
    (environments/define! es "marsh" "(def params {})")
    (environments/link! es environments/home "marsh" 1.0)
    (let [home (environments/world-of es environments/home)
          marsh (environments/world-of es "marsh")
          h    (first (vals (:hosts (world/state home))))]
      (is (= "home" (:faction h)))
      (let [m (first (vals (:hosts (world/state marsh))))]
        (is (= "marsh" (:faction m)))
        ;; A marsh robot that reached its gate to the station goes through
        ;; on the next round.
        (swap! (:state marsh) (fn [s] (-> s (update :hosts dissoc (:id m)) (assoc :departures [(assoc m :exit "home")]))))
        (with-redefs [rng/rand (constantly 0.99)]
          (environments/migrate-once! es))
        (let [there (get-in (world/state home) [:hosts (:id m)])]
          (is (some? there))
          (is (= "marsh" (:faction there)) "an invader keeps its faction")
          (is (= "marsh" (:entry there)) "and comes in by its side's gate from marsh")))
      (testing "a robot of a side with no gate there is turned back"
        (swap! (:state home) (fn [s] (-> s (update :hosts dissoc (:id h)) (assoc :departures [(assoc h :exit "marsh")]))))
        (with-redefs [rng/rand (constantly 0.99)]
          (environments/migrate-once! es))
        (is (nil? (get-in (world/state marsh) [:hosts (:id h)])))
        (is (= "home" (get-in (world/state home) [:hosts (:id h) :faction])) "it's back on the station"))
      (is (= #{"marsh"} (:gates (world/state home)))))))

(deftest rebels-come-in-while-supplies-last
  (let [s  (-> (world/seeded) (assoc-in [:params :rebels] 6) (assoc-in [:params :rebel-supply] 4)
               (assoc-in [:params :rebel-refill] 0))
        s' (nth (iterate world/step s) 5)
        rebels (filter world/rebel? (vals (:hosts s')))]
    (is (<= 1 (count rebels) 4) "no more than the supplies allow")
    (is (every? #(= "rebels" (:entry %)) rebels) "in by the rebels' gate")
    (is (< (:rebel-supply s') 1))))

(deftest factions-stop-growing-at-the-cap
  (let [s  (-> (world/seeded) (assoc-in [:params :faction-cap] 10) (assoc-in [:params :divide-at] 0)
               (assoc-in [:params :max-age] 100000))
        s' (nth (iterate world/step s) 30)]
    (is (<= (count (:hosts s')) 26) "the 24 starters, no more than spawned, can't divide past 10")))

(deftest the-station-makes-no-robots-of-its-own
  (let [s  (-> (world/seeded) (assoc-in [:params :divide-at] 0) (assoc-in [:params :max-age] 100000)
               (assoc-in [:params :min-hosts] 0) (assoc-in [:params :own-divide] 0))
        ;; Half its robots are visitors from a planet.
        s  (update s :hosts (fn [hs] (into {} (map-indexed (fn [i [id h]] [id (cond-> h (odd? i) (assoc :faction "marsh"))]) hs))))
        n  (fn [s f] (count (filter #(= f (:faction % "home")) (vals (:hosts s)))))
        s' (nth (iterate world/step s) 10)]
    (is (<= (n s' "home") (n s "home")) "its own crew don't divide")
    (is (> (n s' "marsh") (n s "marsh")) "visitors from the planets still do")
    (is (> (n (nth (iterate world/step (assoc-in s [:params :own-divide] 1)) 10) "home") (n s "home"))
        "where its own may divide, they do")))

(deftest a-robot-can-be-carried
  (let [s  {:faction "marsh" :frame 5 :params {}
            :hosts {"h1" {:id "h1" :faction "marsh" :pos [0.2 0.2] :vel [0.1 0.0] :hp 20}}}
        s' (battle/carry s "h1" 0.6 0.7 false)]
    (is (= [0.6 0.7] (get-in s' [:hosts "h1" :pos])) "it's where it's held")
    (is (= [0.6 0.7] (get-in (battle/step s' (fn [s _ _] s)) [:hosts "h1" :pos]))
        "and stays there while held")
    (let [put (battle/carry s' "h1" 0.6 0.7 true)]
      (is (not= [0.6 0.7] (get-in (battle/step (assoc-in put [:hosts "h1" :vel] [0.1 0.0]) (fn [s _ _] s))
                                  [:hosts "h1" :pos]))
          "put down, it walks again"))
    (is (= s (battle/carry s "nobody" 0.5 0.5 false)) "an unknown robot changes nothing"))
  (testing "on the station it can't be held over a wall"
    (let [s {:faction "home" :frame 0 :params {}
             :hosts {"h1" {:id "h1" :faction "home" :pos (station/room-centre :command) :vel [0.0 0.0]}}}]
      (is (= (get-in s [:hosts "h1" :pos])
             (get-in (battle/carry s "h1" 0.01 0.01 false) [:hosts "h1" :pos]))))))

(deftest a-robot-put-down-on-a-gate-goes-through
  (let [s  {:faction "marsh" :frame 5 :params {} :gates ["home"]
            :hosts {"h1" {:id "h1" :faction "marsh" :pos [0.5 0.5] :vel [0.0 0.0] :hp 20}}}
        [gx gy] (battle/gate s "home")
        s' (battle/carry s "h1" gx gy true)]
    (is (= "home" (get-in s' [:hosts "h1" :exit])))
    (is (= ["h1"] (map :id (:departures (battle/step s' (fn [s _ _] s))))) "and leaves")))

(deftest the-station-is-bigger-than-a-planet
  (is (= station/size (battle/size-of {:faction "home"})))
  (is (= places/planet-size (battle/size-of {:faction "marsh"})))
  (testing "a lone robot sent to its gate covers less of the station than of a planet"
    (let [s0     (world/seeded)
          robot  (-> (with-parts s0 [:wheel] "home" (station/room-centre :command))
                     (assoc :exit "marsh" :energy 30))
          trip   (fn [faction pos]
                   (let [s (-> s0 (assoc :faction faction :hosts {(:id robot) (assoc robot :faction faction :pos pos)}))
                         [x0 y0] pos
                         [x1 y1] (get-in (steps s 5) [:hosts (:id robot) :pos] pos)]
                     (Math/hypot (- x1 x0) (- y1 y0))))
          home   (trip "home" (station/room-centre :command))
          planet (trip "marsh" [0.5 0.5])]
      (is (pos? home))
      (is (< home planet)))))

(deftest a-side-orders-its-own-robots
  (let [s0   (assoc (world/seeded) :faction "marsh" :hosts {})
        mine (assoc (with-parts (world/seeded) [:dish :wheel] "marsh" [0.2 0.5]) :id "h1" :energy 30.0)
        them (assoc (with-parts (world/seeded) [:dish :wheel] "dunes" [0.8 0.5]) :id "h2" :energy 30.0)
        s    (-> s0 (assoc-in [:hosts "h1"] mine) (assoc-in [:hosts "h2"] them))]
    (testing "only robots of the ordering side take the order"
      (let [[s' n] (battle/order s ["h1" "h2" "nobody"] "marsh" :hold [0.3 0.3])]
        (is (= 1 n))
        (is (= {:mode :hold :to [0.3 0.3]} (get-in s' [:hosts "h1" :order])))
        (is (nil? (get-in s' [:hosts "h2" :order])))
        (is (nil? (get-in (first (battle/order s' ["h1"] "marsh" nil nil)) [:hosts "h1" :order]))
            "let go")))
    (testing "holding with no spot holds where it is"
      (is (= [0.2 0.5] (get-in (first (battle/order s ["h1"] "marsh" :hold nil)) [:hosts "h1" :order :to]))))
    (testing "a robot sent to a spot goes there and stays"
      (let [[s _] (battle/order (update s :hosts dissoc "h2") ["h1"] "marsh" :guard [0.7 0.2])
            end   (steps s 150)
            [x y] (get-in end [:hosts "h1" :pos])]
        (is (< (Math/hypot (* battle/aspect (- x 0.7)) (- y 0.2)) 0.12))))
    (testing "a robot under orders isn't sent off through a gate"
      (let [[s _] (battle/order (update s :hosts dissoc "h2") ["h1"] "marsh" :hold nil)]
        (is (nil? (get-in (battle/send-to-gate s "dunes") [:hosts "h1" :exit])))))
    (testing "hunters go after enemies; holders stay put"
      (let [[hunt _] (battle/order s ["h1"] "marsh" :hunt nil)
            [hold _] (battle/order s ["h1"] "marsh" :hold nil)
            x-of     #(first (get-in (steps % 30) [:hosts "h1" :pos]))]
        (is (> (x-of hunt) 0.3))
        (is (< (x-of hold) 0.25))))))

(deftest the-flywheel-tops-up-the-side-store-that-building-draws-on
  (let [{:keys [rate cap cool-ms]} battle/flywheel
        full (battle/store-cap)
        s0 (assoc (world/seeded) :faction "marsh" :hosts {} :gates [])
        spin (fn [s amount now] (battle/spin s "marsh" "ana" amount now))]
    (testing "a player adds at most what their allowance has saved up"
      (let [[s i] (spin s0 100 0)]
        (is (= rate (:took i)) "a first spin gives one second's worth")
        (is (= rate (battle/battery s "marsh")))
        (let [[s i] (spin s 100 500)]
          (is (= (* 0.5 rate) (:took i)) "half a second later, half a second's worth")
          (is (= (* 1.5 rate) (:battery i))))
        (let [[_ i] (spin s 100 60000)]
          (is (= (* 2 rate) (:took i)) "a long pause saves up at most two seconds' worth"))))
    (testing "after giving the cap, a player's wheel cools; then it's fresh"
      (let [s (reduce (fn [s t] (first (spin s 100 t))) s0 (range 0 60000 1000))
            [_ i] (spin s 1 60500)]
        (is (= cap (battle/battery s "marsh")))
        (is (= "cool" (:why i)))
        (is (pos? (:cool-ms i)))
        (is (= 0.0 (:took (second (battle/spin s "marsh" "ana" 1 61000)))))
        (is (pos? (:took (second (battle/spin s "marsh" "bo" 1 61000)))) "another player's wheel is their own")
        (is (pos? (:took (second (spin s 1 (+ 60000 cool-ms))))) "cooled down, it spins again")))
    (testing "the store holds so much, and only on the side's own world"
      (is (= "full" (:why (second (spin (assoc s0 :battery full) 1 0)))))
      (is (= "world" (:why (second (battle/spin s0 "dunes" "ana" 1 0))))))
    (testing "building takes from the store alone, never from the robots"
      (let [rich (assoc (with-parts (world/seeded) [:wheel] "marsh" [0.2 0.5]) :id "h1" :energy 30.0)
            s    (-> s0 (assoc :battery 25.0) (assoc-in [:hosts "h1"] rich))]
        (is (= 25.0 (battle/spendable s "marsh")) "the robots' own energy isn't spendable")
        (is (= "energy" (second (battle/build s "marsh" :turret [0.5 0.3]))) "a 40 turret is too dear")
        (let [[s' why] (battle/build (assoc s :battery 45.0) "marsh" :turret [0.5 0.3])]
          (is (nil? why))
          (is (= 5.0 (battle/battery s' "marsh")))
          (is (= 30.0 (get-in s' [:hosts "h1" :energy])) "the robot keeps its own"))))))

(deftest robots-at-the-cap-put-what-theyd-divide-with-into-the-store
  (let [rate (get-in gensymbiosis.contest/config [:store :rate])
        per  (* rate 0.5)
        ready (fn [_ id] (assoc (with-parts (world/seeded) [:wheel] "marsh" [0.3 0.5]) :id id :energy 100.0))
        s0   (assoc (world/seeded) :faction "marsh" :hosts {} :gates [] :tick 7)
        bank #'world/bank-surplus]
    (testing "a full planet's ready robot banks at most a tick's share, and the share is shared"
      (let [s (-> s0 (assoc-in [:hosts "a"] (ready s0 "a")) (assoc-in [:hosts "b"] (ready s0 "b")))
            s (bank s (get-in s [:hosts "a"]))
            s (bank s (get-in s [:hosts "b"]))]
        (is (< (Math/abs (- per (battle/battery s "marsh"))) 1e-9))
        (is (< (Math/abs (- (+ 200.0 (- per)) (+ (get-in s [:hosts "a" :energy]) (get-in s [:hosts "b" :energy])))) 1e-9)
            "what went in came out of the robots")
        (let [s (bank (assoc s :tick 8) (get-in s [:hosts "a"]))]
          (is (< (Math/abs (- (* 2 per) (battle/battery s "marsh"))) 1e-9) "next tick, another share"))))
    (testing "never past the cap, nor from a visitor, nor on the station"
      (let [s (-> s0 (assoc :battery (battle/store-cap)) (assoc-in [:hosts "a"] (ready s0 "a")))]
        (is (= (battle/store-cap) (battle/battery (bank s (get-in s [:hosts "a"])) "marsh"))))
      (let [them (assoc (ready s0 "d") :faction "dunes")
            s (assoc-in s0 [:hosts "d"] them)]
        (is (= 0.0 (battle/battery (bank s them) "marsh"))))
      (let [st (assoc s0 :faction "home")
            h  (assoc (ready st "h") :faction "home")]
        (is (= 0.0 (:battery (bank (assoc-in st [:hosts "h"] h) h) 0.0)))))))

(deftest a-side-builds-turrets-and-walls-at-home
  (let [s0    (assoc (world/seeded) :faction "marsh" :hosts {} :gates [])
        rich  (fn [id pos e] (assoc (with-parts (world/seeded) [:wheel] "marsh" pos) :id id :energy e))
        s     (-> s0
                  (assoc-in [:hosts "h1"] (rich "h1" [0.2 0.5] 30.0))
                  (assoc-in [:hosts "h2"] (rich "h2" [0.25 0.5] 25.0))
                  (assoc :battery 51.0))]
    (testing "paid from the side's store"
      (let [[s' why] (battle/build s "marsh" :turret [0.5 0.3])]
        (is (nil? why))
        (is (= 1 (count (:builds s'))))
        (is (= :turret (:kind (first (vals (:builds s'))))))
        (is (= 11.0 (battle/battery s' "marsh")))
        (is (= 51.0 (battle/energy-of s' "marsh")) "the robots keep their own energy")))
    (testing "refused: too poor, someone else's world, on top of another build"
      (is (= "energy" (second (battle/build (assoc s :battery 2.0) "marsh" :turret [0.5 0.3]))))
      (is (= "world" (second (battle/build s "dunes" :wall [0.5 0.3]))))
      (is (= "kind" (second (battle/build s "marsh" :moat [0.5 0.3]))))
      (let [[s' _] (battle/build s "marsh" :wall [0.5 0.3])]
        (is (= "taken" (second (battle/build s' "marsh" :wall [0.501 0.301]))))))
    (testing "a turret shoots an enemy robot that comes in range, and kills it in time"
      (let [[s _] (battle/build s "marsh" :turret [0.5 0.5])
            them  (assoc (with-parts (world/seeded) [] "dunes" [0.6 0.5]) :id "h9" :energy 30.0)
            s     (assoc-in s [:hosts "h9"] them)
            end   (steps s 120)]
        (is (nil? (get-in end [:hosts "h9"])))
        (is (some #(re-find #"marsh turret" (second %)) (:buried end)))))
    (testing "enemy robots attack builds when there's nobody to fight"
      (let [[s _] (battle/build s "marsh" :wall [0.5 0.5])
            s     (-> s (update :hosts dissoc "h1" "h2") (assoc-in [:builds "b1" :hp] 10.0))
            them  (assoc (with-parts (world/seeded) [:dish :dish :wheel] "dunes" [0.62 0.5]) :id "h9" :energy 30.0)
            end   (steps (assoc-in s [:hosts "h9"] them) 100)]
        (is (not-any? #(= :wall (:kind %)) (vals (:builds end))) "worn down and gone")))
    (testing "a wall stops robots walking through it"
      (let [[s _] (battle/build s "marsh" :wall [0.5 0.5])
            inside? (fn [s] (some (fn [h] (< (* (battle/size-of s) (Math/hypot (* battle/aspect (- (first (:pos h)) 0.5)) (- (second (:pos h)) 0.5))) 0.02))
                                  (vals (:hosts s))))
            [s _] (battle/order s ["h1" "h2"] "marsh" :hold [0.8 0.5])]
        (is (not-any? inside? (take 60 (iterate #(battle/step % bury) s))))))
    (testing "taken down by its own side only"
      (let [[s _] (battle/build s "marsh" :wall [0.5 0.5])]
        (is (= 1 (count (:builds (battle/unbuild s "dunes" "b1")))))
        (is (empty? (:builds (battle/unbuild s "marsh" "b1"))))))
    (testing "the pages get builds and how much each side's robots have"
      (let [[s _] (battle/build s "marsh" :wall [0.5 0.5])
            snap  (battle/snapshot s [])]
        (is (= [[1 500 500 1 1 3]] (:builds snap)))
        (is (= {1 51} (:energy snap)))))))

(deftest gates-need-power-to-stay-open
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes"))
        bot (fn [id f pos e] (assoc (with-parts (world/seeded) [:wheel] f pos) :id id :energy e))
        s   (-> s0 (assoc-in [:hosts "h1"] (bot "h1" "marsh" [0.3 0.5] 30.0)) (assoc :battery 30.0))
        s1  (battle/step s bury)]
    (testing "each gate out of a world is a build of its side, full and open"
      (is (= :gate (get-in s1 [:builds "g-dunes" :kind])))
      (is (= "marsh" (get-in s1 [:builds "g-dunes" :faction])))
      (is (battle/gate-open? s1 "dunes"))
      (is (= {"g-dunes" [100 100 true 1 "dunes"] "f-dunes" [nil 100 true 4 "dunes"]}
             (:gate-state (battle/snapshot s1 [])))
          "the page gets both ends: marsh's own and the far end of dunes' gate"))
    (testing "unclaimed, it stays full; claimed, it drains, and a built gate run out is gone"
      (is (= 100.0 (get-in (battle/step s1 bury) [:builds "g-dunes" :power])))
      (let [low (-> s1 (assoc :claimed true) (assoc-in [:builds "g-dunes" :power] 0.005))
            out (battle/step low bury)]
        (is (nil? (get-in out [:builds "g-dunes"])))
        (is (= #{["marsh" "dunes"]} (:gates-lost out)) "its link goes too")
        (is (nil? (get-in (battle/step out bury) [:builds "g-dunes"])) "and it isn't put back meanwhile")
        (let [c (assoc-in s1 [:builds "g-dunes" :power] 0.0)]
          (is (not-any? :exit (vals (:hosts (battle/send-to-gate c "dunes"))))
              "nobody is sent to a closed gate"))
        (let [walking (-> out (assoc-in [:hosts "h1" :exit] "dunes"))]
          (is (nil? (get-in (battle/step walking bury) [:hosts "h1" :exit]))
              "a robot on its way to a closed gate gives up"))))
    (testing "the side fills it from its store"
      (let [closed (-> s1 (assoc :claimed true) (assoc-in [:builds "g-dunes" :power] 0.0))
            [s' why] (battle/power-gate closed "marsh" "dunes")]
        (is (nil? why))
        (is (battle/gate-open? s' "dunes"))
        (is (= 30.0 (get-in s' [:builds "g-dunes" :power])))
        (is (= "full" (second (battle/power-gate s1 "marsh" "dunes"))))
        (is (= "world" (second (battle/power-gate closed "dunes" "dunes"))))
        (is (= "energy" (second (battle/power-gate (assoc closed :battery 3.0) "marsh" "dunes"))))))
    (testing "the gate to the station only closes when it runs out"
      (let [h   (battle/step (assoc s0 :gates (sorted-set "home")) bury)
            low (-> h (assoc :claimed true) (assoc-in [:builds "g-home" :power] 0.005))
            out (battle/step low bury)]
        (is (some? (get-in out [:builds "g-home"])))
        (is (not (battle/gate-open? out "home")))
        (is (empty? (:gates-lost out)))))
    (testing "enemies wear a built gate down until it's gone"
      (let [them (assoc (with-parts (world/seeded) [:dish :dish :wheel] "dunes" [0.85 0.5]) :id "h9" :energy 30.0)
            s    (-> s1 (update :hosts dissoc "h1") (assoc-in [:hosts "h9"] them)
                     (assoc :claimed true)
                     (assoc-in [:builds "g-dunes" :hp] 10.0))
            [gx gy] (battle/gate s "dunes")
            s    (assoc-in s [:hosts "h9" :pos] [(- gx 0.05) gy])
            end  (steps s 100)]
        (is (nil? (get-in end [:builds "g-dunes"])))
        (is (contains? (:gates-lost end) ["marsh" "dunes"]))))
    (testing "a gate whose link went away goes too"
      (is (nil? (get-in (battle/step (assoc s1 :gates (sorted-set)) bury) [:builds "g-dunes"]))))))

(deftest a-pilot-drives-one-of-its-sides-robots
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {})
        a   (assoc (with-parts (world/seeded) [:dish :dish :tank :wheel] "marsh" [0.3 0.5]) :id "h1" :energy 5.0)
        b   (assoc (with-parts (world/seeded) [] "highlands" [0.7 0.5]) :id "h2")
        s   (-> s0 (assoc-in [:hosts "h1"] a) (assoc-in [:hosts "h2"] b))
        dan {:sub "s1" :name "Dan"}
        ann {:sub "s2" :name "Ann"}]
    (testing "only its own side's robots, one driver each"
      (is (= "side" (second (battle/inhabit s "h2" "marsh" dan))))
      (is (= "robot" (second (battle/inhabit s "h9" "marsh" dan))))
      (let [[s why] (battle/inhabit s "h1" "marsh" dan)]
        (is (nil? why))
        (is (= "Dan" (get-in s [:hosts "h1" :pilot :name])))
        (is (= "taken" (second (battle/inhabit s "h1" "marsh" ann))))
        (is (= "pilot" (second (battle/pilot-order s "h1" "s2" {:mode :hold}))) "only the driver gives orders")
        (is (= "pilot" (second (battle/say s "h1" "s2" "hi"))))
        (is (pos? (bit-and 2048 (nth (:robots (battle/snapshot s [])) 3))) "pages see it's driven")))
    (testing "hold fire: it walks up to the enemy and leaves it alone"
      (let [[s] (battle/inhabit s "h1" "marsh" dan)
            [s] (battle/pilot-order s "h1" "s1" {:target "h2" :fire false})
            end (steps s 150)]
        (is (= :hunt (get-in s [:hosts "h1" :order :mode])) "a target means hunting it")
        (is (some? (get-in end [:hosts "h2"])) "no shots")
        (is (empty? (get-in end [:events :shots])))
        (is (< (Math/abs (- (first (get-in end [:hosts "h1" :pos])) (first (get-in end [:hosts "h2" :pos])))) 0.25)
            "but it went after it")
        (testing "and fires once told to"
          (let [[s] (battle/pilot-order end "h1" "s1" {:target "h2"})
                end (reduce (fn [s _] (if (get-in s [:hosts "h2"]) (battle/step s bury) (reduced s))) s (range 400))]
            (is (nil? (get-in end [:hosts "h2"])))))))
    (testing "its monologue, capped and signed"
      (let [[s] (battle/inhabit s "h1" "marsh" dan)
            [s why] (battle/say s "h1" "s1" (apply str "Onward!  " (repeat 300 "x")))]
        (is (nil? why))
        (is (= battle/max-said (count (get-in s [:hosts "h1" :said :text]))))
        (is (= "Onward! x" (subs (get-in s [:hosts "h1" :said :text]) 0 9)) "spaces squeezed")
        (is (= "Dan" (get-in s [:hosts "h1" :said :by])))))
    (testing "a quiet pilot lets go, and its order goes too"
      (let [[s] (battle/inhabit s "h1" "marsh" dan)
            [s] (battle/pilot-order s "h1" "s1" {:mode :hold})
            end (steps (assoc s :frame 1) (+ battle/pilot-quiet-steps 60))]
        (is (nil? (get-in end [:hosts "h1" :pilot])))
        (is (nil? (get-in end [:hosts "h1" :order])))))
    (testing "release lets go at once"
      (let [[s] (battle/inhabit s "h1" "marsh" dan)
            [s] (battle/pilot-order s "h1" "s1" {:mode :hold})
            s   (battle/release s "h1" "s2")
            _   (is (some? (get-in s [:hosts "h1" :pilot])) "not someone else's to release")
            s   (battle/release s "h1" "s1")]
        (is (nil? (get-in s [:hosts "h1" :pilot])))
        (is (nil? (get-in s [:hosts "h1" :order])))))))

(deftest home-planets-make-a-steady-trickle
  (let [s   (-> (world/seeded) (assoc :faction "marsh")
                (update :hosts update-vals #(assoc % :faction "marsh"))
                (assoc-in [:params :min-hosts] 0) (assoc-in [:params :max-age] 100000))
        ;; Made from scratch in 20 ticks, whether or not it's still alive.
        made (fn [p] (let [e (nth (iterate world/step (update s :params merge p)) 20)]
                       (count (filter #(and (nil? (:parent %)) (not (contains? (:hosts s) (:id %)))
                                            (= "marsh" (:faction %)) (not= :virus (:kind %)))
                                      (concat (vals (:hosts e)) (vals (:dead e)))))))]
    (is (zero? (made {})) "no production, no robots from scratch")
    (is (<= 9 (made {:production 60}) 10) "60 a minute at two ticks a second: ten in 20 ticks")
    (is (zero? (made {:production 60 :faction-cap 1})) "none past the cap")))

(deftest driven-robots-wear-command-plating
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {})
        a   (assoc (with-parts (world/seeded) [:dish :dish :tank :wheel] "marsh" [0.45 0.3]) :id "h1")
        b   (assoc (with-parts (world/seeded) [] "highlands" [0.55 0.3]) :id "h2")
        hp  (fn [driven?] (let [b (cond-> b driven? (assoc :pilot {:sub "s1" :name "Dan"} :order {:mode :hold :pilot? true}))
                                 s (-> s0 (assoc-in [:hosts "h1"] a) (assoc-in [:hosts "h2"] b))]
                             (get-in (steps s 12) [:hosts "h2" :hp] 0)))]
    (is (> (hp true) (hp false)) "a driven robot lasts longer under the same fire")))

(deftest a-robot-in-retreat-backs-away
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {})
        foe (assoc (with-parts (world/seeded) [] "highlands" [0.5 0.5]) :id "h2" :order {:mode :hold :to [0.5 0.5]})
        me  (assoc (with-parts (world/seeded) [:dish :arm] "marsh" [0.56 0.5]) :id "h1" :energy 30.0
                   :order {:mode :retreat :to [0.9 0.5]})
        end (steps (-> s0 (assoc-in [:hosts "h1"] me) (assoc-in [:hosts "h2"] foe)) 60)]
    (is (> (first (get-in end [:hosts "h1" :pos])) 0.7) "it pulls back toward the spot")))

(deftest a-pilots-retreat-falls-back-from-the-enemy
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {})
        foe (assoc (with-parts (world/seeded) [:dish] "highlands" [0.22 0.5]) :id "h2" :order {:mode :hold :to [0.22 0.5]})
        me  (assoc (with-parts (world/seeded) [:dish :arm] "marsh" [0.3 0.5]) :id "h1" :energy 30.0
                   :pilot {:sub "s1" :name "Dan" :at 0})
        s   (-> s0 (assoc-in [:hosts "h1"] me) (assoc-in [:hosts "h2"] foe))
        [s why] (battle/pilot-order s "h1" "s1" {:mode :retreat})
        gap (fn [s] (Math/abs (- (first (get-in s [:hosts "h1" :pos])) (first (get-in s [:hosts "h2" :pos])))))]
    (is (nil? why))
    (is (nil? (get-in s [:hosts "h1" :order :to])) "no spot: it falls back to where its side comes in")
    (doseq [n [15 30]]
      (is (> (gap (steps s n)) (+ (gap s) 0.02)) (str "further from the enemy after " n " steps")))
    (is (< (Math/abs (- 0.5 (first (get-in (steps s 120) [:hosts "h1" :pos])))) 0.12)
        "and ends up near the middle, where marsh robots come in")))

(deftest a-robot-takes-its-parents-side-and-sometimes-defects
  (let [s    (-> (world/seeded) (assoc :faction "marsh") (assoc-in [:params :divide-at] 0)
                 (assoc-in [:params :max-age] 100000) (assoc-in [:params :min-hosts] 0)
                 (update :hosts update-vals #(assoc % :faction "dunes" :energy 39.0)))
        sides #(frequencies (map :faction (vals (:hosts %))))
        never (nth (iterate world/step s) 30)
        often (nth (iterate world/step (-> (assoc-in s [:params :defection] 1.0)
                                           (update :hosts update-vals #(assoc-in % [:traits :parts] [:antenna]))))
                   30)]
    (is (= #{"dunes"} (set (keys (sides never)))) "born on the marsh, but dunes like their parents")
    (is (pos? (get (sides often) "marsh" 0)) "with antennae and defection on, some take the marsh's side")))

(deftest a-sides-gate-is-its-own
  (let [s0   (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes" "home"))
        bot  (fn [id f pos] (assoc (with-parts (world/seeded) [:wheel] f pos) :id id :energy 20.0))
        s    (battle/step s0 bury)
        ends (fn [s] (into {} (for [b (vals (:builds s)) :when (= :gate (:kind b))] [(:id b) (:faction b)])))]
    (testing "a planet has its own gate to each world it links to, and the far end of each linked planet's gate"
      (is (= {"g-dunes" "marsh" "g-home" "marsh" "f-dunes" "dunes"} (ends s)))
      (is (< 0.05 (let [[ax ay] (get-in s [:builds "g-dunes" :pos]) [bx by] (get-in s [:builds "f-dunes" :pos])]
                    (Math/hypot (- ax bx) (- ay by))))
          "the two ends stand apart"))
    (testing "the station has no gates of its own, only the far ends of the planets'"
      (let [st (battle/step (assoc (world/seeded) :hosts {} :gates (sorted-set "dunes" "marsh")) bury)]
        (is (= {"f-dunes" "dunes" "f-marsh" "marsh"} (ends st)))
        (is (every? (fn [b] (let [[x y] (:pos b)] (station/walkable? x y)))
                    (filter #(= :gate (:kind %)) (vals (:builds st)))))))
    (testing "only the gate's own side goes through: out from home, and back home from abroad"
      (let [s (-> s
                  (assoc-in [:hosts "m1"] (bot "m1" "marsh" [0.5 0.5]))
                  (assoc-in [:hosts "d1"] (bot "d1" "dunes" [0.4 0.5]))
                  (assoc-in [:hosts "x1"] (bot "x1" "highlands" [0.6 0.5])))
            many   (fn [to] (set (for [_ (range 40)]
                                       (some (fn [h] (when (= to (:exit h)) (:id h)))
                                             (vals (:hosts (battle/send-to-gate s to)))))))]
        (is (= #{"m1" "d1"} (many "dunes")) "marsh's robots and dunes' own")
        (is (= #{"m1"} (many "home")) "dunes' robots can't use marsh's gate to the station")
        (is (battle/end-open? s "dunes" "dunes"))
        (is (not (battle/end-open? s "home" "dunes")))
        (is (not (battle/end-open? s "dunes" "highlands")))))
    (testing "a robot leaving walks to its side's end"
      (is (= (battle/end-spot s "dunes" "dunes") (get-in s [:builds "f-dunes" :pos])))
      (is (= (battle/end-spot s "dunes" "marsh") (get-in s [:builds "g-dunes" :pos]))))
    (testing "the world's side shoots an enemy's far end down, and it's gone"
      (let [[fx fy] (get-in s [:builds "f-dunes" :pos])
            them (assoc (with-parts (world/seeded) [:dish :dish :wheel] "marsh" [(+ fx 0.06) fy]) :id "m9" :energy 30.0)
            s    (-> s (assoc-in [:hosts "m9"] them) (assoc-in [:builds "f-dunes" :hp] 8.0))
            end  (steps s 80)]
        (is (nil? (get-in end [:builds "f-dunes"])))
        (is (contains? (:gates-lost end) ["dunes" "marsh"]) "dunes' gate to marsh is lost")
        (is (not (contains? (set (battle/gates-in end)) "dunes")))))
    (testing "a planet's end on the station is only shot shut; it opens again a minute later at half health"
      (let [st   (battle/step (assoc (world/seeded) :hosts {} :gates (sorted-set "dunes" "marsh")) bury)
            [fx fy] (get-in st [:builds "f-dunes" :pos])
            them (assoc (with-parts (world/seeded) [:dish :dish :wheel] "marsh" [(+ fx 0.02) fy]) :id "m9" :energy 30.0)
            st   (-> st (assoc-in [:hosts "m9"] them) (assoc-in [:builds "f-dunes" :hp] 8.0))
            end  (steps st 80)]
        (is (some? (get-in end [:builds "f-dunes"])) "it doesn't vanish")
        (is (not (battle/end-open? end "dunes" "dunes")) "shut")
        (is (empty? (:gates-lost end)))
        (let [until (get-in end [:builds "f-dunes" :shut-until])
              calm  (update end :hosts dissoc "m9")]
          (is (<= battle/far-shut-steps (- until (:frame st)) (+ battle/far-shut-steps 80)) "for a minute")
          (let [again (battle/step (assoc calm :frame until) bury)]
            (is (battle/end-open? again "dunes" "dunes"))))))
    (testing "the page is told whose each end is"
      (let [gs (:gate-state (battle/snapshot s []))]
        (is (= [nil 100 true (battle/faction-index "dunes") "dunes"] (gs "f-dunes")))
        (is (= (battle/faction-index "marsh") (nth (gs "g-home") 3)))))))

(deftest a-shut-far-end-turns-robots-back
  (let [es (environments/create (world/create))]
    (environments/define! es environments/home environments/home-source)
    (environments/define! es "marsh" "(def params {})")
    (environments/define! es "dunes" "(def params {})")
    (environments/link! es "marsh" "dunes" 1.0)
    (let [marsh (environments/world-of es "marsh")
          dunes (environments/world-of es "dunes")
          _     (with-redefs [rng/rand (constantly 0.99)] (environments/migrate-once! es))
          m     (first (vals (:hosts (world/state marsh))))]
      (swap! (:state dunes) #(battle/step % bury))
      (swap! (:state dunes) assoc-in [:builds "f-marsh" :shut] true)
      (swap! (:state marsh) (fn [s] (-> s (update :hosts dissoc (:id m)) (assoc :departures [(assoc m :exit "dunes")]))))
      (with-redefs [rng/rand (constantly 0.99)] (environments/migrate-once! es))
      (is (nil? (get-in (world/state dunes) [:hosts (:id m)])) "it can't come out of a shut end")
      (is (= "dunes" (get-in (world/state marsh) [:hosts (:id m) :entry])) "so it goes back home"))))

(deftest walls-slow-a-few-but-not-a-swarm
  ;; Eight walls, just touching, round the far end of dunes' gate on
  ;; marsh. Robots that come through have to break a wall to get out.
  (let [s0    (-> (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes"))
                  (battle/step bury))
        [cx cy] (get-in s0 [:builds "f-dunes" :pos])
        ring  (for [i (range 8) :let [a (* i (/ Math/PI 4))]]
                [(+ cx (/ (* 0.065 (Math/cos a)) battle/aspect places/planet-size))
                 (+ cy (/ (* 0.065 (Math/sin a)) places/planet-size))])
        walls (reduce (fn [s [i p]]
                        (assoc-in s [:builds (str "w" i)]
                                  {:id (str "w" i) :kind :wall :pos p :faction "marsh"
                                   :hp (:hp (battle/build-kinds :wall)) :cool 0}))
                      s0 (map-indexed vector ring))
        bots  (fn [n] (reduce (fn [s i]
                                (assoc-in s [:hosts (str "d" i)]
                                          (-> (with-parts (world/seeded) [:dish :wheel] "dunes"
                                                [(+ cx (* 0.004 (- (mod i 5) 2))) (+ cy (* 0.004 (- (quot i 5) 2)))])
                                              (assoc :id (str "d" i) :energy 30.0))))
                              walls (range n)))
        out?  (fn [s] (some (fn [h] (let [[x y] (:pos h)]
                                      (> (Math/hypot (* battle/aspect places/planet-size (- x cx)) (* places/planet-size (- y cy)))
                                         0.11)))
                            (vals (:hosts s))))
        first-out (fn [s n] (loop [s s i 0] (cond (out? s) i (>= i n) nil :else (recur (battle/step s bury) (inc i)))))
        few   (first-out (bots 3) 600)
        swarm (first-out (bots 25) 600)]
    (is (nil? few) "three robots are still walled in after a minute")
    (is (some? swarm) "twenty-five break out within a minute")
    (when swarm (is (< swarm 400)))))

(deftest each-planet-gates-into-its-own-station-corner
  (let [s {:faction "home"}
        corner (fn [id] (let [[x y] (battle/gate s id)
                              room (:id (station/room-at x y))]
                          [room (if (< x 0.5) :west :east) (if (< y 0.5) :north :south)]))]
    (is (= {"marsh"     [:sequencing :west :north]
            "highlands" [:archive :east :north]
            "canyon"    [:hangar :west :south]
            "dunes"     [:repair :east :south]}
           (into {} (map (juxt identity corner)) ["marsh" "highlands" "canyon" "dunes"])))
    (testing "the station's own robots start in the reactor, leaving the Command Deck empty"
      (is (= :reactor (:id (apply station/room-at (battle/home-spot s "home"))))))))

(deftest a-side-builds-a-gate-to-a-rival-planet
  (let [rich (fn [id pos e] (assoc (with-parts (world/seeded) [:wheel] "marsh" pos) :id id :energy e))
        s    (-> (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes" "home")
                        :gates-out (sorted-set "dunes" "home") :gates-in (sorted-set "dunes" "home"))
                 (assoc-in [:hosts "h1"] (rich "h1" [0.2 0.3] 30.0))
                 (assoc-in [:hosts "h2"] (rich "h2" [0.25 0.3] 25.0))
                 (assoc :battery 51.0))
        ends (fn [s] (into {} (for [b (vals (:builds s)) :when (= :gate (:kind b))] [(:id b) (:pos b)])))]
    (testing "paid with the side's energy; its end goes where it was put"
      (let [[s' why] (battle/build-gate s "marsh" "canyon" [0.3 0.7])]
        (is (nil? why))
        (is (= [0.3 0.7] (get-in s' [:gate-spots "canyon"])))
        (is (= (- 51.0 (:cost battle/player-gate)) (battle/battery s' "marsh")))
        (testing "and once the link is made, the near end stands there"
          (let [linked (battle/step (-> s' (update :gates conj "canyon") (update :gates-out conj "canyon")) bury)]
            (is (= [0.3 0.7] (get (ends linked) "g-canyon")))
            (is (nil? (get (ends linked) "f-canyon")) "canyon's side gets no gate back into marsh")))))
    (testing "refused: not a rival planet, already a gate there, someone else's planet, too poor"
      (is (= "to" (second (battle/build-gate s "marsh" "home" [0.3 0.7]))))
      (is (= "to" (second (battle/build-gate s "marsh" "rebels" [0.3 0.7]))))
      (is (= "to" (second (battle/build-gate s "marsh" "marsh" [0.3 0.7]))))
      (is (= "linked" (second (battle/build-gate s "marsh" "dunes" [0.3 0.7]))))
      (is (= "world" (second (battle/build-gate s "dunes" "canyon" [0.3 0.7]))))
      (is (= "place" (second (battle/build-gate s "marsh" "canyon" [0.01 0.7]))))
      (is (= "energy" (second (battle/build-gate (assoc s :battery 2.0) "marsh" "canyon" [0.3 0.7])))))
    (testing "on the far planet, only the far end of the builder's gate opens, on that planet's edge"
      (let [far (battle/step (assoc (world/seeded) :faction "canyon" :hosts {} :gates (sorted-set "marsh" "home")
                                    :gates-out (sorted-set "home") :gates-in (sorted-set "marsh" "home"))
                             bury)
            [x y] (get (ends far) "f-marsh")]
        (is (some? x))
        (is (nil? (get (ends far) "g-marsh")))
        (is (or (< x 0.2) (> x 0.8) (< y 0.2) (> y 0.8)) "near the edge")
        (is (battle/end-open? far "marsh" "marsh") "marsh's robots can come and go")
        (is (not (battle/end-open? far "marsh" "canyon")) "canyon's can't use it")))))

(deftest a-raid-goes-through-a-gate-and-hunts-on-the-far-side
  (let [bot (fn [id f pos] (assoc (with-parts (world/seeded) [:dish :wheel] f pos) :id id :energy 20.0))
        s   (-> (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes")
                       :gates-out (sorted-set "dunes") :gates-in (sorted-set "dunes"))
                (assoc-in [:hosts "m1"] (bot "m1" "marsh" [0.5 0.3]))
                (assoc-in [:hosts "m2"] (bot "m2" "marsh" [0.55 0.3]))
                (assoc-in [:hosts "d1"] (bot "d1" "dunes" [0.6 0.3]))
                (battle/step bury))]
    (testing "your robots head for your gate; others' aren't yours to send"
      (let [[s' n] (battle/raid s ["m1" "m2" "d1"] "marsh" "dunes")]
        (is (= 2 n))
        (is (= ["dunes" true] ((juxt :exit :raid) (get-in s' [:hosts "m1"]))))
        (is (nil? (:exit (get-in s' [:hosts "d1"]))))))
    (testing "no gate there, no raid"
      (is (= "gate" (nth (battle/raid s ["m1"] "marsh" "canyon") 2)))
      (is (= "gate" (nth (battle/raid s ["m1"] "marsh" "marsh") 2))))
    (testing "through the gate, a raider comes out fed and makes for the Replicator"
      (let [es (environments/create (world/create))]
        (environments/define! es environments/home environments/home-source)
        (environments/define! es "marsh" "(def params {})")
        (environments/define! es "dunes" "(def params {})")
        (environments/link! es "marsh" "dunes" 0.0001)
        (let [marsh (environments/world-of es "marsh")
              dunes (environments/world-of es "dunes")
              m     (first (vals (:hosts (world/state marsh))))]
          (swap! (:state marsh) (fn [s] (-> s (update :hosts dissoc (:id m))
                                            (assoc :departures [(assoc m :exit "dunes" :raid true :faction "marsh" :energy 2.0)]))))
          (swap! (:state dunes) assoc-in [:builds battle/replicator-id] {:id battle/replicator-id :kind :replicator :pos [0.7 0.4]})
          (with-redefs [rng/rand (constantly 0.99)] (environments/migrate-once! es))
          (let [r (get-in (world/state dunes) [:hosts (:id m)])]
            (is (= {:mode :swarm :to [0.7 0.4]} (:order r)))
            (is (<= (get-in contest/config [:raid :meal]) (:energy r)) "it marched instead of eating, so it gets a meal")))))
    (testing "on the station, raiders make for the Command Deck"
      (is (= (battle/goal-spot {:faction "home"}) (battle/raid-goal {:faction "home"}))))))

(deftest a-sides-gate-takes-its-raiders-home-too
  (let [bot (fn [id f pos] (assoc (with-parts (world/seeded) [:dish :wheel] f pos) :id id :energy 20.0))
        far (-> (assoc (world/seeded) :faction "canyon" :hosts {} :gates (sorted-set "marsh")
                       :gates-out (sorted-set) :gates-in (sorted-set "marsh"))
                (assoc-in [:hosts "m1"] (assoc (bot "m1" "marsh" [0.5 0.5]) :order {:mode :hunt}))
                (assoc-in [:hosts "c1"] (bot "c1" "canyon" [0.6 0.6]))
                (battle/step bury))]
    (testing "on the rival's planet, marsh's robots go home through the far end of marsh's gate"
      (let [[s n] (battle/raid far ["m1" "c1"] "marsh" "marsh")
            m (get-in s [:hosts "m1"])]
        (is (= 1 n))
        (is (= ["marsh" true nil nil] ((juxt :exit :march :raid :order) m)) "home, not raiding")
        (is (nil? (:exit (get-in s [:hosts "c1"]))))
        (let [end (battle/end-spot s "marsh" "marsh")
              s   (assoc-in s [:hosts "m1" :pos] end)
              s   (battle/step s bury)]
          (is (= ["m1"] (map :id (:departures s))) "it goes through"))))
    (testing "canyon's side has no gate of its own here to march through"
      (is (= "gate" (nth (battle/raid far ["c1"] "canyon" "marsh") 2))))))

(deftest raiders-march-faster-and-go-through-from-further-out
  (let [bot (fn [id f pos] (assoc (with-parts (world/seeded) [:dish :wheel] f pos) :id id :energy 20.0))
        s   (-> (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes")
                       :gates-out (sorted-set "dunes") :gates-in (sorted-set "dunes"))
                (assoc-in [:hosts "m1"] (bot "m1" "marsh" [0.3 0.5]))
                (assoc-in [:hosts "m2"] (bot "m2" "marsh" [0.3 0.5]))
                (battle/step bury))
        end (battle/end-spot s "dunes" "marsh")
        s   (-> s (assoc-in [:hosts "m1" :exit] "dunes") (assoc-in [:hosts "m1" :pos] [0.3 0.4])
                (assoc-in [:hosts "m2" :pos] [0.3 0.6]))
        [s _] (battle/raid s ["m2"] "marsh" "dunes")
        moved (fn [s id] (let [s2 (steps s 20)] (some-> (get-in s2 [:hosts id :pos]) (#(Math/hypot (- (first %) (first end)) (- (second %) (second end)))))))]
    (is (true? (get-in s [:hosts "m2" :march])))
    (testing "a marching raider closes on its gate faster than a robot wandering through"
      (let [d0-1 (Math/hypot (- 0.3 (first end)) (- 0.4 (second end)))
            d0-2 (Math/hypot (- 0.3 (first end)) (- 0.6 (second end)))
            d1 (moved s "m1") d2 (moved s "m2")]
        (is (and d1 d2) "neither through yet")
        (is (> (- d0-2 (or d2 0)) (- d0-1 (or d1 0))))))))

(deftest hunters-go-after-robots-before-gates
  (let [bot  (fn [id f pos] (assoc (with-parts (world/seeded) [:dish :dish :wheel] f pos) :id id :energy 20.0))
        s    (battle/step (assoc (world/seeded) :faction "dunes" :hosts {} :gates (sorted-set "marsh")
                                 :gates-out (sorted-set) :gates-in (sorted-set "marsh"))
                          bury)
        [fx fy] (get-in s [:builds "f-marsh" :pos])
        hp   (get-in s [:builds "f-marsh" :hp])
        s    (-> s
                 (assoc-in [:hosts "d1"] (assoc (bot "d1" "dunes" [(+ fx 0.05) fy]) :order {:mode :hunt}))
                 (assoc-in [:hosts "m1"] (bot "m1" "marsh" [0.7 0.8])))]
    (testing "with an enemy robot about, a hunter leaves the gate alone"
      (is (= hp (get-in (steps s 10) [:builds "f-marsh" :hp]))))
    (testing "with nobody left to fight, it goes for the gate"
      (is (> hp (get-in (steps (update s :hosts dissoc "m1") 30) [:builds "f-marsh" :hp] hp))))))

(deftest a-side-moves-the-ends-of-its-built-gates
  (let [bot  (fn [id f pos] (assoc (with-parts (world/seeded) [:wheel] f pos) :id id :energy 30.0))
        mine (-> (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes" "home"))
                 (assoc-in [:hosts "m1"] (bot "m1" "marsh" [0.5 0.5]))
                 (assoc :battery 30.0)
                 (battle/step bury))
        cost (:move-cost battle/player-gate)]
    (testing "its near end, on its own planet, for a little energy"
      (let [[s why] (battle/move-gate mine "marsh" "g-dunes" [0.3 0.7])]
        (is (nil? why))
        (is (= [0.3 0.7] (get-in s [:builds "g-dunes" :pos])))
        (is (= [0.3 0.7] (battle/gate s "dunes")) "and it stays there")
        (is (< (Math/abs (- (- (battle/spendable mine "marsh") cost) (battle/spendable s "marsh"))) 1e-6))
        (is (= [0.3 0.7] (get-in (battle/step s bury) [:builds "g-dunes" :pos])))))
    (testing "not its gate to the station, nor someone else's, nor onto another build"
      (is (= "home" (second (battle/move-gate mine "marsh" "g-home" [0.3 0.7]))))
      (is (= "gate" (second (battle/move-gate mine "dunes" "g-dunes" [0.3 0.7]))))
      (is (= "gate" (second (battle/move-gate mine "marsh" "f-dunes" [0.3 0.7]))))
      (is (= "place" (second (battle/move-gate mine "marsh" "g-dunes" [0.01 0.7]))))
      (is (= "gate" (second (battle/move-gate mine "marsh" "g-dunes" (get-in mine [:builds "g-home" :pos])))))
      (is (= "energy" (second (battle/move-gate (assoc mine :battery 3.0) "marsh" "g-dunes" [0.3 0.7])))))
    (testing "its far end on someone else's planet, free there (its own world's store pays)"
      (let [theirs (-> (assoc (world/seeded) :faction "dunes" :hosts {} :gates (sorted-set "marsh"))
                       (assoc-in [:hosts "m2"] (bot "m2" "marsh" [0.5 0.5]))
                       (battle/step bury))
            [s why] (battle/move-gate theirs "marsh" "f-marsh" [0.6 0.3])]
        (is (nil? why))
        (testing "the side's own world pays, and gets it back if the move is refused"
          (let [here (world/create) home (world/create)]
            (reset! (:state here) theirs)
            (reset! (:state home) (assoc mine :battery 12.0))
            (is (nil? (world/move-gate! here home "marsh" "f-marsh" 0.6 0.3)))
            (is (= 2.0 (battle/battery (world/state home) "marsh")))
            (is (= [0.6 0.3] (get-in (world/state here) [:builds "f-marsh" :pos])))
            (is (= "energy" (world/move-gate! here home "marsh" "f-marsh" 0.4 0.3)) "too poor now")
            (reset! (:state home) (assoc mine :battery 12.0))
            (is (some? (world/move-gate! here home "marsh" "f-marsh" 0.01 0.3)) "off the edge")
            (is (= 12.0 (battle/battery (world/state home) "marsh")) "refunded")
            (is (= "energy" (world/move-gate! here nil "marsh" "f-marsh" 0.6 0.3)) "no world of its own")))
        (is (= [0.6 0.3] (battle/end-spot s "marsh" "marsh")) "robots go home from there")
        (is (= [0.6 0.3] (get-in (battle/step s bury) [:builds "f-marsh" :pos])))))
    (testing "on the station, a planet's end stays put"
      (let [st (-> (assoc (world/seeded) :hosts {} :gates (sorted-set "marsh"))
                   (assoc-in [:hosts "m3"] (bot "m3" "marsh" (station/room-centre :command)))
                   (battle/step bury))]
        (is (= "home" (second (battle/move-gate st "marsh" "f-marsh" (station/room-centre :archive)))))))))

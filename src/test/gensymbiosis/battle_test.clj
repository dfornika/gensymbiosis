(ns gensymbiosis.battle-test
  "The robots of a world moving and fighting."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.battle :as battle]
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
        a   (assoc (with-parts (world/seeded) [:dish :dish :tank :wheel] "marsh" [0.45 0.5]) :id "h1" :energy 5.0)
        b   (assoc (with-parts (world/seeded) [] "highlands" [0.55 0.5]) :id "h2")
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
      (is (= "marsh" (:faction (first (vals (:hosts (world/state marsh)))))))
      ;; A robot that reached home's gate to marsh goes through on the next round.
      (swap! (:state home) (fn [s] (-> s (update :hosts dissoc (:id h)) (assoc :departures [(assoc h :exit "marsh")]))))
      (with-redefs [rng/rand (constantly 0.99)]
        (environments/migrate-once! es))
      (let [there (get-in (world/state marsh) [:hosts (:id h)])]
        (is (some? there))
        (is (= "home" (:faction there)) "an invader keeps its faction")
        (is (= "home" (:entry there)) "and comes in by the gate from home"))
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

(deftest a-side-builds-turrets-and-walls-at-home
  (let [s0    (assoc (world/seeded) :faction "marsh" :hosts {} :gates [])
        rich  (fn [id pos e] (assoc (with-parts (world/seeded) [:wheel] "marsh" pos) :id id :energy e))
        s     (-> s0
                  (assoc-in [:hosts "h1"] (rich "h1" [0.2 0.5] 30.0))
                  (assoc-in [:hosts "h2"] (rich "h2" [0.25 0.5] 25.0)))]
    (testing "paid with the side's robots' energy, the richest first, each keeping a little"
      (is (= 51.0 (battle/energy-of s "marsh")))
      (let [[s' why] (battle/build s "marsh" :turret [0.5 0.3])]
        (is (nil? why))
        (is (= 1 (count (:builds s'))))
        (is (= :turret (:kind (first (vals (:builds s'))))))
        (is (= 11.0 (battle/energy-of s' "marsh")))
        (is (= 2.0 (get-in s' [:hosts "h1" :energy])) "the richest pays first, down to what it keeps")))
    (testing "refused: too poor, someone else's world, on top of another build"
      (is (= "energy" (second (battle/build (assoc-in s [:hosts "h2" :energy] 2.0) "marsh" :turret [0.5 0.3]))))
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
        (is (empty? (:builds end)) "worn down and gone")))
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
    (testing "the pages get builds and how much each side could spend"
      (let [[s _] (battle/build s "marsh" :wall [0.5 0.5])
            snap  (battle/snapshot s [])]
        (is (= [[1 500 500 1 1 3]] (:builds snap)))
        (is (= {1 39} (:energy snap)))))))

(deftest gates-need-power-to-stay-open
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {} :gates (sorted-set "dunes"))
        bot (fn [id f pos e] (assoc (with-parts (world/seeded) [:wheel] f pos) :id id :energy e))
        s   (-> s0 (assoc-in [:hosts "h1"] (bot "h1" "marsh" [0.3 0.5] 30.0)))
        s1  (battle/step s bury)]
    (testing "each gate out of a world is a build of its side, full and open"
      (is (= :gate (get-in s1 [:builds "g-dunes" :kind])))
      (is (= "marsh" (get-in s1 [:builds "g-dunes" :faction])))
      (is (battle/gate-open? s1 "dunes"))
      (is (= {"dunes" [100 100 true]} (:gate-state (battle/snapshot s1 [])))))
    (testing "unclaimed, it stays full; claimed, it drains and closes"
      (is (= 100.0 (get-in (battle/step s1 bury) [:builds "g-dunes" :power])))
      (let [low (-> s1 (assoc :claimed true) (assoc-in [:builds "g-dunes" :power] 0.005))
            out (battle/step low bury)]
        (is (not (battle/gate-open? out "dunes")))
        (let [c (assoc-in s1 [:builds "g-dunes" :power] 0.0)]
          (is (not-any? :exit (vals (:hosts (battle/send-to-gate c "dunes"))))
              "nobody is sent to a closed gate"))
        (let [walking (-> out (assoc-in [:hosts "h1" :exit] "dunes"))]
          (is (nil? (get-in (battle/step walking bury) [:hosts "h1" :exit]))
              "a robot on its way to a closed gate gives up"))))
    (testing "the side fills it with its robots' energy"
      (let [closed (-> s1 (assoc :claimed true) (assoc-in [:builds "g-dunes" :power] 0.0))
            [s' why] (battle/power-gate closed "marsh" "dunes")]
        (is (nil? why))
        (is (battle/gate-open? s' "dunes"))
        (is (= 30.0 (get-in s' [:builds "g-dunes" :power])))
        (is (= "full" (second (battle/power-gate s1 "marsh" "dunes"))))
        (is (= "world" (second (battle/power-gate closed "dunes" "dunes"))))
        (is (= "energy" (second (battle/power-gate (assoc-in closed [:hosts "h1" :energy] 3.0) "marsh" "dunes"))))))
    (testing "enemies wear a gate down until it closes; it doesn't vanish"
      (let [them (assoc (with-parts (world/seeded) [:dish :dish :wheel] "dunes" [0.85 0.5]) :id "h9" :energy 30.0)
            s    (-> s1 (update :hosts dissoc "h1") (assoc-in [:hosts "h9"] them)
                     (assoc :claimed true)
                     (assoc-in [:builds "g-dunes" :hp] 10.0))
            [gx gy] (battle/gate s "dunes")
            s    (assoc-in s [:hosts "h9" :pos] [(- gx 0.05) gy])
            end  (steps s 100)]
        (is (some? (get-in end [:builds "g-dunes"])))
        (is (not (battle/gate-open? end "dunes")))))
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
        made (fn [p] (let [e (nth (iterate world/step (update s :params merge p)) 20)]
                       (count (filter #(and (nil? (:parent %)) (not (contains? (:hosts s) (:id %)))
                                            (= "marsh" (:faction %)))
                                      (vals (:hosts e))))))]
    (is (zero? (made {})) "no production, no robots from scratch")
    (is (<= 9 (made {:production 60}) 10) "60 a minute at two ticks a second: ten in 20 ticks")
    (is (zero? (made {:production 60 :faction-cap 1})) "none past the cap")))

(deftest driven-robots-wear-command-plating
  (let [s0  (assoc (world/seeded) :faction "marsh" :hosts {})
        a   (assoc (with-parts (world/seeded) [:dish :dish :tank :wheel] "marsh" [0.45 0.5]) :id "h1")
        b   (assoc (with-parts (world/seeded) [] "highlands" [0.55 0.5]) :id "h2")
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

(ns gensymbiosis.pilot-test
  "An agent acting for a signed-in player drives their side's robots over
  MCP."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.mcp :as mcp]
            [gensymbiosis.pilot :as pilot]
            [gensymbiosis.sides :as sides]
            [gensymbiosis.store :as store]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- system []
  (let [file  (str (java.io.File/createTempFile "accounts" ".edn"))
        _     (spit file "{}")
        accts (accounts/create {:accounts-file file :admins "dan@example.org,ann@example.org"})
        dan   (accounts/sign-in! accts {:sub "s1" :email "dan@example.org" :name "Dan Fornika"})
        ann   (accounts/sign-in! accts {:sub "s2" :email "ann@example.org" :name "Ann"})
        sd    (sides/create accts)
        w     (world/create)
        es    (doto (environments/create w) (environments/define! environments/home environments/home-source))
        g     (evolve/create {:timeout-ms 500})]
    ;; The robots take their places.
    ;; The station's robots play marsh's here, since nobody can pick the station.
    (swap! (:state w) #(-> % (assoc :faction "home") (battle/step (fn [s _ _] s))
                           (update :hosts update-vals (fn [h] (assoc h :faction "marsh")))))
    (sides/pick! sd {:sub "s1"} "marsh" ["marsh" "dunes"])
    {:w w :sd sd :dan dan :ann ann
     :ctx {:genome g :habitat (habitat/start! (habitat/create g))
           :store (store/create {}) :world w :environments es :sides sd
           :public? true :pilot-limiter (pilot/limiter)
           :equiv = :encode pr-str}}))

(defn- tool [ctx account tool-name args]
  (:result (mcp/handle (assoc ctx :account account)
                       {:jsonrpc "2.0" :id 1 :method "tools/call" :params {:name tool-name :arguments args}})))

(defn- data [r] (:structuredContent r))

(deftest the-public-server-lists-the-pilot-tools
  (let [{:keys [ctx]} (system)
        names (set (map :name (:tools (:result (mcp/handle ctx {:jsonrpc "2.0" :id 1 :method "tools/list"})))))]
    (is (every? names ["pilot_robots" "pilot_inhabit" "pilot_release" "pilot_look" "pilot_order" "pilot_wait" "pilot_say" "pilot_field" "field_guide" "pilot_lineage"]))
    (is (not (names "eval")) "and still nothing that runs code")))

(deftest a-player-drives-their-sides-robots
  (let [{:keys [ctx w dan ann]} (system)
        mine (data (tool ctx dan "pilot_robots" {:env "home"}))
        id   (:id (first (:robots mine)))]
    (is (= "marsh" (:side mine)))
    (is (seq (:robots mine)) "their side's robots, with where they are")
    (testing "a player with no side yet can't drive"
      (is (re-find #"side" (:error (data (tool ctx ann "pilot_inhabit" {:id id}))))))
    (testing "nor can an agent with no account"
      (is (:isError (tool ctx nil "pilot_robots" {}))))
    (testing "inhabit, look, order, say"
      (is (true? (:ok (data (tool ctx dan "pilot_inhabit" {:id id})))))
      (is (= "Dan" (get-in (world/state w) [:hosts id :pilot :name])) "the first name only")
      (let [seen (data (tool ctx dan "pilot_look" {:id id}))]
        (is (= id (get-in seen [:robot :id])))
        (is (= "Dan" (get-in seen [:robot :driver])))
        (is (vector? (:enemies seen)))
        (is (every? #(not= "marsh" (:faction %)) (:enemies seen)) "enemies are other sides'")
        (is (vector? (:gates seen)) "and the gates out"))
      (is (true? (:ok (data (tool ctx dan "pilot_order" {:id id :mode "hold" :x 0.4 :y 0.5 :fire false})))))
      (is (= {:mode :hold :to [0.4 0.5] :fire false :pilot? true}
             (get-in (world/state w) [:hosts id :order])))
      (is (re-find #"no mode" (:error (data (tool ctx dan "pilot_order" {:id id :mode "dance"})))))
      (is (re-find #"x and y" (:error (data (tool ctx dan "pilot_order" {:id id :x 2 :y 0.5})))))
      (is (= "Holding the corridor." (:said (data (tool ctx dan "pilot_say" {:id id :text "Holding the corridor."})))))
      (is (= {:text "Holding the corridor." :by "Dan"} (:said (world/card w id))) "on its card")
      (is (= "Dan" (:pilot (world/card w id)))))
    (testing "pilot_release"
      (tool ctx dan "pilot_release" {:id id})
      (is (nil? (get-in (world/state w) [:hosts id :pilot])))
      (is (re-find #"pilot_inhabit" (:error (data (tool ctx dan "pilot_look" {:id id}))))))
    (testing "at most a few robots each"
      (let [ids (map :id (take (inc pilot/max-driven) (:robots mine)))]
        (doseq [i (butlast ids)] (tool ctx dan "pilot_inhabit" {:id i}))
        (is (re-find #"pilot_release" (:error (data (tool ctx dan "pilot_inhabit" {:id (last ids)})))))))))

(deftest pilots-are-rate-limited
  (let [{:keys [ctx dan]} (system)
        ctx (assoc ctx :pilot-limiter (gensymbiosis.http.limits/rate-limiter {:calls 3 :window-ms 60000 :in-flight 2}))]
    (dotimes [_ 3] (tool ctx dan "pilot_robots" {}))
    (is (re-find #"try again" (:error (data (tool ctx dan "pilot_robots" {})))))))

(deftest a-lost-robot-says-what-became-of-it-and-its-line-goes-on
  (let [{:keys [ctx w dan]} (system)
        [id kid] (map :id (:robots (data (tool ctx dan "pilot_robots" {:env "home"}))))]
    (tool ctx dan "pilot_inhabit" {:id id})
    (swap! (:state w) update-in [:hosts kid] assoc :parent id)
    (world/cull! w id)
    (let [r (data (tool ctx dan "pilot_look" {:id id}))]
      (is (re-find #"is gone: culled on home" (:note r)) "how and where")
      (is (re-find #"offspring" (:note r)))
      (is (= kid (:now_driving r)) "the wheel passes to its child")
      (is (= kid (get-in r [:robot :id])) "and the look is through the child"))
    (is (= [id] (map :id (:lost (data (tool ctx dan "pilot_robots" {:env "home"})))))
        "pilot_robots lists the lost one")
    (world/cull! w kid)
    (is (re-find #"None of its line" (:error (data (tool ctx dan "pilot_order" {:id kid :mode "hold"})))))
    (is (re-find #"is gone" (:error (data (tool ctx dan "pilot_inhabit" {:id kid})))))))

(deftest inhabit-the-strongest-near-a-spot-and-retreat
  (let [{:keys [ctx w dan]} (system)
        [x y] (:pos (first (filter :pos (vals (:hosts (world/state w))))))
        r     (data (tool ctx dan "pilot_inhabit" {:env "home" :x x :y y}))
        id    (get-in r [:robot :id])]
    (is (:ok r))
    (is (= "Dan" (get-in (world/state w) [:hosts id :pilot :name])))
    (is (true? (:ok (data (tool ctx dan "pilot_order" {:id id :mode "retreat"})))))
    (is (= :retreat (get-in (world/state w) [:hosts id :order :mode])))
    (is (re-find #"none of your side's free robots" (:error (data (tool ctx dan "pilot_inhabit" {:env "dunes" :x 0.5 :y 0.5})))))
    (is (<= (count (:enemies (data (tool ctx dan "pilot_look" {:id id})))) pilot/max-enemies))))

(deftest a-driven-robot-cant-starve-or-be-spent-on-building
  (let [{:keys [ctx w dan]} (system)
        [id other] (map :id (:robots (data (tool ctx dan "pilot_robots" {:env "home"}))))]
    (tool ctx dan "pilot_inhabit" {:id id})
    (swap! (:state w) #(-> % (assoc-in [:hosts id :energy] 0.5) (assoc-in [:hosts other :energy] 0.5)))
    (world/tick! w)
    (is (some? (get-in (world/state w) [:hosts id])) "the driven one lives on")
    (is (<= battle/pilot-floor (get-in (world/state w) [:hosts id :energy])) "at the floor at least")
    (testing "and its energy isn't counted for building"
      (swap! (:state w) #(-> % (assoc-in [:hosts id :energy] 30.0)))
      (let [with    (battle/energy-of (world/state w) "marsh")
            without (battle/energy-of (update-in (world/state w) [:hosts id] dissoc :pilot) "marsh")]
        (is (< with without))))))

(deftest a-pilot-hears-what-happened-since-it-last-looked
  (let [{:keys [ctx w dan]} (system)
        id (:id (first (:robots (data (tool ctx dan "pilot_robots" {:env "home"})))))]
    (tool ctx dan "pilot_inhabit" {:id id})
    (let [first-look (data (tool ctx dan "pilot_look" {:id id}))]
      (is (= "nothing new" (:since_last_look first-look)))
      (is (string? (:doing first-look)) "and what it seems to be doing"))
    (swap! (:state w) update-in [:hosts id]
           #(-> % (battle/news :hits (fnil inc 0)) (battle/news :hits (fnil inc 0))
                (battle/news :damage (fnil + 0.0) 3.0)
                (battle/news :hit-by (fnil conj #{}) "dunes")
                (battle/news :kills (fnil conj []) "Bo (dunes)")
                (battle/news :births (fnil inc 0))))
    (let [news (:since_last_look (data (tool ctx dan "pilot_look" {:id id})))]
      (is (= 2 (:hits news)))
      (is (= ["dunes"] (:hit_by news)))
      (is (= ["Bo (dunes)"] (:destroyed news)))
      (is (= 1 (:children news)))
      (is (pos? (:damage_taken news))))
    (is (= "nothing new" (:since_last_look (data (tool ctx dan "pilot_look" {:id id})))) "told once")
    (testing "a robot nobody drives gathers no news"
      (is (= {:id "x"} (battle/news {:id "x"} :hits (fnil inc 0)))))))

(deftest pilot-wait-returns-when-something-happens
  (let [{:keys [ctx w dan]} (system)
        id (:id (first (:robots (data (tool ctx dan "pilot_robots" {:env "home"})))))]
    (is (= "you aren't driving any robots" (:what (data (tool ctx dan "pilot_wait" {:seconds 1})))))
    (tool ctx dan "pilot_inhabit" {:id id})
    (tool ctx dan "pilot_order" {:id id :mode "hold"})
    (let [quiet (data (tool ctx dan "pilot_wait" {:seconds 1}))]
      (is (= "nothing happened" (:what quiet)))
      (is (<= 0.9 (:waited_seconds quiet) 3)))
    (swap! (:state w) update-in [:hosts id] battle/news :kills (fnil conj []) "Bo (dunes)")
    (let [r (data (tool ctx dan "pilot_wait" {:seconds 5}))]
      (is (= "something happened" (:what r)))
      (is (< (:waited_seconds r) 2) "at once, after gathering for a moment")
      (is (= ["Bo (dunes)"] (get-in r [:robots 0 :news :destroyed]))))
    (is (re-find #"seconds" (:error (data (tool ctx dan "pilot_wait" {:seconds 99})))))))

(deftest a-raid-needs-an-open-gate-and-keeps-its-pilot-on-the-far-side
  (let [{:keys [ctx w dan]} (system)
        id (:id (first (:robots (data (tool ctx dan "pilot_robots" {:env "home"})))))]
    (tool ctx dan "pilot_inhabit" {:id id})
    (is (re-find #"needs to" (:error (data (tool ctx dan "pilot_order" {:id id :mode "raid"})))))
    (is (re-find #"no open gate to dunes" (:error (data (tool ctx dan "pilot_order" {:id id :mode "raid" :to "dunes"})))))
    (testing "coming out of a gate, the pilot is still at the wheel, and hears of it"
      (let [pilot (get-in (world/state w) [:hosts id :pilot])
            s     (-> (world/state w) (update-in [:hosts id] dissoc :pilot)
                      (battle/board id pilot :arrived {:world "home" :from "dunes"}))]
        (is (= "s1" (get-in s [:hosts id :pilot :sub])))
        (is (= {:world "home" :from "dunes"} (get-in s [:hosts id :pilot :news :arrived])))
        (is (= s (battle/board s "nobody" pilot :arrived {})) "nothing for a robot that isn't here")))))

(deftest an-agent-fields-robots-of-its-own-design
  (let [{:keys [ctx w dan]} (system)
        g  (:genome (first (filter :pos (vals (:hosts (world/state w))))))
        _  (swap! (:state w) assoc :faction "marsh")]
    (testing "on its own side's planet only, and within what it can afford"
      (is (= {:error "world"} (world/field! w "dunes" g 1 "Lancers (Dan)")))
      (swap! (:state w) #(-> % (update :hosts update-vals (fn [h] (assoc h :energy 300.0))) (assoc :battery 2.0)))
      (is (= {:error "energy"} (world/field! w "marsh" g 1 "Lancers (Dan)")) "the robots' own energy doesn't count"))
    (swap! (:state w) assoc :battery 250.0)
    (let [before (battle/spendable (world/state w) "marsh")
          {:keys [ids]} (world/field! w "marsh" g 2 "Lancers (Dan)")
          s (world/state w)]
      (is (= 2 (count ids)))
      (is (every? #(= "Lancers (Dan)" (get-in s [:hosts % :line])) ids) "they found a line")
      (is (every? #(= "marsh" (get-in s [:hosts % :faction])) ids))
      (is (< (- before (battle/spendable s "marsh")) (+ 1 (* 2 battle/field-cost))) "paid for")
      (is (= "Lancers (Dan)" (:line (world/card w (first ids)))) "on its card")
      (is (= "Lancers (Dan)" (:line (world/public (get-in s [:hosts (first ids)])))) "and it goes through gates with it"))
    (is (map? (world/field! w "marsh" "zz not a genome" 1 "x")) "a bad genome is refused")
    (testing "pilot_field says why not"
      (is (re-find #"isn't here" (:error (data (tool ctx dan "pilot_field" {:genome "0c"})))))
      (is (re-find #"n is" (:error (data (tool ctx dan "pilot_field" {:genome "0c" :n 9}))))))))

(deftest a-founded-line-fades-from-its-factory-calibration
  (testing "upkeep by generation down the line"
    (is (= [0.25 0.5 0.75 0.875] (map #(battle/calibrated-upkeep {:line-gen %}) [0 1 2 3])))
    (is (= 1.0 (battle/calibrated-upkeep {})) "an ordinary robot pays it all"))
  (let [{:keys [w]} (system)
        g  (:genome (first (filter :pos (vals (:hosts (world/state w))))))
        _  (swap! (:state w) #(-> % (assoc :faction "marsh") (update :hosts update-vals (fn [h] (assoc h :energy 30.0))) (assoc :battery 250.0)))
        id (first (:ids (world/field! w "marsh" g 1 "Lancers (Dan)")))
        s  (world/state w)
        founder (get-in s [:hosts id])
        [_ child] (#'world/divide (:params s) s founder)
        [_ grandchild] (#'world/divide (:params s) s child)]
    (is (= 0 (:line-gen founder)))
    (is (= [1 "Lancers (Dan)"] ((juxt :line-gen :line) child)) "a child is a generation on")
    (is (= 2 (:line-gen grandchild)))
    (is (= 1 (:line-gen (world/public child))) "and takes it through gates")))

(deftest a-robot-shows-its-energy-budget
  (let [{:keys [ctx w dan]} (system)]
    (dotimes [_ 5] (world/tick! w))
    (let [s (world/state w)
          h (first (filter :budget (vals (:hosts s))))
          b (world/energy-budget (:params s) h)]
      (is (some? b) "a robot that has fed has a budget")
      (is (pos? (get-in b [:spends :base])) "it pays to live")
      (is (= (:max_age b) (get-in s [:params :max-age])))
      (is (< (Math/abs (- (:net b) (- (+ (get-in b [:earns :food]) (get-in b [:earns :solving]))
                                      (* (:pays_share b) (reduce + (vals (:spends b)))))))
             0.1)
          "net is earnings less what it pays")
      (is (= b (:budget (world/card w (:id h)))) "on its card")
      (is (some? (:budget (world/organism w (:id h)))) "and in `organism`"))
    (testing "field_guide gives the rules and every world's numbers"
      (let [g (data (tool ctx dan "field_guide" {}))]
        (is (string? (get-in g [:energy :spending])))
        (is (number? (get-in g [:worlds "home" :max_age])))))))

(deftest an-agent-watches-its-line-evolve
  (let [{:keys [ctx w dan]} (system)
        g  (:genome (first (filter :pos (vals (:hosts (world/state w))))))
        _  (swap! (:state w) #(-> % (assoc :faction "marsh") (update :hosts update-vals (fn [h] (assoc h :energy 30.0))) (assoc :battery 250.0)))
        ids (:ids (world/field! w "marsh" g 2 "Lancers (Dan)"))]
    (dotimes [_ 30] (world/tick! w))
    (let [d (pilot/lineage {:state (atom {:envs {"marsh" {:world w}}})} "Lancers (Dan)")]
      (is (= 2 (:fielded d)))
      (is (= (count g) (get-in d [:founder :length])) "it remembers the founder's design")
      (is (= (:alive d) (reduce + (map :alive (:generations d)))))
      (is (every? #(<= (:founders_genome %) (:alive %)) (:generations d))))
    (is (some? (world/line-record w "Lancers (Dan)")))
    (testing "the tool lists your lines, and refuses one that isn't here"
      (is (= ["Lancers (Dan)"] (map :line (:lines (data (tool ctx dan "pilot_lineage" {}))))))
      (is (= 2 (:fielded (data (tool ctx dan "pilot_lineage" {:line "Lancers"})))) "by its short name too")
      (is (re-find #"no line" (:error (data (tool ctx dan "pilot_lineage" {:line "Nobody"}))))))))

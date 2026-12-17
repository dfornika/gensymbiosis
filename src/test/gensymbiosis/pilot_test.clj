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
    (is (every? names ["pilot_robots" "pilot_inhabit" "pilot_release" "pilot_look" "pilot_order" "pilot_say"]))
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
    (is (re-find #"slow down" (:error (data (tool ctx dan "pilot_robots" {})))))))

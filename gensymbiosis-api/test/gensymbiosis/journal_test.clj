(ns gensymbiosis.journal-test
  "Runs against a real XTDB when GENSYMBIOSIS_TEST_DB_URL is set (CI starts
  one as a service container); otherwise it only checks that it's skipped."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.db :as db]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.journal :as journal]
            [gensymbiosis.page :as page]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.portals :as portals]
            [gensymbiosis.world :as world]))

(def url (System/getenv "GENSYMBIOSIS_TEST_DB_URL"))

(defn- fresh []
  (let [g (evolve/create {})]
    (let [p (page/create)]
      {:genome g :habitat (habitat/start! (habitat/create g)) :page p
       :portals (doto (portals/create p) portals/reset-portals!)})))

(deftest a-restart-gets-everything-back
  (if-not (seq url)
    (is (nil? (db/connect {:url url})) "no URL, no database")
    (let [d (db/connect {:url url})
          {g :genome h :habitat p :page ps :portals} (fresh)
          before (count (db/journal d))
          rec (journal/start! d g h p ps)
          program (cells/set-cell cells/known-good "draw" "(defn draw [db f] [])")]
      (evolve/define! g "habitat-step" "(fn [{:keys [world]}] (update world :n (fnil inc 0)))" {:author "test"})
      (evolve/define! g "shout" "(fn [s] (str/upper-case s))" {:author "test" :examples [{:input "a" :output "A"}]})
      (evolve/define! g "shout" "(fn [s] (str s \"!\"))" {:author "test"})
      (evolve/rollback! g "shout" {:author "test"})
      (habitat/set-world! h {:n 41 :cells #{[1 2]} :name "gaia"})
      (habitat/await-snapshot h #(= 41 (get-in % [:world :n])) 2000)
      (page/set-program! p program "test")
      (portals/add! ps {:kind "grow" :x 0.5 :y 0.5})
      (portals/update! ps "p1" {:to "p3"})
      (portals/run-chain ps "p1" [{:r 1 :hue 10}])
      (journal/stop! rec)
      (habitat/stop! h)
      (is (= (+ before 9) (count (db/journal d)))
          "3 defines, 1 rollback, 1 program, 2 portal changes, 1 batch of passages, 1 world")

      (testing "a new genome and habitat replay the journal"
        (let [{g2 :genome h2 :habitat p2 :page ps2 :portals} (fresh)
              summary (journal/replay! (db/connect {:url url}) g2 h2 p2 ps2)]
          (is (empty? (:broken summary)))
          (is (:world? summary))
          (is (:program? summary))
          (is (= program (:cells (page/program p2))) "the page's program came back")
          (is (= ["p1" "p2" "p3"] (map :id (portals/portals ps2))) "the portals came back")
          (is (= "p3" (:to (first (portals/portals ps2)))) "linked as they were")
          (is (<= 2 (count (:history @(:state ps2)))) "and the motes that went through them")
          (is (= {:result "A"} (evolve/invoke g2 "shout" "a")) "the rollback stuck")
          (is (= [1 2] (map :version (get-in (evolve/describe g2) ["shout" :versions]))))
          (is (= [{:input "a" :output "A"}]
                 (get-in (evolve/describe g2) ["shout" :versions 0 :examples])))
          (is (= {:n 41 :cells #{[1 2]} :name "gaia"}
                 (:world (habitat/await-snapshot h2 #(= 41 (get-in % [:world :n])) 2000))))
          (habitat/send! h2 {:type "tick"})
          (is (= 42 (get-in (habitat/await-snapshot h2 #(= 42 (get-in % [:world :n])) 2000) [:world :n]))
              "and the restored step runs")
          (habitat/stop! h2))))))

(deftest the-world-of-hosts-and-viruses-comes-back
  (when (seq url)
    (let [d (db/connect {:url url})
          {g :genome h :habitat p :page ps :portals} (fresh)
          w   (world/create)
          rec (journal/start! d g h p ps w)]
      (dotimes [_ 25] (world/tick! w))
      (journal/stop! rec)
      (habitat/stop! h)
      (let [{g2 :genome h2 :habitat p2 :page ps2 :portals} (fresh)
            w2 (world/create)
            summary (journal/replay! (db/connect {:url url}) g2 h2 p2 ps2 w2)]
        (is (:life? summary))
        (is (= (world/census w) (world/census w2)) "the same hosts and viruses, at the same tick")
        (habitat/stop! h2)))))

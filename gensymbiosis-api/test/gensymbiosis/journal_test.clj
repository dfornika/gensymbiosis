(ns gensymbiosis.journal-test
  "Runs against a real XTDB when GENSYMBIOSIS_TEST_DB_URL is set (CI starts
  one as a service container); otherwise it only checks that it's skipped."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.db :as db]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.journal :as journal]))

(def url (System/getenv "GENSYMBIOSIS_TEST_DB_URL"))

(defn- fresh []
  (let [g (evolve/create {})]
    {:genome g :habitat (habitat/start! (habitat/create g))}))

(deftest a-restart-gets-everything-back
  (if-not (seq url)
    (is (nil? (db/connect {:url url})) "no URL, no database")
    (let [d (db/connect {:url url})
          {g :genome h :habitat} (fresh)
          before (count (db/journal d))
          rec (journal/start! d g h)]
      (evolve/define! g "habitat-step" "(fn [{:keys [world]}] (update world :n (fnil inc 0)))" {:author "test"})
      (evolve/define! g "shout" "(fn [s] (str/upper-case s))" {:author "test" :examples [{:input "a" :output "A"}]})
      (evolve/define! g "shout" "(fn [s] (str s \"!\"))" {:author "test"})
      (evolve/rollback! g "shout" {:author "test"})
      (habitat/set-world! h {:n 41 :cells #{[1 2]} :name "gaia"})
      (habitat/await-snapshot h #(= 41 (get-in % [:world :n])) 2000)
      (journal/stop! rec)
      (habitat/stop! h)
      (is (= (+ before 5) (count (db/journal d))) "3 defines, 1 rollback, 1 world")

      (testing "a new genome and habitat replay the journal"
        (let [{g2 :genome h2 :habitat} (fresh)
              summary (journal/replay! (db/connect {:url url}) g2 h2)]
          (is (empty? (:broken summary)))
          (is (:world? summary))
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

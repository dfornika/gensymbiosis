(ns gensymbiosis.page-test
  (:require [clojure.core.async :as a]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.page :as page]
            [gensymbiosis.page.cells :as cells]))

(defn- take!! [ch] (first (a/alts!! [ch (a/timeout 1000)])))

(deftest the-known-good-program-is-shared-with-the-browser
  (is (= ["about" "palette" "controls" "setup" "portals" "life" "step" "draw" "tap"] (mapv :id cells/known-good)))
  (is (nil? (cells/problem cells/known-good)))
  (is (= cells/known-good (cells/parse (cells/unparse cells/known-good)))))

(deftest what-counts-as-a-program
  (is (cells/problem '({:id "a" :source ""})) "a vector")
  (is (cells/problem [{:id "A" :source ""}]) "lower-case ids")
  (is (cells/problem [{:id "a" :source 1}]) "string sources")
  (is (cells/problem [{:id "a" :source ""} {:id "a" :source ""}]) "different ids")
  (is (nil? (cells/problem [])))
  (is (= [{:id "a" :source "x"} {:id "b" :source "y"}]
         (-> [{:id "a" :source ""}] (cells/set-cell "a" "x") (cells/set-cell "b" "y")))))

(deftest program-changes-go-to-every-watcher
  (let [pg (page/create)
        w1 (page/watch! pg)
        w2 (page/watch! pg)
        cells [{:id "draw" :source "(defn draw [db f] [])"}]]
    (is (= cells/known-good (:cells (page/program pg))))
    (is (= {:error "a program is a vector of cells"} (page/set-program! pg {} "t")))
    (let [p (page/set-program! pg cells "t")]
      (is (= 1 (:version p)))
      (is (= {:kind :program :program p} (take!! w1)))
      (is (= {:kind :program :program p} (take!! w2))))
    (testing "forms are printed on the way out"
      (is (true? (page/push! pg '(page/log! "hi"))))
      (is (= {:kind :eval :code "(page/log! \"hi\")"} (take!! w1))))
    (page/unwatch! pg w1)
    (page/unwatch! pg w2)))

(deftest a-runaway-loop-gets-dropped
  (let [pg (page/create)
        sent (count (filter true? (repeatedly 200 #(page/push! pg "1"))))]
    (is (<= sent page/max-pushes-per-second))
    (is (pos? (:dropped @(:rate pg))))))

(deftest reports-reach-the-reflex
  (let [pg (page/create)
        got (promise)]
    (page/set-reflex! pg #(deliver got %))
    (page/report! pg {:motes 90})
    (is (= {:motes 90} (deref got 1000 :timeout)))
    (is (= [{:motes 90}] (map :data (page/reports pg))))))

(ns gensymbiosis.portals-test
  (:require [clojure.core.async :as a]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.page :as page]
            [gensymbiosis.portals :as portals]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- fresh []
  (let [pg (page/create)]
    (doto (portals/create pg) portals/reset-portals!)))

(defn- next-msg [ch pred]
  (loop []
    (let [[m port] (a/alts!! [ch (a/timeout 3000)])]
      (cond (not= port ch) nil
            (nil? m) nil
            (pred m) m
            :else (recur)))))

(deftest every-kind-compiles-and-runs
  (let [ps (fresh)]
    (doseq [{:keys [kind]} portals/kinds]
      (testing kind
        (let [{:keys [id error]} (portals/add! ps {:kind kind})]
          (is (nil? error))
          (let [{:keys [motes]} (portals/run-chain ps id [{:r 1 :hue 10 :vx 0.1 :vy 0.2 :notes ["C4" "E4"]}])]
            (is (vector? motes))
            (is (every? map? motes))))))))

(deftest what-the-built-in-portals-do
  (let [ps (fresh)]
    (is (= ["p1" "p2"] (map :id (portals/portals ps))) "known good: prism and transpose")
    (is (= [{:r 1.0 :hue 70.0 :trail ["p1"]}]
           (:motes (portals/run-chain ps "p1" [{:r 1 :hue 10}])))
        "the prism turns the hue by 60")
    (is (= ["D4" "G4"] (:notes (first (:motes (portals/run-chain ps "p2" [{:notes ["C4" "E4"]}])))))
        "transpose steps up the scale")
    (let [{id :id} (portals/add! ps {:kind "split"})]
      (is (= 2 (count (:motes (portals/run-chain ps id [{:r 1 :hue 100}])))) "split makes two"))
    (let [{id :id} (portals/add! ps {:kind "breed"})
          out (first (:motes (portals/run-chain ps id [{:r 1}])))]
      (is (seq? (:form out)) "breed gives a mote a program")
      (is (= 1 (:gen out))))))

(deftest chains-compose
  (let [ps (fresh)]
    (portals/update! ps "p1" {:to "p2"})
    (let [{:keys [exit hops motes]} (portals/run-chain ps "p1" [{:hue 0 :notes ["C4"]}])]
      (is (= "p2" exit))
      (is (= 2 hops))
      (is (= [{:hue 60.0 :notes ["D4"] :trail ["p1" "p2"]}] motes)))
    (testing "a loop stops when it comes back round"
      (portals/update! ps "p2" {:to "p1"})
      (is (= 2 (:hops (portals/run-chain ps "p1" [{:hue 0}])))))
    (testing "removing a portal drops links into it"
      (portals/remove! ps "p2")
      (is (nil? (:to (first (portals/portals ps))))))))

(deftest bad-code-is-refused-and-a-throw-loses-the-mote
  (let [ps (fresh)]
    (is (:error (portals/add! ps {:source "(fn [m] (System/exit 0))"})) "the guard says no")
    (is (:error (portals/update! ps "p1" {:source "(fn [x"})) "doesn't read")
    (is (= ["p1" "p2"] (map :id (portals/portals ps))) "nothing changed")
    (let [{id :id} (portals/add! ps {:source "(fn [{:keys [mote]}] (/ 1 0))"})]
      (is (= [] (:motes (portals/run-chain ps id [{:r 1}])))))
    (is (:error (portals/add! ps {:kind "nope"})))))

(deftest motes-come-out-in-the-pages
  (let [ps (fresh)
        ch (page/watch! (:page ps))]
    (with-redefs [portals/hop-ms 1]
      (is (true? (portals/through! ps "p1" [{:r 1 :hue 0}])))
      (is (false? (portals/through! ps "nope" [{:r 1}]))))
    (let [m (next-msg ch #(= :emerge (:kind %)))]
      (is (= "p1" (:portal m)))
      (is (= 60.0 (:hue (first (:motes m))))))
    (testing "a change to the portals is announced"
      (portals/add! ps {:kind "grow"})
      (is (= 3 (count (:portals (next-msg ch #(= :portals (:kind %))))))))))

(deftest the-past-comes-back
  (let [ps (fresh)]
    (portals/restore-history! ps [{:at 0 :portal "p1" :mote {:r 2.5 :hue 5}}])
    (let [{id :id} (portals/add! ps {:kind "past"})]
      (is (= 2.5 (:r (first (:motes (portals/run-chain ps id [{:r 1}])))))))))

(deftest the-server-plays-on-its-own
  (let [ps (fresh)
        ch (page/watch! (:page ps))]
    (with-redefs [portals/auto-ms 20 portals/hop-ms 1]
      (portals/start! ps)
      (is (next-msg ch #(= :emerge (:kind %))))
      (portals/set-auto! ps false)
      (portals/stop! ps))))

(deftest reset-brings-back-known-good
  (let [ps (fresh)]
    (portals/add! ps {:kind "grow"})
    (portals/remove! ps "p1")
    (portals/reset-portals! ps)
    (is (= ["p1" "p2"] (map :id (portals/portals ps))))))

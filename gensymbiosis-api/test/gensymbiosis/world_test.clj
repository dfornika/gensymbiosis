(ns gensymbiosis.world-test
  "The world of hosts and viruses that lives on the server."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.life.schema :as schema]
            [gensymbiosis.world :as world]))

(defn- run [w n] (dotimes [_ n] (world/tick! w)) (world/census w))

(deftest it-lives-and-keeps-going
  (let [w (world/create)
        c (run w 400)]
    (is (= 400 (:tick c)))
    (is (pos? (:hosts c)) "hosts are still alive")
    (is (= (:hosts c) (+ (:S c) (:I c) (:R c))))
    (is (every? schema/organism? (map world/public (vals (:hosts (world/state w))))))
    (is (every? schema/organism? (map world/public (vals (:viruses (world/state w))))))
    (is (seq (:lineage (world/state w))) "and it remembers who came from whom")))

(deftest it-runs-on-its-own
  (let [w (world/create)
        n (atom 0)]
    (world/on-tick! w (fn [_] (swap! n inc)))
    (swap! (:state w) assoc-in [:params :tick-ms] 5)
    (world/start! w)
    (try
      (Thread/sleep 300)
      (is (< 5 @n) "the scheduler ticks with nobody watching")
      (finally (world/stop! w)))))

(deftest organisms-arrive-through-portals
  (let [w  (world/create)
        h  {:id "h900001" :kind :host :genome '[(map (+ 5)) (tag (> 12) :divide)] :hue 120}
        bad {:id "h900002" :kind :host :genome '[(eval (System/exit 0))]}
        r  (world/arrive! w "p1" [h bad h])]
    (is (= ["h900001"] (:arrived r)) "once, however often it's sent")
    (is (= 1 (count (:refused r))))
    (is (= "p1" (:via (get-in (world/state w) [:hosts "h900001"]))))
    (testing "and leave through them"
      (world/can-migrate! w (constantly true))
      (let [out (atom [])]
        (world/on-emigrate! w #(swap! out conj %))
        (run w 64)
        (is (seq @out))
        (is (every? schema/organism? (map world/public @out)))))))

(deftest an-epidemiologist-can-intervene
  (let [w (world/create)]
    (is (:error (world/release! w :host "[(eval 1)]")))
    (let [o (world/release! w :virus "[(map inc) (tag odd? :virion)]")]
      (is (= :virus (:kind o)))
      (is (world/cull! w (:id o)))
      (is (not (world/cull! w (:id o)))))
    (is (pos? (world/vaccinate! w '[(tag odd? :virion)] 0.5)))
    (is (:error (world/set-params! w {:contact -1})))
    (world/set-params! w {:contact 0.2})
    (is (= 0.2 (:contact (world/params w))))))

(deftest it-saves-and-comes-back
  (let [w (world/create)
        _ (run w 50)
        saved (world/saveable (world/state w))
        w2 (world/create)]
    (is (world/restore! w2 (read-string (pr-str saved))))
    (is (= (world/census w) (world/census w2)))))

(deftest a-phylogeny-is-newick
  (let [w (world/create)
        _ (run w 200)
        t (world/phylogeny (world/state w) :virus 10)]
    (is (str/ends-with? t ";"))
    (is (= (count (filter #{\(} t)) (count (filter #{\)} t))))))

(deftest it-remembers-the-recently-dead
  (let [w (world/create)]
    (run w 200)
    (let [dead (vals (:dead (world/state w)))]
      (is (seq dead) "organisms die, and are remembered")
      (is (<= (count dead) (+ world/dead-size 50)))
      (is (every? (comp #{"old age" "starved" "infected a host" "expired" "stopped by an immune host"
                          "left through a portal" "culled"} :cause) dead))
      (let [d (first dead)
            o (world/organism w (:id d))]
        (is (false? (:alive o)))
        (is (= (:died d) (:died o)))
        (is (vector? (:ancestors o))))
      (when-let [v (first (filter :infected dead))]
        (is (= "infected a host" (:cause v)))))
    (is (true? (:alive (world/organism w (first (keys (:hosts (world/state w))))))))))

(deftest waiting-and-strains
  (let [w (world/create)]
    (testing "a world that isn't running is ticked while you wait"
      (let [{:keys [from to history]} (world/wait-ticks! w 7)]
        (is (= 7 (- (:tick to) (:tick from))))
        (is (= (range (inc (:tick from)) (inc (:tick to))) (map :tick history)))))
    (testing "a running world is waited on"
      (swap! (:state w) assoc-in [:params :tick-ms] 5)
      (world/start! w)
      (try
        (is (world/running? w))
        (let [{:keys [from to]} (world/wait-ticks! w 4 5000)]
          (is (<= 4 (- (:tick to) (:tick from)))))
        (finally (world/stop! w)))
      (is (not (world/running? w))))
    (testing "strains count free viruses and infections"
      (let [s (world/state w)
            {:keys [strains distinct viruses infected]} (world/strains s 100)]
        (is (= (count (:viruses s)) viruses))
        (is (= (count (filter :infection (vals (:hosts s)))) infected))
        (is (= distinct (count strains)))
        (is (= (+ viruses infected) (reduce + (map #(+ (:free %) (:infecting %)) strains))))))))

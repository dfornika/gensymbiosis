(ns gensymbiosis.ui.monitor-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure.string :as str]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.monitor :as monitor]))

(deftest the-ledger-names-the-world-most-outmatched
  (testing "nothing outmatched"
    (is (str/starts-with? (monitor/ledger-verdict [{:id "home" :variety {:gap 0.2}}]) "Responses keep pace"))
    (is (str/starts-with? (monitor/ledger-verdict []) "Responses keep pace")))
  (testing "the worst gap is named, with its counts"
    (let [line (monitor/ledger-verdict [{:id "home" :variety {:gap 0.6 :kinds 3 :responses 1}}
                                        {:id "marsh" :variety {:gap 1.5 :kinds 5 :responses 1}}])]
      (is (str/starts-with? line (str (places/name-of "marsh") " is outmatched: 5 kinds of threat against 1 kinds")))
      (is (str/includes? line "1.5 bits")))))

(deftest a-pain-alarm-says-where-it-hurts
  (let [line (monitor/log-line {:round 12 :by :algedonic :do :algedonic-alarm :env "marsh" :pain 0.23 :rounds 15})]
    (is (= "round 12, algedonic: algedonic-alarm marsh (infected share up 23 points, locked 15 rounds)" line))))

(deftest an-escalation-says-every-world-is-locked
  (let [line (monitor/log-line {:round 40 :by :algedonic :do :algedonic-escalation :env "marsh" :rounds 15})]
    (is (= "round 40, algedonic: algedonic-escalation from marsh: it hurt again after its lockdown, so every world is locked 15 rounds" line))))

(deftest the-scoreboard-names-the-leader-once-its-fair
  (is (str/starts-with? (monitor/score-verdict [{:setup "off" :rounds 50 :infected 0.3}] "off") "Running off."))
  (is (str/starts-with? (monitor/score-verdict [{:setup "rules" :rounds 30 :infected 0.12}
                                                {:setup "off" :rounds 5 :infected 0.05}] "rules")
                        "Running rules.") "five rounds aren't a race")
  (is (= "rules + pain leads: 12% infected on average over 30 rounds, against 31% for off."
         (monitor/score-verdict [{:setup "rules + pain" :rounds 30 :infected 0.12}
                                 {:setup "off" :rounds 50 :infected 0.31}] "off"))))

(deftest an-audit-says-what-was-reported-and-what-was-there
  (is (= "round 20, audit: audit marsh: counted 64 robots, reported 12%, really 26%, cost 2.0"
         (monitor/log-line {:round 20 :by :audit :do :audit :env "marsh" :counted 64 :estimate 0.12 :truth 0.26 :cost 2})))
  (is (= "round 10, audit: audit home: counted 40 robots, no report yet, really 5%, cost 2.0"
         (monitor/log-line {:round 10 :by :audit :do :audit :env "home" :counted 40 :estimate nil :truth 0.05 :cost 2}))))

(deftest gate-flaps-read-plainly
  (is (= "1 gate flap (changed again within 10 rounds)" (monitor/gate-flaps {:flaps 1 :damped 0 :hold 10})))
  (is (= "7 gate flaps (changed again within 10 rounds), 3 held back" (monitor/gate-flaps {:flaps 7 :damped 3 :hold 10}))))

(deftest allowances-read-plainly
  (is (= "allowances filling" (monitor/allowances {:allow {} :rationed 0})))
  (is (= "allowances home 0.4, marsh 3.2, 2 rationed"
         (monitor/allowances {:allow {:marsh 3.2 :home 0.4} :rationed 2}))))

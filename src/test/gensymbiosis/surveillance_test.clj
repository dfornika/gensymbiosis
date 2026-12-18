(ns gensymbiosis.surveillance-test
  "Watching the environments through samples, and acting on them."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.environments :as envs]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.surveillance :as sv]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- fresh []
  (doto (envs/create (world/create))
    (envs/define! envs/home envs/home-source)
    (envs/install-starters!)))

(defn- rounds [es n] (dotimes [_ n] (sv/round! es)) (sv/report es))

(defn- env-of [r id] (some #(when (= id (:id %)) %) (:envs r)))

(deftest samples-come-back-late
  (let [es (fresh)]
    (sv/set-scheme! es {:rate 0.5 :delay 5})
    (let [r (rounds es 4)]
      (is (every? (comp nil? :estimate) (:envs r)) "nothing back before the delay")
      (is (every? (comp pos? :in-flight) (:envs r))))
    (let [r (rounds es 3)
          home (env-of r "home")]
      (is (number? (:estimate home)))
      (is (pos? (:sampled home)))
      (is (<= 0 (:estimate home) 1))
      (is (number? (:truth home)) "without fog the truth is there too")
      (is (seq (:estimates home))))
    (testing "fog hides the truth"
      (sv/set-fog! es true)
      (let [r (sv/report es)]
        (is (:fog r))
        (is (not-any? :truth (:envs r))))
      (let [v (sv/through-fog es (envs/view es))]
        (is (:fog v))
        (is (not-any? :census (:envs v)))
        (is (every? #(contains? % :estimate) (:envs v)))))))

(deftest interventions-cost-and-act
  (let [es (fresh)]
    (testing "a gate shut and opened again"
      (let [before (some #(when (= ["marsh" "home"] [(:from %) (:to %)]) (:rate %)) (envs/links es))
            r (sv/intervene! es {:do :close-gate :from "marsh" :to "home"})]
        (is (= 3.0 (:cost r)))
        (is (not-any? #(= ["marsh" "home"] [(:from %) (:to %)]) (envs/links es)) "the link is gone")
        (is (= [{:from "marsh" :to "home" :rate before}] (:closed (sv/report es))))
        (sv/intervene! es {:do :open-gate :from "marsh" :to "home"})
        (is (= before (some #(when (= ["marsh" "home"] [(:from %) (:to %)]) (:rate %)) (envs/links es))))
        (is (empty? (:closed (sv/report es))))))
    (testing "a lockdown cuts contact, and lifts"
      (let [w (envs/world-of es "marsh")
            c (:contact (world/params w))]
        (is (:did (sv/intervene! es {:do :lockdown :env "marsh" :factor 0.5 :rounds 2})))
        (is (= (* 0.5 c) (:contact (world/params w))))
        (rounds es 3)
        (is (= c (:contact (world/params w))))))
    (testing "a signature update patches robots"
      (let [strain (-> (world/state (envs/world-of es "marsh")) :viruses vals first :genome
                       gensymbiosis.life.dna/hex)
            r (sv/intervene! es {:do :signature :env "marsh" :strain strain :share 0.5})]
        (is (pos? (get-in r [:result :patched])))
        (is (false? (get-in r [:result :leaky])))
        (sv/set-patch! es :leaky)
        (is (true? (get-in (sv/intervene! es {:do :signature :env "marsh" :strain strain :share 0.5}) [:result :leaky]))
            "a leaky patch when that's the setting")
        (is (= :leaky (:patch (sv/report es))))
        (sv/set-patch! es :blocking)))
    (testing "the budget limits what can be done"
      (sv/set-budget! es {:points 1})
      (is (re-find #"not enough budget" (:error (sv/intervene! es {:do :close-gate :from "home" :to "marsh"})))))
    (testing "bad actions say so"
      (is (:error (sv/intervene! es {:do :nuke})))
      (is (:error (sv/intervene! es {:do :close-gate :from "home" :to "nowhere"}))))
    (is (seq (:log (sv/report es))))))

(deftest the-controller-acts-by-itself
  (let [es (fresh)]
    (sv/set-scheme! es {:rate 1 :delay 0 :window 2})
    (testing "with an alarm of nearly nothing it patches everywhere it sees a strain"
      (sv/set-controller! es {:mode :rules :knobs {:alarm 0.05 :gate-at 0.9 :lockdown-at 1.0}})
      (sv/set-budget! es {:income 50})
      (doseq [id ["home" "marsh"]] (let [w (envs/world-of es id)] (dotimes [_ 60] (world/tick! w))))
      (rounds es 6)
      (is (nil? (get-in (sv/report es) [:controller :error])))
      (is (some #(and (= :signature (:do %)) (= :controller (:by %))) (:log (sv/report es)))))
    (testing "a controller can be rewritten, and a broken one is refused"
      (is (:error (sv/define-controller! es "(defn nope [] 1)")))
      (is (:error (sv/define-controller! es "(unbalanced")))
      (is (map? (sv/define-controller! es "(defn control [obs knobs] [{:do :close-gate :from \"home\" :to \"marsh\"}])")))
      (rounds es 1)
      (is (some #(= "home" (:from %)) (:closed (sv/report es)))))
    (testing "a controller that throws says so and changes nothing else"
      (sv/define-controller! es "(defn control [obs knobs] (throw (ex-info \"boom\" {})))")
      (rounds es 1)
      (is (re-find #"boom" (get-in (sv/report es) [:controller :error]))))))

(deftest the-homeostat-steps-when-out-of-bounds
  (let [es (fresh)]
    (sv/set-scheme! es {:rate 1 :delay 0 :window 1})
    ;; A limit nothing can stay under, and a controller that does nothing:
    ;; the uniselector has to keep stepping.
    (sv/define-controller! es "(defn control [obs knobs] [])")
    (sv/set-controller! es {:mode :ultrastable :ultrastable {:limit 0 :patience 2}})
    ;; Say marsh is a fifth infected, whatever the dice did to its outbreak,
    ;; so the worst estimate is over the limit every round.
    (with-redefs [sv/estimate (fn [_ id] (when (= "marsh" id) {:estimate 0.2 :sampled 10 :latent 0 :strains {}}))]
      (let [r (rounds es 8)]
        (is (pos? (get-in r [:controller :steps])))
        (is (some #(= :uniselector-step (:do %)) (:log r)))))))

(deftest settings-are-saved-with-the-environments
  (let [es (fresh)]
    (sv/set-scheme! es {:delay 20})
    (sv/set-fog! es true)
    (sv/define-controller! es "(defn control [obs knobs] [])")
    (sv/intervene! es {:do :close-gate :from "marsh" :to "home"})
    (let [saved (read-string (pr-str (envs/saveable es)))
          es2 (doto (envs/create (world/create)) (envs/define! envs/home envs/home-source))]
      (envs/restore! es2 saved)
      (sv/restore! es2 (:watch-saved @(:state es2)))
      (let [r (sv/report es2)]
        (is (= 20 (get-in r [:scheme :delay])))
        (is (:fog r))
        (is (= ["marsh"] (map :from (:closed r))))
        (is (= "(defn control [obs knobs] [])" (sv/controller-source es2)))))))

(deftest reset-puts-everything-back
  (let [es (fresh)
        rate (fn [] (some #(when (= ["marsh" "home"] [(:from %) (:to %)]) (:rate %)) (envs/links es)))
        before (rate)]
    (sv/intervene! es {:do :throttle :from "marsh" :to "home" :factor 0.1})
    (is (< (rate) before))
    (sv/reset-watch! es)
    (is (= before (rate)))))

(deftest robots-keep-apart-when-they-hear-of-infection
  (testing "the curve"
    (is (= 0.0 (sv/distancing 0 0.2 2)))
    (is (< 0.49 (sv/distancing 0.2 0.2 2) 0.51) "half way at the threshold")
    (is (> (sv/distancing 0.6 0.2 2) 0.85)))
  (let [es (fresh)
        marsh (envs/world-of es "marsh")]
    (is (zero? (:distancing (world/params marsh) 0)) "off by default")
    (sv/set-awareness! es {:on true :threshold 0.01 :k 2 :fatigue 0.01 :source "truth"})
    (let [infected? (pos? (:I (world/census marsh)))
          r (rounds es 5)
          m (env-of r "marsh")]
      (is (:on (:awareness r)))
      (when infected?
        (is (pos? (:distancing (world/params marsh))) "marsh robots keep apart")
        (is (pos? (:distancing m)))
        (is (> (:worry-at m) 0.01) "and tire of it")))
    (testing "saved and restored"
      (let [saved (read-string (pr-str (envs/saveable es)))]
        (is (get-in saved [:watch :awareness :on]))))
    (sv/set-awareness! es {:on false})
    (is (zero? (:distancing (world/params marsh))) "off puts contact back")))

(deftest pain-skips-the-samples
  (testing "the signal is the rise in the truth"
    (let [w {:truth {"marsh" [[1 0.1] [2 0.1] [3 0.3] [4 0.4]]}}]
      (is (< 0.29 (sv/pain w "marsh" 3) 0.31))
      (is (< 0.09 (sv/pain w "marsh" 1) 0.11))
      (is (= 0.0 (sv/pain {:truth {"marsh" [[1 0.5] [2 0.2]]}} "marsh" 3)) "a fall doesn't hurt")
      (is (= 0.0 (sv/pain w "nowhere" 3)))))
  (let [es (fresh)
        marsh (envs/world-of es "marsh")
        contact (:contact (world/params marsh))]
    (rounds es 2)
    (is (empty? (:locks (:watch @(:state es)))) "off by default")
    (sv/set-algedonic! es {:on true :jump 0.1 :rounds 5 :factor 0.5})
    (with-redefs [sv/pain (fn [_ id _] (if (= "marsh" id) 0.5 0.0))]
      (let [budget (get-in (sv/report es) [:budget :points])
            r (rounds es 1)]
        (is (= 1 (get-in r [:algedonic :alarms])))
        (is (< (Math/abs (- (* 0.5 contact) (:contact (world/params marsh)))) 1e-9) "marsh locked down at once")
        (is (number? (:locked (env-of r "marsh"))))
        (is (= "algedonic-alarm" (name (:do (first (:log r))))))
        (is (>= (get-in r [:budget :points]) budget) "free")
        (rounds es 1)
        (is (= 1 (get-in (sv/report es) [:algedonic :alarms])) "not again while locked")))
    (rounds es 6)
    (is (< (Math/abs (- contact (:contact (world/params marsh)))) 1e-9) "the lock lifts on the clock")
    (testing "saved"
      (is (get-in (read-string (pr-str (envs/saveable es))) [:watch :algedonic :on])))))

(deftest pain-that-comes-back-escalates
  (let [es (fresh)
        ids (envs/ids es)
        contact (into {} (for [id ids] [id (:contact (world/params (envs/world-of es id)))]))
        locked? (fn [] (set (keys (:locks (:watch @(:state es))))))]
    (rounds es 2)
    (sv/set-algedonic! es {:on true :jump 0.1 :rounds 3 :factor 0.5 :escalate true})
    (with-redefs [sv/pain (fn [_ id _] (if (= "marsh" id) 0.5 0.0))]
      (rounds es 1)
      (is (= #{"marsh"} (locked?)) "the first alarm locks only the place that hurts")
      (is (zero? (get-in (sv/report es) [:algedonic :escalations])))
      (rounds es 4)
      (let [r (sv/report es)]
        (is (= 2 (get-in r [:algedonic :alarms])) "it hurt again once the lock lifted")
        (is (= 1 (get-in r [:algedonic :escalations])))
        (is (= "off + pain + escalate" (:setup r)) "the scoreboard races it as its own setup")
        (is (= (set ids) (locked?)) "so every world is locked")
        (is (some #(= "algedonic-escalation" (name (:do %))) (:log r)))
        (doseq [id ids]
          (is (< (Math/abs (- (* 0.5 (contact id)) (:contact (world/params (envs/world-of es id))))) 1e-9)
              (str id " contact halved once"))))))
  (testing "off (the default), a repeat alarm stays local"
    (let [es (fresh)]
      (rounds es 2)
      (sv/set-algedonic! es {:on true :jump 0.1 :rounds 3})
      (with-redefs [sv/pain (fn [_ id _] (if (= "marsh" id) 0.5 0.0))]
        (rounds es 5)
        (is (= 2 (get-in (sv/report es) [:algedonic :alarms])))
        (is (zero? (get-in (sv/report es) [:algedonic :escalations])))
        (is (= #{"marsh"} (set (keys (:locks (:watch @(:state es)))))))))))

(deftest audits-count-a-random-world-and-cost
  (let [es (fresh)]
    (sv/set-scheme! es {:delay 30})
    (is (= {:on true :every 1 :cost 3.0} (sv/set-audit! es {:on true :every 0 :cost 3})) "every is at least 1")
    (let [before (get-in (sv/report es) [:budget :points])
          r (rounds es 1)
          audit (first (filter #(= :audit (:do %)) (:log r)))
          e (env-of r (:env audit))]
      (is audit "one world was audited")
      (is (= 1 (get-in r [:audit :audits])))
      (is (pos? (:counted audit)) "every robot there was counted")
      (is (= (:truth audit) (:estimate e)) "with no samples back yet, the estimate there is the count")
      (is (< (Math/abs (- (get-in r [:budget :points]) (+ before 1.0 -3.0))) 1e-9) "it cost 3, after the income of 1")
      (is (= 1 (count (remove (comp nil? :estimate) (:envs r)))) "the other worlds are still in the dark")
      (is (= "off + audits" (:setup r))))
    (testing "they stop when the budget runs dry"
      (sv/set-budget! es {:points 0 :income 0})
      (let [r (rounds es 3)]
        (is (= 1 (get-in r [:audit :audits])))))
    (testing "off by default and saved"
      (is (not (:on (:audit (sv/report (fresh))))))
      (is (get-in (read-string (pr-str (envs/saveable es))) [:watch :audit :on])))))

(deftest coordination-stops-gates-flapping
  (let [es (fresh)
        flaps #(get-in (sv/report es) [:coordination %])]
    (testing "without it, a gate shut and opened at once is a flap"
      (is (:did (sv/intervene! es {:do :close-gate :from "marsh" :to "home"} :controller)))
      (is (:did (sv/intervene! es {:do :open-gate :from "marsh" :to "home"} :controller)))
      (is (= 1 (flaps :flaps)))
      (is (zero? (flaps :damped))))
    (is (= {:on true :hold 5} (sv/set-coordination! es {:on true :hold 5})))
    (testing "with it, the controller has to wait"
      (rounds es 6)
      (is (:did (sv/intervene! es {:do :close-gate :from "marsh" :to "home"} :controller)) "the last change was long enough ago")
      (let [r (sv/intervene! es {:do :open-gate :from "marsh" :to "home"} :controller)]
        (is (re-find #"holds for 5" (:error r))))
      (is (= 1 (flaps :damped)))
      (is (= 1 (flaps :flaps)) "nothing changed, so no new flap")
      (is (re-find #"coordination" (:setup (sv/report es)))))
    (testing "a hand isn't held"
      (is (:did (sv/intervene! es {:do :open-gate :from "marsh" :to "home"})))
      (is (= 2 (flaps :flaps))))
    (testing "and after the hold the controller can act again"
      (rounds es 5)
      (is (:did (sv/intervene! es {:do :close-gate :from "marsh" :to "home"} :controller)))
      (sv/intervene! es {:do :open-gate :from "marsh" :to "home"}))
    (testing "off by default and saved"
      (is (not (:on (:coordination (sv/report (fresh))))))
      (is (get-in (read-string (pr-str (envs/saveable es))) [:watch :coordination :on])))))

(deftest the-rationer-shares-the-income-by-need
  (let [es (fresh)]
    (sv/set-scheme! es {:delay 0 :rate 1.0})
    (is (= {:on true :floor 0.1} (sv/set-ration! es {:on true})))
    (rounds es 1)
    (let [allow (get-in (sv/report es) [:ration :allow])]
      (is (= #{"home" "marsh" "highlands" "dunes" "canyon"} (set (keys allow))))
      (is (< (Math/abs (- 1.0 (reduce + (vals allow)))) 0.01) "one round's income, shared out")
      (is (= "off + rationing" (:setup (sv/report es)))))
    (testing "the controller can't spend past a world's allowance"
      (let [r (sv/intervene! es {:do :close-gate :from "marsh" :to "home"} :controller)]
        (is (re-find #"rationed" (:error r)))
        (is (= 1 (get-in (sv/report es) [:ration :rationed])))))
    (testing "a hand can"
      (is (:did (sv/intervene! es {:do :close-gate :from "marsh" :to "home"})))
      (sv/intervene! es {:do :open-gate :from "marsh" :to "home"}))
    (testing "once the allowance has filled, the controller can, and it's spent"
      (rounds es 12)
      (let [before (get-in (sv/report es) [:ration :allow "marsh"])]
        (when (>= before 3.0)
          (is (:did (sv/intervene! es {:do :close-gate :from "marsh" :to "home"} :controller)))
          (is (< (Math/abs (- (get-in (sv/report es) [:ration :allow "marsh"]) (- before 3.0))) 0.01)))))
    (testing "off by default and saved"
      (is (not (:on (:ration (sv/report (fresh))))))
      (is (get-in (read-string (pr-str (envs/saveable es))) [:watch :ration :on])))))

(deftest a-deep-scan-costs-robots-and-sees-sleepers
  (let [es (fresh)
        home (envs/world-of es "home")
        before (:hosts (world/census home))
        r (sv/intervene! es {:do :deep-scan :env "home" :n 5})]
    (is (= 3.5 (:cost r)))
    (is (= 5 (get-in r [:result :scanned])))
    (is (= (- before 5) (:hosts (world/census home))) "the robots are lost")
    (let [rep (sv/report es)]
      (is (= 5 (:sampled (env-of rep "home"))) "the results are in at once"))
    (testing "routine samples never see a sleeping virus"
      (sv/set-scheme! es {:rate 0.5 :delay 5})
      (rounds es 3)
      (let [pending (get-in @(:state es) [:watch :pending])]
        (is (seq pending))
        (is (not-any? :latent pending))))
    (is (:error (sv/intervene! es {:do :deep-scan})))))

(deftest the-variety-ledger-counts-bits
  (let [[a b c d] ["f00102030405060708" "f10102030405060708"      ; two macros, two kinds
                   "000102030405060708" "020102030405060708"]     ; no proteins, one kind
        w {:round 50
           :results {"home" [{:round 5 :strains {"ff" 9}}           ; too old
                             {:round 20 :strains {a 4 b 4}}
                             {:round 30 :strains {c 4 d 4}}]}
           :estimates {"home" [[20 0.05] [30 0.45] [40 0.45] [45 0.05]]}
           :log [{:round 8 :do :signature :env "home" :strain "ff"}  ; too old
                 {:round 21 :do :signature :env "home" :strain a}
                 {:round 22 :do :signature :env "home" :strain a}
                 {:round 23 :do :signature :env "marsh" :strain b}]}
        v (sv/variety w "home")]
    (testing "mutants that make the same proteins are one kind of threat"
      (is (= 4 (:strains v)))
      (is (= 3 (:kinds v)))
      (is (= 1.5 (:disturbance v))))
    (testing "one kind of response, however often, is no bits"
      (is (= 1 (:responses v)))
      (is (= 0.0 (:regulation v))))
    (testing "the gap is what the regulator can't answer, and the outcome wanders a bit"
      (is (= 1.5 (:gap v)))
      (is (= 1.0 (:outcome v)))))
  (testing "the report carries the ledger"
    (let [es (fresh)]
      (sv/set-scheme! es {:rate 0.5 :delay 1})
      (is (every? #(number? (get-in % [:variety :disturbance])) (:envs (rounds es 5)))))))

(deftest the-scoreboard-races-setups
  (let [es (fresh)]
    (rounds es 3)
    (sv/set-controller! es {:mode "rules"})
    (sv/set-algedonic! es {:on true})
    (let [r (rounds es 2)
          by (into {} (map (juxt :setup identity)) (:scores r))]
      (is (= "rules + pain" (:setup r)))
      (is (= #{"off" "rules + pain"} (set (keys by))))
      (is (= 3 (:rounds (by "off"))))
      (is (= 2 (:rounds (by "rules + pain"))))
      (is (every? #(<= 0 (:infected %) 1) (:scores r)))
      (is (= (sort (map :infected (:scores r))) (map :infected (:scores r))) "best first")
      (is (zero? (:points (by "off"))) "nobody spent anything with the controller off"))))

(ns gensymbiosis.world-test
  "The world of hosts and viruses that lives on the server."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.life.schema :as schema]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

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

(deftest the-same-seed-gives-the-same-world
  (let [once #(rng/with-seed 7 (fn [] (let [w (world/create)] (run w 150) (world/state w))))
        a (once)
        b (once)]
    (is (= (:hosts a) (:hosts b)))
    (is (= (:viruses a) (:viruses b)))
    (is (= (world/census-of a) (world/census-of b)))))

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

(deftest organisms-arrive-from-other-worlds
  (let [w  (world/create)
        h  {:id "h900001" :kind :host :genome '[(map (+ 5)) (tag (> 12) :divide)] :hue 120}
        bad {:id "h900002" :kind :host :genome '[(eval (System/exit 0))]}
        r  (world/arrive! w "p1" [h bad h])]
    (is (= ["h900001"] (:arrived r)) "once, however often it's sent")
    (is (dna/byte-genome? (get-in (world/state w) [:hosts "h900001" :genome])) "genes from before bytes become bytes")
    (is (= 1 (count (:refused r))))
    (is (= "p1" (:via (get-in (world/state w) [:hosts "h900001"]))))))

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
      (is (<= (count dead) (+ (* 2 world/dead-size) 50)))
      (is (<= (count (filter #(= :host (:kind %)) dead)) (+ world/dead-size 50))
          "as many robots, and as many viruses, kept apart")
      (is (every? (comp #{"old age" "starved" "infected a host" "expired" "stopped by an immune host"
                          "left for another world" "culled"} :cause) dead))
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

(deftest robots-are-read-from-bytes
  (let [w (world/create)
        s (world/state w)]
    (testing "every organism's genome is bytes, read into proteins at birth"
      (is (every? (comp dna/byte-genome? :genome) (concat (vals (:hosts s)) (vals (:viruses s)))))
      (is (every? #(= (:proteins %) (dna/proteins (:genome %))) (vals (:hosts s)))))
    (testing "the starters have programs, receptors and bodies"
      ;; Seeds are mutated, so one host may have lost a gene: most keep them all.
      (is (some #(and (seq (get-in % [:traits :programs]))
                      (seq (get-in % [:traits :receptors]))
                      (seq (get-in % [:traits :parts])))
                (vals (:hosts s)))))
    (testing "saves keep the bytes, not the proteins"
      (let [saved (world/saveable s)]
        (is (not-any? :proteins (vals (:hosts saved))))
        (let [w2 (world/create)]
          (world/restore! w2 (read-string (pr-str saved)))
          (is (= (:proteins (first (vals (:hosts s))))
                 (:proteins (get-in (world/state w2) [:hosts (key (first (:hosts s)))])))))))
    (testing "a world saved before bytes comes back as bytes"
      (let [old {:tick 5 :next 100 :params {} :viruses {}
                 :hosts {"h1" {:id "h1" :kind :host :genome '[(map (+ 5)) (tag (> 12) :divide)]
                               :energy 10.0 :age 1 :state :S :memory ['[(tag odd? :virion)]]}}}
            w2  (world/create)]
        (world/restore! w2 old)
        (let [h (get-in (world/state w2) [:hosts "h1"])]
          (is (dna/byte-genome? (:genome h)))
          (is (= '[(map (+ 5)) (tag (> 12) :divide)] (:proteins h)))
          (is (every? dna/byte-genome? (:memory h))))))))

(deftest a-program-runs-the-robot
  (let [w (world/create)]
    (swap! (:state w) assoc :hosts {} :viruses {})
    (world/set-params! w {:min-hosts 0 :spillover 100000 :mate 0 :mutation 0})
    (testing "a host whose only way to divide is its program divides"
      (let [h (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)))
                                        (macro reproduce 18)])]
        (swap! (:state w) assoc-in [:hosts (:id h) :energy] 30.0)
        (world/tick! w)
        (is (= 2 (count (:hosts (world/state w)))))))
    (testing "and one without a way to divide doesn't"
      (swap! (:state w) assoc :hosts {})
      (let [h (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)))])]
        (swap! (:state w) assoc-in [:hosts (:id h) :energy] 30.0)
        (world/tick! w)
        (is (= 1 (count (:hosts (world/state w)))))))
    (testing "resting eats nothing"
      (swap! (:state w) assoc :hosts {})
      (let [h (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)) (ldi 1) (st rest))])]
        (world/tick! w)
        (is (zero? (get-in (world/state w) [:hosts (:id h) :fed])))))))

(deftest viruses-need-a-coat-that-fits
  (let [w (world/create)]
    (swap! (:state w) assoc :hosts {} :viruses {})
    (world/set-params! w {:min-hosts 0 :spillover 100000 :contact 1.0 :recovery 0 :virus-mutation 0})
    (let [h3 (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)) (receptor 3))])]
      (testing "a coat that doesn't fit doesn't get in"
        (world/release! w :virus '[(gene (coat 12) (tag odd? :virion))])
        (dotimes [_ 5] (world/tick! w))
        (is (= :S (get-in (world/state w) [:hosts (:id h3) :state]))))
      (testing "one that fits (one bit off) does, and its bytes are written in between genes"
        (let [v (world/release! w :virus '[(gene (coat 2) (tag odd? :virion))])]
          (dotimes [_ 5] (world/tick! w))
          (let [h (get-in (world/state w) [:hosts (:id h3)])]
            (is (= :I (:state h)))
            (is (some #{'(coat 2)} (:proteins h)) "it makes the virus's proteins")
            (is (some #{'(receptor 3)} (:proteins h)) "and its own still")
            (is (dna/find-segment (:genome h) (:genome v)))))))
    (testing "a signature stops a virus"
      (swap! (:state w) assoc :hosts {} :viruses {})
      (let [h (world/release! w :host [(list 'gene '(map (mod 10)) '(map (+ 10)) '(receptor 3)
                                             (cons 'signature modules/worm-signature))])]
        (world/release! w :virus (:worm modules/virus-genomes))
        (dotimes [_ 5] (world/tick! w))
        (is (= :S (get-in (world/state w) [:hosts (:id h) :state])))
        (is (empty? (:viruses (world/state w))) "the virus is stopped")))))

(deftest integrase-stays
  (let [w (world/create)]
    (swap! (:state w) assoc :hosts {} :viruses {})
    (world/set-params! w {:min-hosts 0 :spillover 100000 :contact 1.0 :recovery 0 :virus-mutation 0})
    (let [h (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)) (receptor 5))])
          v (world/release! w :virus (:rootkit modules/virus-genomes))]
      (dotimes [_ 3] (world/tick! w))
      (is (= :I (get-in (world/state w) [:hosts (:id h) :state])))
      (world/set-params! w {:recovery 1.0})
      (world/tick! w)
      (let [h (get-in (world/state w) [:hosts (:id h)])]
        (is (= :R (:state h)) "it recovers")
        (is (dna/find-segment (:genome h) (:genome v)) "but the virus stays in its genome")))))

(deftest a-provirus-sleeps-and-wakes
  (let [w (world/create)]
    (swap! (:state w) assoc :hosts {} :viruses {})
    (world/set-params! w {:min-hosts 0 :spillover 100000 :contact 1.0 :recovery 0 :virus-mutation 0
                          :reactivation 0 :immunity-ticks 1000})
    (let [h (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)) (receptor 5))])
          _ (world/release! w :virus (:rootkit modules/virus-genomes))]
      (dotimes [_ 3] (world/tick! w))
      (world/set-params! w {:recovery 1.0})
      (world/tick! w)
      (world/set-params! w {:recovery 0})
      (let [host (get-in (world/state w) [:hosts (:id h)])]
        (is (:provirus host) "after recovery the virus sleeps in the genome")
        (is (= 1 (:latent (world/census w))))
        (is (seq (get-in host [:traits :timed])) "with a timed gene that wakes it"))
      (testing "when the wake gene's window comes round it's infected again"
        (dotimes [_ 140] (world/tick! w))
        (let [host (get-in (world/state w) [:hosts (:id h)])]
          (is (= :I (:state host)))
          (is (get-in host [:infection :reactivated?])))))))

(deftest a-virus-can-bring-its-own-macro
  (let [w (world/create)]
    (swap! (:state w) assoc :hosts {} :viruses {})
    (world/set-params! w {:min-hosts 0 :spillover 100000 :contact 1.0 :recovery 0 :virus-mutation 0})
    (let [h (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)) (receptor 3))])
          v (world/release! w :virus (:phage modules/virus-genomes) :macros (:phage modules/virus-macros))]
      (is (= {250 "burst"} (into {} (map (fn [[k m]] [(+ 240 k) (str (:name m))])) (:macros v))))
      (dotimes [_ 3] (world/tick! w))
      (let [host (get-in (world/state w) [:hosts (:id h)])]
        (is (= :I (:state host)))
        (is (some #(= '(tag pos? :virion) %) (:proteins host))
            "the host's ribosome reads the virus's byte with the virus's macro")))))

(deftest a-tournament-duels-every-pair-and-leaves-the-world-alone
  (let [w (world/create)
        s (world/state w)
        before (world/census w)
        r (world/tournament s (select-keys (world/entrants) [:imp :worm :gemini]) :runs 1 :ticks 40)]
    (is (= #{:imp :worm :gemini} (set (:names r))))
    (is (= 3 (count (:games r))) "every pair once")
    (is (every? #(and (number? (:a-score %)) (number? (:b-score %))) (:games r)))
    (is (every? #(or (nil? (:winner %)) (#{(:a %) (:b %)} (:winner %))) (:games r)))
    (is (= 40 (:ticks r)))
    (is (= before (world/census w)) "the world didn't move")
    (testing "with no contact nobody gets in, so it's a draw"
      (let [d (world/duel (assoc-in s [:params :contact] 0) (:imp (world/entrants)) (:worm (world/entrants)) 20)]
        (is (= (:a d) (:b d)))))))

(deftest the-sandbox-leaves-the-world-alone
  (let [w (world/create)
        s (world/state w)
        before (world/census w)
        host (world/sandbox s :host (:tinker modules/host-genomes) 50)
        virus (world/sandbox s :virus (:phage modules/virus-genomes) 50)]
    (is (= 50 (count (:rows host))))
    (is (seq (:proteins host)))
    (is (zero? (nth (first (:rows host)) 6)) "no viruses with a host alone")
    (is (= 50 (count (:rows virus))))
    (is (= before (world/census w)) "the world didn't move")
    (is (:error (world/sandbox s :host "(bogus" 10)))
    (is (= world/max-sandbox-ticks (count (:rows (world/sandbox s :host (:tinker modules/host-genomes) 99999)))))))

(deftest a-stale-timer-switch-is-dropped
  ;; A host re-read with fewer timed genes (a virus's macros can do that)
  ;; mustn't keep switches for genes it no longer has.
  (let [w (world/create)
        s (world/state w)
        h (world/read-organism s (assoc (world/new-host (:tinker modules/host-genomes)) :expressing #{0 3}))]
    (is (= #{} (:expressing h)))
    (swap! (:state w) assoc-in [:hosts "h1"] (assoc h :id "h1" :expressing #{0 3}))
    (is (map? (world/tick! w)) "and a tick with one doesn't fail")))

(deftest the-red-queen-slider-and-leaky-patches
  (testing "how far a coat may be from a receptor"
    (is (world/fits? 3 3 0))
    (is (not (world/fits? 3 2 0)) "with 0 bits it's a lock and key")
    (is (world/fits? 3 2 1))
    (is (not (world/fits? 0 15 3)))
    (is (world/fits? 0 15 4) "with 4 any coat fits"))
  (testing "a leaky patch lets the virus in"
    (let [w (world/create)
          v (first (vals (:viruses (world/state w))))
          n (world/vaccinate! w (:genome v) 1.0 :leaky? true)
          s (world/state w)]
      (is (pos? n))
      (is (every? #(= 1 (count (:patches %))) (vals (:hosts s))))
      (is (every? #(empty? (:memory %)) (vals (:hosts s))) "and leaves the immune memory alone")
      (is (number? (:shed (world/census w)))))))

(deftest the-census-counts-parasites
  (let [w (world/create)
        c (world/census w)]
    (is (pos? (:parasites c)) "the satellites start out free")
    (is (< (:parasites c) (:viruses c)))
    (let [st (world/strains (world/state w) 10)]
      (is (some :parasite (:strains st)))
      (is (some (complement :parasite) (:strains st))))))

(deftest a-world-can-have-its-own-genetic-code
  (let [w     (world/create)
        worm  (:worm modules/virus-genomes)
        coats #(get-in (world/read-organism % {:kind :virus :genome worm}) [:traits :coats])
        ;; Recoding rewrites every byte, operands too (see dna/recoding), so a
        ;; mutant that carries one of the reassigned bytes as an operand can
        ;; read differently afterwards. Compare the ones that carry none.
        plain? (fn [o] (not-any? #{144 145 146 147} (:genome o)))
        proteins #(into {} (keep (fn [[id o]] (when (plain? o) [id (:proteins o)]))) (:hosts %))
        before (proteins (world/state w))]
    (is (seq (coats (world/state w))) "a standard virus has a coat at home")
    (is (:error (world/set-params! w {:code 9})) "an unknown code is refused")
    (world/set-params! w {:code 1})
    (let [s (world/state w)]
      (testing "the robots and viruses here are recoded, so they read as before"
        (is (seq before))
        (is (= before (select-keys (proteins s) (keys before))))
        (is (every? (comp seq :coats :traits) (remove (comp empty? :coats :traits)
                                                     (vals (:viruses s))))))
      (testing "but a virus written in the standard code arrives with no coat"
        (is (empty? (coats s))))
      (testing "and new ones born here are written for the local code"
        (let [s' (world/seeded (:params s))]
          (is (every? #(not-any? #{144 145 146 147} (:genome %))
                      (filter #(= :virus (:kind %)) (vals (:viruses s')))))))
      (is (= 50 (:tick (run w 50))) "and it goes on living"))))

(deftest antivirus-can-get-bored
  (is (= 1.0 (world/alertness 0 100)) "with no habituation a signature always fires")
  (is (< (world/alertness 1 10) 0.1) "a bored one seldom does")
  (let [w (world/create)]
    (world/set-params! w {:habituation 1 :contact 1})
    ;; Whether the worm meets a warden is down to chance, so give it up to
    ;; 300 ticks to happen rather than a fixed 60.
    (loop [n 0]
      (when (and (< n 300) (or (< n 60) (empty? (world/boredom (world/state w)))))
        (world/tick! w)
        (recur (inc n))))
    (let [b (world/boredom (world/state w))]
      (is (seq b) "the wardens' worm signature has fired, and got bored")
      (is (every? #(< 0 (:alert %) 1) b)))
    (world/set-params! w {:boredom-decay 0.5 :contact 0})
    (dotimes [_ 30] (world/tick! w))
    (is (empty? (world/boredom (world/state w))) "and rested, it forgets")))

(def ^:private abacus
  "A robot that eats, divides, and leaves food + clock in m0."
  "[(map (+ 5)) (program (ld energy) (cmpi 22) (blt 2) (ldi 1) (st divide))
    (program (ld food) (add clock) (st m0)) (part :wheel) (receptor 3)]")

(deftest worlds-can-pay-for-sums
  (testing "the tasks read the memory at the end of a tick"
    (is (= #{:echo} (world/solved {'m0 7 'random 7 'food 1 'clock 1})))
    (is (= #{:double} (world/solved {'m0 14 'random 7 'food 1 'clock 1})))
    (is (= #{:sum} (world/solved {'m0 4 'random 200 'food 1 'clock 3})))
    (is (= #{:double :sum} (world/solved {'m0 0 'random 128 'food 255 'clock 1})) "both wrap"))
  (doseq [code [0 1]]
    (testing (str "a robot whose firmware does the sum is paid for it, in code " code)
      (let [paid (world/create)
            unpaid (world/create)]
        (doseq [w [paid unpaid]]
          (world/set-params! w {:code code :food-value 0 :metabolism 1 :gene-cost 0 :byte-cost 0 :cpu-cost 0 :step-cost 0}))
        (world/set-params! paid {:reward-sum 5})
        (let [ids (mapv #(:id (world/release! % :host abacus)) [paid unpaid])
              _ (doseq [w [paid unpaid]] (world/tick! w))
              [p u] (map (fn [w id] (get-in (world/state w) [:hosts id])) [paid unpaid] ids)]
          ;; Echo (memory equal to the random byte) can come up by chance,
          ;; one time in 256, so only the sum is certain.
          (is (every? :sum [(:solved p) (:solved u)]))
          (is (some #{"sum"} (:solved (world/public p))))
          (is (pos? (:solvers (world/census paid))))
          (is (< 4.9 (- (:energy p) (:energy u)) 5.1) "the reward, and nothing else"))))))

(deftest hungry-robots-can-have-wilder-children
  (testing "no stress, no change"
    (is (= 1.0 (world/stress-factor {:stress-mutation 4} {})))
    (is (= 1.0 (world/stress-factor {:stress-mutation 0} {:stress 1.0}))))
  (testing "stress multiplies the mutation rate, up to 1 + stress-mutation"
    (is (= 3.0 (world/stress-factor {:stress-mutation 4} {:stress 0.5})))
    (is (= 5.0 (world/stress-factor {:stress-mutation 4} {:stress 3.0}))))
  (testing "stress builds in robots that go hungry"
    (let [w (world/create)]
      ;; Nothing to eat, and nothing costs anything, so they stay alive.
      (world/set-params! w {:nutrients 0 :metabolism 0 :min-hosts 0 :gene-cost 0 :byte-cost 0
                            :step-cost 0 :cpu-cost 0 :move-cost 0 :virion-cost 0 :contact 0})
      (dotimes [_ 30] (world/tick! w))
      (let [hs (vals (:hosts (world/state w)))]
        (is (seq hs))
        (is (every? #(> (:stress %) 0.5) hs) "after 30 ticks with no food")
        (is (= (count hs) (:stressed (world/census w))))))))

(deftest viruses-can-steal-cycles
  (let [p {:cpu-budget 64 :cycle-theft 0.5}
        long-one {:infection {:genes (vec (repeat dna/max-virus-bytes 1))}}
        short-one {:infection {:genes (vec (repeat (quot dna/max-virus-bytes 4) 1))}}]
    (testing "nothing is taken from a healthy robot, or when theft is off"
      (is (zero? (world/theft p {})))
      (is (zero? (world/theft (assoc p :cycle-theft 0) long-one))))
    (testing "a longer virus takes more"
      (is (= 32 (world/theft p long-one)))
      (is (= 8 (world/theft p short-one)))
      (is (= 64 (world/theft (assoc p :cycle-theft 5) long-one)) "never more than the whole budget")))
  (testing "the census says how much is taken, only when theft is on"
    (let [w (world/create)]
      (world/tick! w)
      (is (nil? (:theft (world/census w))))
      (world/set-params! w {:cycle-theft 0.5})
      (world/tick! w)
      (let [c (world/census w)]
        (is (<= 0.0 (:theft c) 0.5))
        (is (number? (:virus-bytes c)))))))

(deftest the-slicer-gives-cpu-by-size
  (let [p {:cpu-budget 64}
        small {:genome (vec (repeat 16 1))}
        big {:genome (vec (repeat 64 1))}]
    (is (= 64 (world/cpu-budget p small) (world/cpu-budget (assoc p :slicer 0) big)) "off: the same for everyone")
    (is (= 32 (world/cpu-budget (assoc p :slicer 1) small)))
    (is (= 128 (world/cpu-budget (assoc p :slicer 1) big)))
    (is (= 256 (world/cpu-budget (assoc p :slicer 3) big)) "never more than 4 times the budget")))

(deftest spillover-viruses-can-copy-themselves
  ;; A spillover virus sheds either with a tag on what its host eats or
  ;; with a program that sheds on hungry ticks too. Either way it copies
  ;; itself, and the shedding gene is never cut off by the length limit.
  (let [w  (world/create)
        s  (world/state w)
        hs (vec (vals (:hosts s)))
        gs (repeatedly 200 #(#'world/spillover-genome s (rand-nth hs)))
        ps (map #(dna/proteins % (world/macros s)) gs)]
    (is (every? #(<= (count %) dna/max-virus-bytes) gs))
    (is (every? lab/replicator? ps) "none is a parasite")
    (is (some (fn [p] (some #(re-find #"\(st shed\)" (pr-str %)) p)) ps) "some shed from a program")
    (is (some (fn [p] (some #(re-find #":virion" (pr-str %)) p)) ps) "and some with a tag")))

(deftest a-robot-has-a-gene-card
  (let [w (world/create)]
    (swap! (:state w) assoc :hosts {} :viruses {})
    (world/set-params! w {:min-hosts 0 :spillover 100000 :contact 1.0 :recovery 0 :virus-mutation 0})
    (let [h (world/release! w :host '[(gene (map (mod 10)) (map (+ 10)) (receptor 3))])
          c (world/card w (:id h))]
      (is (= (:id h) (:id c)))
      (is (pos? (:length c)))
      (is (seq (:genes c)) "its genes, one by one")
      (is (every? #(contains? % :on) (:genes c)))
      (is (some #(= :surface (:role %)) (:genes c)) "the receptor gene is on its surface")
      (is (nil? (:virus c)) "no virus yet")
      (is (= {} (:lost c)))
      (testing "once a virus is in, the card shows where"
        (world/release! w :virus '[(gene (coat 2) (tag odd? :virion))])
        (dotimes [_ 5] (world/tick! w))
        (let [c (world/card w (:id h))]
          (is (= :I (get-in (world/state w) [:hosts (:id h) :state])))
          (is (:virus c))
          (is (<= 0 (get-in c [:virus :at]) (:length c))))))
    (is (nil? (world/card w "nobody")))))

(deftest a-robot-with-a-timed-gene-has-a-gene-card
  (let [w (world/create)]
    (swap! (:state w) assoc :hosts {} :viruses {})
    (world/set-params! w {:min-hosts 0})
    (let [h (world/release! w :host '[(gene (timer 8 2) (map inc) (receptor 3)) (gene (part :wheel))])
          c (world/card w (:id h))]
      (is (some #(= 'timed (first %)) (filter seq? (get-in (world/state w) [:hosts (:id h) :proteins])))
          "the first gene is timed")
      (is (= (:id h) (:id c)) "and the card still comes")
      (is (= 2 (count (:genes c)))))))

(deftest viruses-write-themselves-in-where-they-get-read
  ;; A robot that jams its ribosome with a halt early on can't hide a
  ;; virus in the unread tail: the virus goes in before the halt.
  (let [w     (world/create)
        s     (world/state w)
        g     (dna/assemble '[(gene (part :wheel) (receptor 3)) start (part :arm) halt stop
                              (gene (part :dish)) (gene (part :wheel)) (gene (part :wheel))])
        host  (assoc (world/read-organism s (world/new-host g)) :id "h1" :state :S)
        shed  (dna/assemble '[(gene (coat 3) (program (ld energy) (cmpi 1) (blt 2) (ldi 1) (st shed)))])
        virus (assoc (world/new-virus shed) :id "v1")
        s     (-> s (assoc-in [:params :knockout] 0) (assoc-in [:hosts "h1"] host) (assoc-in [:viruses "v1"] virus))]
    (dotimes [_ 30]
      (let [h (get-in (@#'world/infect s virus host) [:hosts "h1"])]
        (is (<= (get-in h [:infection :at]) (dna/read-limit g)))
        (is (some #(re-find #"shed" (pr-str %)) (get-in h [:traits :programs])))))))

(deftest a-virus-makes-its-host-sick
  (let [s    (world/seeded)
        p    (:params s)
        h    (-> (first (vals (:hosts s))) (assoc :energy 20.0) (dissoc :infection))
        sick (assoc h :state :I :infection {:virus "v1" :genes [1 2 3] :since 0})
        feed (fn [x] (:energy (first (#'world/feed p x [] {:motors {} :cpu-steps 0 :moved? false}))))]
    (is (pos? (:infected-cost p)))
    (is (< (feed sick) (feed h)) "an infected robot burns more energy each tick")
    (is (= (:infected-cost p) (get-in (first (#'world/feed p sick [] {:motors {} :cpu-steps 0 :moved? false}))
                                      [:budget :sickness])))))

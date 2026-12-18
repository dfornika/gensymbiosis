(ns gensymbiosis.surveillance
  "Network monitoring: watching the environments only through samples,
  and acting on what the samples say.

  Every round (half a second, the migration step) each environment's robots are sampled at
  random (`:rate`, the chance per robot); each sample is read (infected
  or not, and the firmware of what's infecting it) and the result comes
  back `:delay` rounds later. Estimates of prevalence come from the last
  `:window` rounds of results, so they're noisy and late, and that lag is
  the point: control through a delay is what makes feedback loops swing.

  Interventions cost points from a budget that refills each round:

    :signature   an antivirus signature update: a share of an
                 environment's robots learn a strain (`world/vaccinate!`)
    :close-gate  shut a link between two environments (remembered, so
    :throttle    :open-gate puts it back); throttle cuts it to a fraction
    :open-gate
    :lockdown    cut contact in an environment to a fraction for a while
    :deep-scan   take `n` robots apart for a thorough look: it costs them,
                 but the result is back at once, and only it sees a virus
                 asleep in the firmware (routine samples miss proviruses)

  With awareness on, robots keep apart by themselves as the infection they
  hear about rises: contact is cut by 1/(1 + (p/threshold)^k), where p is
  the estimate (or, if :source is :truth, the true share). Keeping apart
  wears thin: the threshold creeps up by :fatigue a round while robots are
  keeping apart, and back down when they aren't.

  A controller can do this by itself. It's a small Clojure namespace,
  gensymbiosis.control, that anyone with the token can rewrite while it
  runs, defining (control observation knobs) -> actions. In `:rules`
  mode it runs with the knobs as set; in `:ultrastable` mode it is
  wrapped in Ashby's homeostat: when the essential variable (the worst
  estimated prevalence) stays past its limit for `:patience` rounds, the
  knobs are drawn again at random, a step of the uniselector, until a
  setting is found that keeps it in bounds.

  With fog on, the pages see the environments only through these
  estimates (see `through-fog`)."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [clojure.string :as str]
            [clojure.tools.logging :as log]
            [gensymbiosis.environments :as envs]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]
            [gensymbiosis.world :as world]))

;; ---------------------------------------------------------------------------
;; Settings

(def default-scheme
  {:rate 0.05     ; chance a robot is sampled each round
   :delay 8       ; rounds before a sample's result comes back
   :window 10     ; rounds of results an estimate is made from
   :max-per-round 24})

(def scheme-limits
  {:rate [0 1] :delay [0 120] :window [1 60] :max-per-round [1 200]})

(def default-knobs
  "What the default controller reads: the prevalence that raises the
  alarm, the share a signature update reaches, the prevalence that shuts
  the gates out, and the one that locks a place down."
  {:alarm 0.3 :share 0.3 :gate-at 0.45 :lockdown-at 0.6})

(def knob-ranges
  "Where the uniselector draws knobs from."
  {:alarm [0.05 0.6] :share [0.05 0.8] :gate-at [0.1 0.9] :lockdown-at [0.2 1.0]})

(def default-ultrastable {:limit 0.35 :patience 15})

(def costs
  "What each intervention costs, as a function of the action."
  {:signature  (fn [{:keys [share]}] (+ 2.0 (* 20.0 share)))
   :close-gate (constantly 3.0)
   :throttle   (constantly 1.0)
   :open-gate  (constantly 0.0)
   :lockdown   (fn [{:keys [factor rounds]}] (* 0.5 rounds (- 1.0 factor)))
   :deep-scan  (fn [{:keys [n]}] (+ 1.0 (* 0.5 n)))})

(def default-awareness
  {:on false :threshold 0.2 :k 2 :fatigue 0.002 :source :estimate})

;; Stafford Beer's algedonic channel: a pain signal that skips the
;; sampling, the lag and the controller. When the share of robots that are
;; really infected somewhere rises by more than :jump over :span rounds,
;; that place is locked down at once, free, for :rounds rounds. It's fast
;; and it's crude: it says where it hurts, not which strain. With :escalate,
;; a place that hurts again within :rounds of its lockdown lifting (so the
;; lockdown didn't fix it) locks every world down, as Beer's alarm goes up
;; the chain when nothing lower down deals with it. It's off by default: in
;; paired runs it locked worlds that didn't need it and cost robots.
(def default-algedonic
  {:on false :jump 0.15 :span 3 :factor 0.3 :rounds 15 :escalate false})

(def default-budget {:points 40.0 :income 1.0 :cap 200.0})

;; Beer's System 3*: the sporadic audit. Every :every rounds the centre
;; pays :cost to count one world it picks at random, every robot, there
;; and then, and files the count with the samples, so a stale or unlucky
;; estimate there snaps towards the truth. It checks the reports rather
;; than replacing them.
(def default-audit {:on false :every 10 :cost 2.0})

(def default-coordination
  "Beer's System 2, coordination: with it on, a gate the controller has just
  shut, opened or throttled holds for :hold rounds before the controller
  may change it again, which damps flapping. A hand on the panel isn't held."
  {:on false :hold 10})

(def ^:private gate-actions #{:close-gate :open-gate :throttle})

(def default-ration
  "Beer's System 3, resource allocation, as a dose rationer: with it on,
  each world has an allowance of points that fills every round with its
  share of the income, shared out by how infected it's reported to be
  (with a floor of :floor each), and the controller can't spend more on a
  world than its allowance. A hand on the panel isn't rationed."
  {:on false :floor 0.1})

(def history-size 240)
(def log-size 60)
(def max-actions-per-round 4)
(def control-timeout-ms 200)
(def define-timeout-ms 2000)
(def max-source-chars 20000)

(def default-controller-source
  ";; The controller. Each round, if a mode is on, (control observation knobs)
;; is called and returns actions to take. The observation:
;;   {:round n :budget points
;;    :envs {\"marsh\" {:estimate 0.4      ; share of samples infected (nil: none yet)
;;                     :sampled 31        ; samples the estimate is made from
;;                     :trend 0.05        ; change over the window
;;                     :top \"0a 1b ...\"   ; the commonest strain seen, as hex
;;                     :links [{:to \"home\" :rate 0.05}]
;;                     :locked? false
;;                     :patched-at 112}}  ; the round it was last patched, or nil
;;    :closed [{:from \"marsh\" :to \"home\"}]}
;; Actions are maps:
;;   {:do :signature :env \"marsh\" :strain hex :share 0.3}
;;   {:do :close-gate :from \"marsh\" :to \"home\"}  {:do :open-gate ...}
;;   {:do :throttle :from \"marsh\" :to \"home\" :factor 0.2}
;;   {:do :lockdown :env \"marsh\" :factor 0.3 :rounds 20}
;; Each costs points (see the panel); one the budget can't pay is skipped.

(defn control [{:keys [round envs closed]} {:keys [alarm share gate-at lockdown-at]}]
  (concat
   ;; Patch the commonest strain where it's spreading, then give the
   ;; patch time to show in the samples (they come back late).
   (for [[id {:keys [estimate top patched-at]}] envs
         :when (and estimate top (> estimate alarm)
                    (or (nil? patched-at) (>= (- round patched-at) 10)))]
     {:do :signature :env id :strain top :share share})
   ;; Shut the gates out of a bad place...
   (for [[id {:keys [estimate links]}] envs
         :when (and estimate (> estimate gate-at))
         {:keys [to rate]} links
         :when (pos? rate)]
     {:do :close-gate :from id :to to})
   ;; ...and open them once it's calmer.
   (for [{:keys [from to]} closed
         :let [e (get-in envs [from :estimate])]
         :when (and e (< e (/ alarm 2)))]
     {:do :open-gate :from from :to to})
   ;; Lock down a place that's past saving by other means.
   (for [[id {:keys [estimate locked?]}] envs
         :when (and estimate (> estimate lockdown-at) (not locked?))]
     {:do :lockdown :env id :factor 0.3 :rounds 20})))
")

;; ---------------------------------------------------------------------------
;; State: kept in the environments' state, under :watch, so it's saved
;; with them. The controller's function lives beside it.

(defn- fresh []
  {:round 0
   :scheme default-scheme
   :fog false
   :budget default-budget
   :pending []
   :results {}       ; env -> [{:round :sampled :positive :latent :strains {hex n}}]
   :truth {}         ; env -> [[round prevalence]]
   :estimates {}     ; env -> [[round estimate]]
   :closed {}        ; [from to] -> the rate it had
   :locks {}         ; env -> {:until round :contact the contact it had}
   :log []
   :spent 0.0
   :awareness default-awareness
   :caution {}       ; env -> {:threshold now :distancing now}
   :algedonic default-algedonic
   :alarms 0
   :audit default-audit
   :coordination default-coordination
   :ration default-ration
   :controller {:mode :off :source default-controller-source :knobs default-knobs
                :ultrastable default-ultrastable :steps 0 :out 0 :error nil}})

(defonce ^:private control-fns (atom {}))

(defn- watch [es] (or (:watch @(:state es)) (fresh)))

(defn- swap-watch! [es f & args]
  (:watch (swap! (:state es) (fn [s] (assoc s :watch (apply f (or (:watch s) (fresh)) args))))))

(defn- clamp [[lo hi] x] (max lo (min hi x)))

(defn- ordered-ids [es] (let [ids (envs/ids es)] (cons envs/home (sort (remove #{envs/home} ids)))))

(defn- r3 [x] (some-> x double (* 1000) Math/round (/ 1000.0)))

(defn- conj-last [v n x] (let [v (conj (vec v) x)] (if (> (count v) n) (subvec v (- (count v) n)) v)))

;; ---------------------------------------------------------------------------
;; The controller's namespace

(def control-ns 'gensymbiosis.control)

(defn- evaluate [source]
  (remove-ns control-ns)
  (let [n (create-ns control-ns)]
    (envs/with-timeout define-timeout-ms
      (fn []
        (binding [*ns* n]
          (refer 'clojure.core)
          (alias 'str 'clojure.string)
          (alias 'dna 'gensymbiosis.life.dna)
          (doseq [f (envs/read-forms source)] (eval f)))))
    (some-> (ns-resolve n 'control) var-get)))

(defn define-controller!
  "Rewrite the controller from `source`, which must define (control
  observation knobs). Returns the controller's settings, or {:error ...};
  on an error the old controller stays."
  [es source]
  (cond
    (not (string? source)) {:error "source must be text"}
    (> (count source) max-source-chars) {:error (str "source is longer than " max-source-chars " characters")}
    :else
    (let [r (try (let [f (evaluate source)]
                   (if (fn? f) {:fn f} {:error "the source should define (defn control [observation knobs] ...)"}))
                 (catch Throwable t {:error (str (.getSimpleName (class t)) ": " (ex-message t))}))]
      (if (:error r)
        (do (try (evaluate (get-in (watch es) [:controller :source]))
                 (catch Throwable _ nil))
            r)
        (do (swap! control-fns assoc es (:fn r))
            (:controller (swap-watch! es assoc-in [:controller :source] source)))))))

(defn- control-fn [es]
  (or (get @control-fns es)
      (let [f (try (evaluate (get-in (watch es) [:controller :source] default-controller-source))
                   (catch Throwable t (log/warn t "the saved controller doesn't load; using the default")
                     (evaluate default-controller-source)))]
        (swap! control-fns assoc es f)
        f)))

;; ---------------------------------------------------------------------------
;; Settings

(defn set-scheme!
  "Change the sampling scheme (any of :rate :delay :window
  :max-per-round). -> the scheme, or {:error ...}"
  [es changes]
  (let [bad (remove (fn [[k v]] (and (scheme-limits k) (number? v))) changes)]
    (if (seq bad)
      {:error (str "unknown settings or values that aren't numbers: " (pr-str (into {} bad))
                   "; the scheme has " (pr-str (sort (keys scheme-limits))))}
      (:scheme (swap-watch! es update :scheme
                            (fn [sc] (reduce (fn [sc [k v]]
                                               (assoc sc k (cond-> (clamp (scheme-limits k) v)
                                                             (not= k :rate) long)))
                                             sc changes)))))))

(defn set-controller!
  "Change the controller's mode (:off :rules :ultrastable), its knobs, or
  the ultrastable limit and patience. -> its settings, or {:error ...}"
  [es {:keys [mode knobs ultrastable]}]
  (let [mode (some-> mode name keyword)]
    (cond
      (and mode (not (#{:off :rules :ultrastable} mode))) {:error "mode is off, rules or ultrastable"}
      (and knobs (not (every? (fn [[k v]] (and (knob-ranges k) (number? v))) knobs)))
      {:error (str "knobs are " (pr-str (sort (keys knob-ranges))) ", numbers")}
      :else
      (:controller
       (swap-watch! es update :controller
                    (fn [c] (cond-> c
                              mode (assoc :mode mode :out 0)
                              knobs (update :knobs merge (into {} (for [[k v] knobs] [k (clamp (knob-ranges k) v)])))
                              ultrastable (update :ultrastable merge
                                                  (cond-> {}
                                                    (number? (:limit ultrastable)) (assoc :limit (clamp [0 1] (:limit ultrastable)))
                                                    (number? (:patience ultrastable)) (assoc :patience (long (clamp [1 600] (:patience ultrastable))))))
                              mode (assoc :error nil))))))))

(defn set-patch!
  "How signature updates work when an action doesn't say: :blocking (the
  robot is immune to the strain, the default) or :leaky (the strain still
  gets in and copies itself, but no longer crashes the robot)."
  [es kind]
  (if (#{"blocking" "leaky" :blocking :leaky} kind)
    (:patch (swap-watch! es assoc :patch (keyword kind)))
    {:error "a patch is blocking or leaky"}))

;; ---------------------------------------------------------------------------
;; Awareness: robots keep apart by themselves

(declare estimate)

(defn distancing
  "How far robots keep apart when the infection they hear about is `p` and
  they start to worry around `threshold`: 1 - 1/(1 + (p/threshold)^k)."
  [p threshold k]
  (if (and (number? p) (pos? p))
    (- 1.0 (/ 1.0 (+ 1.0 (Math/pow (/ p (max 1e-6 threshold)) k))))
    0.0))

(defn set-awareness!
  "Turn awareness on or off and tune it: :threshold (where robots start to
  worry, 0.01-1), :k (how sharply, 0.5-8), :fatigue (how fast the threshold
  creeps up while they keep apart, 0-0.05 a round) and :source (:estimate,
  what the lab reports, or :truth)."
  [es {:keys [on threshold k fatigue source]}]
  (let [a (:awareness
           (swap-watch! es update :awareness
                        (fn [a] (cond-> (merge default-awareness a)
                                  (some? on) (assoc :on (boolean on))
                                  (number? threshold) (assoc :threshold (double (clamp [0.01 1] threshold)))
                                  (number? k) (assoc :k (double (clamp [0.5 8] k)))
                                  (number? fatigue) (assoc :fatigue (double (clamp [0 0.05] fatigue)))
                                  (#{"estimate" "truth" :estimate :truth} source) (assoc :source (keyword source))))))]
    (when-not (:on a)
      (doseq [id (envs/ids es)] (some-> (envs/world-of es id) (world/set-params! {:distancing 0})))
      (swap-watch! es assoc :caution {}))
    a))

(defn- worry!
  "Each round with awareness on: every world's robots keep apart as far as
  the infection they hear about says, and get tired of it."
  [es]
  (let [w (watch es)
        {:keys [on threshold k fatigue source]} (merge default-awareness (:awareness w))]
    (when on
      (let [caution (into {}
                          (for [id (envs/ids es)
                                :let [wo (envs/world-of es id)]
                                :when wo
                                :let [p (if (= source :truth)
                                          (second (last (get-in w [:truth id])))
                                          (:estimate (estimate w id)))
                                      t (get-in w [:caution id :threshold] threshold)
                                      d (distancing p t k)
                                      ;; Tired while keeping apart; recovering when not.
                                      t' (if (> d 0.1)
                                           (min 1.0 (+ t fatigue))
                                           (max threshold (- t fatigue)))]]
                            (do (world/set-params! wo {:distancing d})
                                [id {:threshold t' :distancing d}])))]
        (swap-watch! es assoc :caution caution)))))

(defn pain
  "How much the true share infected in `env` has risen over the last
  `span` rounds (0 when it fell or there's too little history)."
  [w env span]
  (let [ts (take-last (inc span) (get-in w [:truth env]))]
    (if (> (count ts) 1)
      (max 0.0 (- (second (last ts)) (second (first ts))))
      0.0)))

(defn set-algedonic!
  "Turn the pain signal on or off and tune it: :jump (the rise that hurts,
  0.02-1), :span (over how many rounds, 1-20), :factor (how far contact
  drops in the lockdown, 0-1), :rounds (how long it lasts, 1-100) and
  :escalate (lock every world when a place hurts again soon after)."
  [es {:keys [on jump span factor rounds escalate]}]
  (:algedonic
   (swap-watch! es update :algedonic
                (fn [a] (cond-> (merge default-algedonic a)
                          (some? on) (assoc :on (boolean on))
                          (some? escalate) (assoc :escalate (boolean escalate))
                          (number? jump) (assoc :jump (double (clamp [0.02 1] jump)))
                          (number? span) (assoc :span (long (clamp [1 20] span)))
                          (number? factor) (assoc :factor (double (clamp [0 1] factor)))
                          (number? rounds) (assoc :rounds (long (clamp [1 100] rounds))))))))

(declare ^:private note)

(defn- lock-for-pain!
  "Lock `id` down, free, for `rounds` rounds, noting `entry` if given."
  [es id factor rounds entry]
  (when-let [wo (envs/world-of es id)]
    (let [c (:contact (world/params wo))]
      (world/set-params! wo {:contact (* c factor)})
      (swap-watch! es (fn [w] (cond-> (assoc-in w [:locks id] {:until (+ (:round w) rounds) :contact c})
                                entry (note entry)))))))

(defn- algedonic!
  "Each round with the pain signal on: lock down, free, every place where
  the infection has jumped and that isn't locked already; and if a place
  hurts again soon after its lockdown, lock every world down."
  [es]
  (let [w (watch es)
        {:keys [on jump span factor rounds escalate]} (merge default-algedonic (:algedonic w))]
    (when on
      (doseq [id (envs/ids es)
              :let [p (pain w id span)]
              :when (and (envs/world-of es id) (> p jump) (not (contains? (:locks (watch es)) id)))]
        (let [before (get-in (watch es) [:pain-at id])
              again? (and escalate before (<= (- (:round w) before) (* 2 rounds)))]
          (lock-for-pain! es id factor rounds {:do :algedonic-alarm :env id :by :algedonic
                                               :pain (r3 p) :rounds rounds})
          (swap-watch! es (fn [w] (-> w (update :alarms (fnil inc 0)) (assoc-in [:pain-at id] (:round w)))))
          (when again?
            (doseq [other (envs/ids es) :when (not (contains? (:locks (watch es)) other))]
              (lock-for-pain! es other factor rounds nil))
            (swap-watch! es (fn [w] (-> w
                                        (update :escalations (fnil inc 0))
                                        (note {:do :algedonic-escalation :env id :by :algedonic
                                               :rounds rounds}))))))))))

(defn set-audit!
  "Turn the random audits on or off and tune them: :every (how many rounds
  apart, 1-100) and :cost (points each, 0-20)."
  [es {:keys [on every cost]}]
  (:audit
   (swap-watch! es update :audit
                (fn [a] (cond-> (merge default-audit a)
                          (some? on) (assoc :on (boolean on))
                          (number? every) (assoc :every (long (clamp [1 100] every)))
                          (number? cost) (assoc :cost (double (clamp [0 20] cost))))))))

(defn set-coordination!
  "Turn coordination (see `default-coordination`) on or off, and set how
  many rounds a gate holds (1-100)."
  [es {:keys [on hold]}]
  (:coordination
   (swap-watch! es update :coordination
                (fn [c] (cond-> (merge default-coordination c)
                          (some? on) (assoc :on (boolean on))
                          (number? hold) (assoc :hold (long (clamp [1 100] hold))))))))

(defn set-ration!
  "Turn the dose rationer (see `default-ration`) on or off, and set the
  floor each world's share starts from (0-1)."
  [es {:keys [on floor]}]
  (:ration
   (swap-watch! es update :ration
                (fn [r] (cond-> (merge default-ration r)
                          (some? on) (assoc :on (boolean on))
                          (number? floor) (assoc :floor (double (clamp [0 1] floor))))))))

(defn- action-env
  "The world an action spends on: its :env, or the world a gate leads out of."
  [a]
  (or (:env a) (:from a)))

(declare estimate)

(defn- refill
  "With the rationer on, top up each world's allowance with its share of
  the income: its estimate plus the floor, over the same for every world.
  No world's allowance goes over the budget's cap."
  [w ids]
  (let [{:keys [on floor]} (merge default-ration (:ration w))]
    (if-not on
      w
      (let [need (into {} (for [id ids] [id (+ floor (or (:estimate (estimate w id)) 0.0))]))
            total (reduce + 0.0 (vals need))
            {:keys [income cap]} (:budget w)]
        (update w :allow
                (fn [allow]
                  (into {} (for [id ids]
                             [id (min cap (+ (get allow id 0.0)
                                             (if (pos? total) (* income (/ (need id) total)) 0.0)))]))))))))

(defn- held
  "If coordination is on and the gate `a` acts on changed fewer than :hold
  rounds ago, how many rounds ago. Otherwise nil."
  [w a]
  (let [{:keys [on hold]} (merge default-coordination (:coordination w))
        at (get-in w [:gate-at [(:from a) (:to a)]])]
    (when (and on at (gate-actions (:do a)) (< (- (:round w) at) hold))
      (- (:round w) at))))

(defn- audit!
  "With the audits on, every :every rounds: count one world picked at
  random, if the budget allows, and file the count as a result."
  [es]
  (let [w (watch es)
        {:keys [on every cost]} (merge default-audit (:audit w))
        ids (filter #(envs/world-of es %) (envs/ids es))]
    (when (and on (seq ids) (zero? (mod (:round w) every)) (>= (get-in w [:budget :points]) cost))
      (let [id (rand-nth (vec ids))
            hosts (vals (:hosts (world/state (envs/world-of es id))))
            n (count hosts)
            sick (count (filter :infection hosts))
            truth (if (pos? n) (/ sick (double n)) 0.0)
            before (:estimate (estimate w id))]
        (swap-watch! es (fn [w] (-> w
                                    (update-in [:results id] conj-last history-size
                                               {:round (:round w) :sampled n :positive sick :latent 0
                                                :rebel (count (filter world/carrier? hosts))
                                                :strains (frequencies (keep #(some-> % :infection :genes vec dna/hex) hosts))})
                                    (update-in [:budget :points] - cost)
                                    (update :spent + cost)
                                    (update :audits (fnil inc 0))
                                    (update :audit-off (fnil + 0.0) (if before (Math/abs (- before truth)) 0.0))
                                    (note {:do :audit :env id :by :audit :cost cost :counted n
                                           :estimate (r3 before) :truth (r3 truth)}))))))))

(defn set-fog!
  "With fog on, pages see the environments only through surveillance."
  [es on?]
  (:fog (swap-watch! es assoc :fog (boolean on?))))

(defn set-budget! [es {:keys [income points]}]
  (:budget (swap-watch! es update :budget
                        (fn [b] (cond-> b
                                  (number? income) (assoc :income (double (clamp [0 50] income)))
                                  (number? points) (assoc :points (double (clamp [0 (:cap b)] points))))))))

;; ---------------------------------------------------------------------------
;; Estimates

(defn estimate
  "Share of samples infected over the last `window` rounds of results for
  `env`, with how many samples, or nil when there are none."
  [w env]
  (let [rs (take-last (get-in w [:scheme :window]) (get-in w [:results env]))
        n  (reduce + (map :sampled rs))]
    (when (pos? n)
      {:estimate (/ (reduce + (map :positive rs)) (double n))
       :sampled n
       :latent (reduce + (map :latent rs))
       ;; Share of samples that carry the rebel gene.
       :carriers (/ (reduce + (map #(:rebel % 0) rs)) (double n))
       :strains (apply merge-with + (map :strains rs))})))

(defn- trend [w env]
  (let [es (take-last (get-in w [:scheme :window]) (get-in w [:estimates env]))]
    (when (>= (count es) 2) (- (second (last es)) (second (first es))))))

(defn- carrier-trend [w env]
  (let [es (take-last (get-in w [:scheme :window]) (get-in w [:carrier-estimates env]))]
    (when (>= (count es) 2) (- (second (last es)) (second (first es))))))

(defn- top-strain [strains] (some->> strains seq (apply max-key val) key))

(defn observation
  "What the controller sees."
  [es]
  (let [w     (watch es)
        links (envs/links es)]
    {:round  (:round w)
     :budget (get-in w [:budget :points])
     :envs   (into {} (for [id (envs/ids es)
                            :let [e (estimate w id)]]
                        [id {:estimate (r3 (:estimate e))
                             :sampled (:sampled e 0)
                             :trend (r3 (trend w id))
                             :top (top-strain (:strains e))
                             :links (vec (for [{:keys [from to rate]} links :when (= from id)] {:to to :rate rate}))
                             :locked? (contains? (:locks w) id)
                             :pain (r3 (pain w id (:span (merge default-algedonic (:algedonic w)))))
                             :patched-at (get-in w [:patched-at id])}]))
     :closed (vec (for [[[f t] _] (:closed w)] {:from f :to t}))}))

;; ---------------------------------------------------------------------------
;; Interventions

(defn- note [w entry] (update w :log conj-last log-size (assoc entry :round (:round w))))

(defn- action-of
  "An action from data (keywords or strings), normalized, or {:error ...}."
  [a]
  (let [kind (some-> (or (:do a) (get a "do")) name keyword)
        num  (fn [k d] (let [v (get a k d)] (if (number? v) (double v) d)))]
    (case kind
      :signature  (if (and (string? (:env a)) (string? (:strain a)))
                    (cond-> {:do kind :env (:env a) :strain (:strain a) :share (clamp [0.01 1] (num :share 0.3))}
                      (some? (:leaky a)) (assoc :leaky (boolean (:leaky a))))
                    {:error "a signature needs :env and :strain (hex)"})
      (:close-gate :open-gate) (if (and (string? (:from a)) (string? (:to a)))
                                 {:do kind :from (:from a) :to (:to a)}
                                 {:error "a gate needs :from and :to"})
      :throttle   (if (and (string? (:from a)) (string? (:to a)))
                    {:do kind :from (:from a) :to (:to a) :factor (clamp [0 1] (num :factor 0.2))}
                    {:error "a throttle needs :from and :to"})
      :deep-scan  (if (string? (:env a))
                    {:do kind :env (:env a) :n (long (clamp [1 50] (num :n 10)))}
                    {:error "a deep scan needs :env"})
      :lockdown   (if (string? (:env a))
                    {:do kind :env (:env a) :factor (clamp [0 1] (num :factor 0.3))
                     :rounds (long (clamp [1 300] (num :rounds 20)))}
                    {:error "a lockdown needs :env"})
      {:error (str "unknown action " (pr-str (or (:do a) (get a "do")))
                   "; actions are signature, close-gate, open-gate, throttle, lockdown and deep-scan")})))

(defn- link-rate [es from to]
  (some #(when (and (= from (:from %)) (= to (:to %))) (:rate %)) (envs/links es)))

(defn- act!
  "Carry out a checked action in the worlds. -> a short result, or {:error ...}"
  [es w {kind :do :keys [env strain share from to factor rounds leaky n]}]
  (case kind
    :deep-scan (if-let [wo (envs/world-of es env)]
                 (let [hs (take n (shuffle (vec (vals (:hosts (world/state wo))))))
                       ss (vec (for [h hs]
                                 {:positive (boolean (:infection h)) :latent (boolean (:provirus h))
                                  :rebel (world/carrier? h)
                                  :strain (some-> h :infection :genes vec dna/hex)}))]
                   (doseq [h hs] (world/cull! wo (:id h)))
                   {:scanned (count ss) :positive (count (filter :positive ss))
                    :latent (count (filter :latent ss)) :samples ss})
                 {:error (str "no environment " env)})
    :signature (if-let [wo (envs/world-of es env)]
                 (if (dna/parse-hex strain)
                   (let [leaky? (if (some? leaky) leaky (= :leaky (:patch w)))
                         n      (world/vaccinate! wo strain share :leaky? leaky?)]
                     (if (map? n) n {:patched n :leaky leaky?}))
                   {:error "the strain should be hex bytes"})
                 {:error (str "no environment " env)})
    :close-gate (let [r (or (get-in w [:closed [from to]]) (link-rate es from to))]
                  (cond (nil? r) {:error (str "no link from " from " to " to)}
                        :else (do (envs/link! es from to 0) {:closed [from to] :restore r})))
    :throttle (let [r (or (get-in w [:closed [from to]]) (link-rate es from to))]
                (if (nil? r)
                  {:error (str "no link from " from " to " to)}
                  (do (envs/link! es from to (* r factor)) {:throttled [from to] :restore r})))
    :open-gate (if-let [r (get-in w [:closed [from to]])]
                 (do (envs/link! es from to r) {:opened [from to]})
                 {:error (str "the gate from " from " to " to " isn't shut")})
    :lockdown (if-let [wo (envs/world-of es env)]
                (let [c (or (get-in w [:locks env :contact]) (:contact (world/params wo)))]
                  (world/set-params! wo {:contact (* c factor)})
                  {:locked env :contact c :until (+ (:round w) rounds)})
                {:error (str "no environment " env)})))

(defn intervene!
  "Take an action (see the namespace doc), paying for it. `by` says who
  (:hand or :controller). -> {:did ... :cost ... :budget ...} or {:error ...}"
  ([es action] (intervene! es action :hand))
  ([es action by]
   (let [a (action-of action)]
     (if (:error a)
       a
       (let [cost ((costs (:do a)) a)
             w    (watch es)
             ago  (when (= :controller by) (held w a))]
         (cond
           (and (= :controller by) (get-in w [:ration :on])
                (> cost (get-in w [:allow (action-env a)] 0.0)))
           (do (swap-watch! es update :rationed (fnil inc 0))
               {:error (str "rationed: " (name (:do a)) " in " (action-env a) " costs " (format "%.1f" (double cost))
                            ", and its allowance is " (format "%.1f" (double (get-in w [:allow (action-env a)] 0.0))))})

           ago
           (do (swap-watch! es update :damped (fnil inc 0))
               {:error (str "coordination: the gate from " (:from a) " to " (:to a) " changed " ago
                            " rounds ago and holds for " (get-in w [:coordination :hold]))})

           (> cost (get-in w [:budget :points]))
           {:error (str "not enough budget: " (name (:do a)) " costs " (format "%.1f" (double cost))
                        ", there are " (format "%.1f" (double (get-in w [:budget :points]))))}

           :else
           (let [r (act! es w a)]
             (if (:error r)
               r
               (let [w (swap-watch! es
                                    (fn [w]
                                      (-> (cond-> w
                                            (:restore r) (assoc-in [:closed (:closed r (:throttled r))] (:restore r))
                                            (:opened r) (update :closed dissoc (:opened r))
                                            (:locked r) (assoc-in [:locks (:locked r)] {:until (:until r) :contact (:contact r)})
                                            (:patched r) (assoc-in [:patched-at (:env a)] (:round w))
                                            ;; A flap: a gate changed again soon after its last change.
                                            (and (gate-actions (:do a))
                                                 (some->> (get-in w [:gate-at [(:from a) (:to a)]])
                                                          (- (:round w))
                                                          (> (get-in w [:coordination :hold] (:hold default-coordination)))))
                                            (update :flaps (fnil inc 0))
                                            (gate-actions (:do a)) (assoc-in [:gate-at [(:from a) (:to a)]] (:round w))
                                            (:samples r) (update-in [:results (:env a)] conj-last history-size
                                                                    {:round (:round w) :sampled (:scanned r)
                                                                     :positive (:positive r) :latent (:latent r)
                                                                     :rebel (count (filter :rebel (:samples r)))
                                                                     :strains (frequencies (keep :strain (:samples r)))}))
                                          (cond-> (and (= :controller by) (get-in w [:ration :on]))
                                            (update-in [:allow (action-env a)] (fnil - 0.0) cost))
                                          (update-in [:budget :points] - cost)
                                          (update :spent + cost)
                                          (note (assoc a :by by :cost cost :result (dissoc r :restore :contact :samples))))))]
                 {:did a :cost cost :budget (get-in w [:budget :points]) :result (dissoc r :restore :contact :samples)})))))))))

;; ---------------------------------------------------------------------------
;; A round

(defn- sample-env [w id wo]
  (let [{:keys [rate max-per-round delay]} (:scheme w)
        hosts (vals (:hosts (world/state wo)))
        picked (take max-per-round (filter (fn [_] (< (rand) rate)) (shuffle (vec hosts))))]
    (for [h picked]
      {:env id :ready (+ (:round w) delay) :taken (:round w)
       :positive (boolean (:infection h))
       :latent false   ; a sleeping provirus doesn't show in a routine sample
       ;; The rebel gene does: the lab reads the whole genome.
       :rebel (world/carrier? h)
       :strain (some-> h :infection :genes vec dna/hex)})))

(defn- collect-results [w]
  (let [{ready true waiting false} (group-by #(<= (:ready %) (:round w)) (:pending w))
        by-env (group-by :env ready)]
    (reduce (fn [w id]
              (let [ss (get by-env id [])]
                (update-in w [:results id] conj-last history-size
                           {:round (:round w) :sampled (count ss)
                            :positive (count (filter :positive ss))
                            :latent (count (filter :latent ss))
                            :rebel (count (filter :rebel ss))
                            :strains (frequencies (keep :strain ss))})))
            (assoc w :pending (vec waiting))
            (distinct (concat (keys (:results w)) (keys by-env))))))

(defn- record-truth-and-estimates [w es]
  (reduce (fn [w id]
            (let [c (world/census (envs/world-of es id))
                  e (estimate w id)]
              (cond-> (-> w
                          (update-in [:truth id] conj-last history-size
                                     [(:round w) (if (pos? (:hosts c)) (/ (:I c) (double (:hosts c))) 0.0)])
                          (update-in [:carrier-truth id] conj-last history-size
                                     [(:round w) (if (pos? (:hosts c)) (/ (:carriers c 0) (double (:hosts c))) 0.0)]))
                e (update-in [:estimates id] conj-last history-size [(:round w) (:estimate e)])
                e (update-in [:carrier-estimates id] conj-last history-size [(:round w) (:carriers e)]))))
          w (envs/ids es)))

;; The scoreboard: how each way of running the centre has done, so they
;; can be raced against each other. A setup is the controller's mode and
;; whichever of awareness, the pain signal and leaky patches are on; each
;; round adds the true share infected (averaged over the worlds) and the
;; points spent to its row.

(defn setup
  "The name of the way the centre is run in `w`, like \"rules + pain\"."
  [w]
  (str/join " + " (cond-> [(name (get-in w [:controller :mode] :off))]
                    (get-in w [:awareness :on]) (conj "awareness")
                    (get-in w [:algedonic :on]) (conj "pain")
                    (and (get-in w [:algedonic :on]) (get-in w [:algedonic :escalate])) (conj "escalate")
                    (= :leaky (:patch w)) (conj "leaky")
                    (get-in w [:audit :on]) (conj "audits")
                    (get-in w [:coordination :on]) (conj "coordination")
                    (get-in w [:ration :on]) (conj "rationing"))))

(defn- keep-score [w]
  (let [now (keep #(second (last (val %))) (:truth w))]
    (if (empty? now)
      w
      (let [mean  (/ (reduce + now) (double (count now)))
            spent (- (:spent w 0) (:scored-spent w 0))]
        (-> w
            (update-in [:scores (setup w)]
                       (fn [{:keys [rounds infected points] :or {rounds 0 infected 0.0 points 0.0}}]
                         {:rounds (inc rounds) :infected (+ infected mean) :points (+ points spent)}))
            (assoc :scored-spent (:spent w 0)))))))

(defn- lift-locks! [es]
  (let [w (watch es)]
    (doseq [[id {:keys [until contact]}] (:locks w)
            :when (>= (:round w) until)]
      (when-let [wo (envs/world-of es id)]
        (world/set-params! wo {:contact contact}))
      (swap-watch! es (fn [w] (-> w (update :locks dissoc id) (note {:do :lockdown-lifted :env id :by :clock})))))))

(defn- run-controller! [es]
  (let [{{:keys [mode knobs]} :controller} (watch es)]
    (when (#{:rules :ultrastable} mode)
      (let [f   (control-fn es)
            obs (observation es)
            acts (try (vec (take max-actions-per-round
                                 (envs/with-timeout control-timeout-ms #(doall (f obs knobs)))))
                      (catch Throwable t
                        (swap-watch! es assoc-in [:controller :error] (str (.getSimpleName (class t)) ": " (ex-message t)))
                        nil))]
        (when (and acts (not (every? map? acts)))
          (swap-watch! es assoc-in [:controller :error] "control should return maps, like {:do :signature ...}"))
        (doseq [a acts :when (map? a)]
          (let [r (intervene! es a :controller)]
            (when (:error r) (swap-watch! es assoc-in [:controller :last-skipped] (:error r)))))
        (when (= :ultrastable mode)
          ;; The essential variable: the worst estimate anywhere.
          (let [worst (reduce max 0 (keep :estimate (vals (:envs obs))))]
            (swap-watch! es
                         (fn [w]
                           (let [{:keys [limit patience]} (get-in w [:controller :ultrastable])
                                 out (if (> worst limit) (inc (get-in w [:controller :out] 0)) 0)]
                             (if (>= out patience)
                               (let [ks (into {} (for [[k [lo hi]] knob-ranges] [k (+ lo (rand (- hi lo)))]))]
                                 (-> w
                                     (assoc-in [:controller :knobs] ks)
                                     (assoc-in [:controller :out] 0)
                                     (update-in [:controller :steps] inc)
                                     (note {:do :uniselector-step :by :ultrastable
                                            :knobs (update-vals ks #(/ (Math/round (* 100.0 %)) 100.0))})))
                               (assoc-in w [:controller :out] out)))))))))))

(defn round!
  "One round: pay the income, take samples, deliver the results that are
  due, keep score, lift locks that are over, and let the controller act."
  [es]
  (let [ids (envs/ids es)]
    (swap-watch! es (fn [w]
                      (let [w (-> w
                                  (update :round inc)
                                  (update :budget (fn [{:keys [points income cap] :as b}]
                                                    (assoc b :points (min cap (+ points income))))))
                            new (mapcat #(when-let [wo (envs/world-of es %)] (sample-env w % wo)) ids)]
                        (-> w
                            (update :pending into new)
                            collect-results
                            (record-truth-and-estimates es)
                            keep-score
                            (refill ids)
                            ;; Forget environments that have gone.
                            (update :results select-keys ids)
                            (update :truth select-keys ids)
                            (update :estimates select-keys ids)
                            (update :carrier-truth select-keys ids)
                            (update :carrier-estimates select-keys ids)
                            (update :allow select-keys ids)))))
    (lift-locks! es)
    (worry! es)
    (algedonic! es)
    (audit! es)
    (try (run-controller! es)
         (catch Throwable t (log/warn t "the controller failed")))
    nil))

;; ---------------------------------------------------------------------------
;; Looking

(def variety-window
  "How many rounds back the variety ledger looks."
  40)

(defn- bits
  "Shannon entropy, in bits, of a collection of counts."
  [counts]
  (let [n (double (reduce + counts))]
    (if (pos? n)
      (- (reduce + (for [c counts :when (pos? c) :let [p (/ c n)]] (* p (/ (Math/log p) (Math/log 2))))))
      0.0)))

(defn- response-of
  "The kind of response a log entry is, for environment `env`, or nil when
  it isn't one there: a signature counts once per strain, a gate once per
  link, lockdowns and deep scans once each."
  [env {kind :do :keys [strain from to] :as e}]
  (case kind
    :signature (when (= env (:env e)) [kind strain])
    (:close-gate :throttle :open-gate) (when (= env to) [kind from])
    (:lockdown :deep-scan) (when (= env (:env e)) [kind])
    nil))

(defn variety
  "Ashby's ledger for one environment over the last `variety-window` rounds:
  the variety (in bits) of the disturbance (strains seen in samples,
  counting mutants that make the same proteins as one kind), of
  the regulation (kinds of response made there) and of the outcome (the
  estimate, in tenths). The law of requisite variety says the outcome
  can't be held to less than disturbance minus regulation, so `:gap` is a
  floor: when it is above zero the regulator is outmatched."
  [w env]
  (let [since (- (:round w) variety-window)
        strains (apply merge-with + (map :strains (filter #(> (:round %) since) (get-in w [:results env]))))
        ;; Mutants that make the same proteins are one kind of threat.
        kinds (apply merge-with + (for [[hex n] strains]
                                    {(or (some-> (dna/parse-hex hex) dna/proteins) hex) n}))
        responses (frequencies (keep #(when (> (:round %) since) (response-of env %)) (:log w)))
        outcome (frequencies (for [[r x] (get-in w [:estimates env]) :when (> r since)]
                               (min 9 (long (* 10 x)))))
        d (bits (vals kinds))
        r (bits (vals responses))]
    {:disturbance (r3 d) :strains (count strains) :kinds (count kinds)
     :regulation (r3 r) :responses (count responses)
     :outcome (r3 (bits (vals outcome)))
     :gap (r3 (max 0.0 (- d r)))}))


(defn report
  "The monitoring centre's view: the scheme, the budget, per environment
  the estimate (and, unless `hide-truth?`, the truth) now and lately, what's
  in flight, gates and locks, the controller and the log."
  ([es] (report es (:fog (watch es))))
  ([es hide-truth?]
   (let [w (watch es)
         points 60
         in-flight (frequencies (map :env (:pending w)))]
     {:round (:round w)
      :scheme (:scheme w)
      :fog (:fog w)
      :patch (or (:patch w) :blocking)
      :awareness (merge default-awareness (:awareness w))
      :algedonic (assoc (merge default-algedonic (:algedonic w)) :alarms (:alarms w 0)
                        :escalations (:escalations w 0))
      :audit (assoc (merge default-audit (:audit w)) :audits (:audits w 0)
                    :off (when (pos? (:audits w 0)) (r3 (/ (:audit-off w 0.0) (:audits w)))))
      :coordination (assoc (merge default-coordination (:coordination w)) :flaps (:flaps w 0) :damped (:damped w 0))
      :ration (assoc (merge default-ration (:ration w)) :rationed (:rationed w 0)
                     :allow (update-vals (:allow w {}) r3))
      :budget (update (:budget w) :points r3)
      :spent (r3 (:spent w))
      :envs (vec (for [id (ordered-ids es)
                       :let [e (estimate w id)
                             lag (get-in w [:scheme :delay])]]
                   (cond-> {:id id
                            :estimate (r3 (:estimate e))
                            :sampled (:sampled e 0)
                            :latent (:latent e 0)
                            :in-flight (in-flight id 0)
                            :lag lag
                            :strains (vec (for [[hex n] (take 3 (sort-by (comp - val) (:strains e)))]
                                            {:strain hex :seen n :proteins (pr-str (dna/proteins (dna/parse-hex hex)))}))
                            :estimates (mapv (fn [[r x]] [r (r3 x)]) (take-last points (get-in w [:estimates id])))
                            :locked (some-> (get-in w [:locks id]) :until)
                            :distancing (r3 (get-in w [:caution id :distancing] 0))
                            :worry-at (r3 (get-in w [:caution id :threshold]))
                            :variety (variety w id)
                            ;; The rebel gene, from the samples: the share
                            ;; that carry it now, and how much that has
                            ;; changed over the window.
                            :carriers (r3 (:carriers e))
                            :carriers-trend (r3 (carrier-trend w id))}
                     (not hide-truth?)
                     (assoc :truth (r3 (second (last (get-in w [:truth id]))))
                            :truths (mapv (fn [[r x]] [r (r3 x)]) (take-last points (get-in w [:truth id])))
                            :carriers-truth (r3 (second (last (get-in w [:carrier-truth id]))))
                            :error (when e (r3 (- (:estimate e) (second (or (last (get-in w [:truth id])) [0 0])))))))))
      :closed (vec (for [[[f t] r] (:closed w)] {:from f :to t :rate r}))
      :links (envs/links es)
      :costs {:signature "2 + 20 x share" :close-gate 3 :throttle 1 :open-gate 0
              :lockdown "0.5 x rounds x (1 - factor)" :deep-scan "1 + 0.5 x n"}
      :controller (dissoc (:controller w) :source)
      :setup (setup w)
      :scores (vec (sort-by :infected
                            (for [[k {:keys [rounds infected points]}] (:scores w)]
                              {:setup k :rounds rounds :infected (r3 (/ infected rounds))
                               :points (r3 (/ points rounds))})))
      :log (vec (reverse (:log w)))})))

(defn note!
  "Put `entry` (a map with :do and :by, like the controller's own) in the
  Monitor's log, as of this round."
  [es entry]
  (swap-watch! es note entry)
  nil)

(defn controller-source [es] (get-in (watch es) [:controller :source]))

(defn through-fog
  "A view of the environments (see environments/view) as the pages may see
  it: with fog on, each environment's census, history and strains are
  replaced by what surveillance says."
  [es view]
  (let [w (watch es)]
    (if-not (:fog w)
      view
      (assoc view
             :fog true
             :envs (mapv (fn [{:keys [id] :as v}]
                           (let [e (estimate w id)]
                             (-> v
                                 (dissoc :census :history :top :strains)
                                 (assoc :estimate (r3 (:estimate e)) :sampled (:sampled e 0)
                                        :lag (get-in w [:scheme :delay])
                                        :estimates (mapv (comp r3 second) (take-last 60 (get-in w [:estimates id])))
                                        :seen (count (:strains e))))))
                         (:envs view))))))

;; ---------------------------------------------------------------------------
;; Saving

(defn restore!
  "Put back saved settings (environments/saveable keeps them under
  :watch): scheme, fog, budget, shut gates and the controller (whose
  source is evaluated again)."
  [es saved]
  (when (map? saved)
    (swap-watch! es (fn [w] (-> (merge w (select-keys saved [:scheme :fog :budget :closed :patch :awareness :algedonic :audit :coordination :ration]))
                                (update :controller merge (:controller saved)))))
    (swap! control-fns dissoc es)
    (control-fn es))
  es)

(defn reset-watch!
  "Back to the default scheme, budget and controller; reopen shut gates
  and lift locks."
  [es]
  (let [w (watch es)]
    (doseq [[[f t] r] (:closed w)] (envs/link! es f t r))
    (doseq [[id {:keys [contact]}] (:locks w)]
      (some-> (envs/world-of es id) (world/set-params! {:contact contact})))
    (doseq [id (keys (:caution w))]
      (some-> (envs/world-of es id) (world/set-params! {:distancing 0}))))
  (swap! (:state es) assoc :watch (fresh))
  (swap! control-fns dissoc es)
  (report es))

(defn describe-scheme [s]
  (str "sampling " (Math/round (* 100.0 (:rate s))) "% of robots a round, results "
       (:delay s) " rounds late, estimates over " (:window s) " rounds"))

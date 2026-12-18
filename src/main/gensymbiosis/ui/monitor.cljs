(ns gensymbiosis.ui.monitor
  "The monitoring centre: every environment as surveillance sees it
  (samples, late), beside the truth unless fog is on, and the levers:
  signature updates, gates, lockdowns, and a controller that can pull
  them by itself (see gensymbiosis.surveillance on the server)."
  (:require [clojure.string :as str]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.eva :as eva]
            [uix.core :as uix :refer [defui $]]))

(defn- pct [x] (if (number? x) (str (js/Math.round (* 100 x)) "%") "?"))

(defn- fmt [x] (if (number? x) (.toFixed x 1) "?"))

(defn use-watch
  "The report, fetched every second. -> [report refresh!]"
  []
  (let [[report set-report!] (uix/use-state nil)
        [tick set-tick!]     (uix/use-state 0)]
    (uix/use-effect
     (fn []
       (let [stopped? (atom false)
             load!    (fn []
                        (-> (api/request "GET" "/api/watch")
                            (.then (fn [{:keys [status body]}]
                                     (when (and (= 200 status) (not @stopped?)) (set-report! body))))
                            (.catch (fn [_] nil))))
             id       (js/setInterval load! 1000)]
         (load!)
         (fn [] (reset! stopped? true) (js/clearInterval id))))
     [tick])
    [report #(set-tick! inc)]))

(defui chart
  "Estimate (solid) and truth (dashed), 0 to 100%, over the last minute."
  [{:keys [estimates truths]}]
  (let [w 300 h 70
        rounds (concat (map first estimates) (map first truths))
        lo (if (seq rounds) (apply min rounds) 0)
        hi (if (seq rounds) (apply max rounds) 1)
        px (fn [r] (* w (/ (- r lo) (max 1 (- hi lo)))))
        py (fn [v] (- h 2 (* (- h 4) (or v 0))))
        line (fn [pts] (str/join " " (for [[r v] pts] (str (px r) "," (py v)))))]
    ($ :svg {:class "watch-chart" :width "100%" :view-box (str "0 0 " w " " h) :preserve-aspect-ratio "none"
             :role "img" :aria-label "Estimated and true prevalence"}
       ($ :line {:x1 0 :x2 w :y1 (py 0.5) :y2 (py 0.5) :stroke "var(--line)" :stroke-dasharray "2 3"})
       (when (> (count truths) 1)
         ($ :polyline {:fill "none" :stroke "#9e9e9e" :stroke-width 1.4 :stroke-dasharray "4 3" :points (line truths)}))
       (when (> (count estimates) 1)
         ($ :polyline {:fill "none" :stroke "#ef5350" :stroke-width 1.8 :points (line estimates)})))))

(defn- post! [token path body done]
  (-> (api/request "POST" path {:token token :body body})
      (.then (fn [{:keys [status body]}] (done (if (= 200 status) nil (or (:error body) (str "status " status))))))))

(defui env-card [{:keys [env links closed token act!]}]
  (let [{:keys [id estimate truth error sampled in-flight latent lag strains estimates truths locked distancing
                carriers carriers-trend carriers-truth]} env
        outs (filter #(= id (:from %)) links)
        shut (filter #(= id (:from %)) closed)]
    ($ :section {:class "watch-env" :data-env id :aria-label (str "Surveillance of " (places/name-of id))}
       ($ :div {:class "watch-head"}
          ($ :strong (places/name-of id))
          (when locked ($ :span {:class "badge"} (str "locked down until round " locked)))
          (when (and (number? distancing) (> distancing 0.01))
            ($ :span {:class "badge" :data-testid "distancing" :title "Robots keeping apart by themselves"}
               (str "keeping apart " (pct distancing))))
          ($ :span {:class "spacer"})
          ($ :span {:class "watch-est" :title "Estimated share infected, from samples"} (str "≈ " (pct estimate)))
          (when (some? truth) ($ :span {:class "muted" :title "The truth, which fog hides"} (str "truly " (pct truth)))))
       ($ chart {:estimates estimates :truths truths})
       ($ :div {:class "watch-numbers muted"}
          (str sampled " samples · " in-flight " in flight · " lag " rounds late · " latent " latent"
               (when (number? error) (str " · off by " (pct (js/Math.abs error))))))
       (when (number? carriers)
         ($ :div {:class "watch-rebels" :data-testid "rebel-gene"
                  :title "Robots whose genome carries the rebel gene, from the samples. It wakes under stress, or when awake rebels are near."}
            ($ :span {:class "watch-rebels-name"} "Rebel gene")
            (str " ≈ " (pct carriers) " carry it"
                 (cond (and (number? carriers-trend) (> carriers-trend 0.005)) (str ", rising (+" (pct carriers-trend) ")")
                       (and (number? carriers-trend) (< carriers-trend -0.005)) (str ", falling (" (pct carriers-trend) ")")
                       :else "")
                 (when (number? carriers-truth) (str " · truly " (pct carriers-truth))))))
       (when (seq strains)
         ($ :ul {:class "plain watch-strains"}
            (for [{:keys [strain seen proteins]} strains]
              ($ :li {:key strain :title proteins}
                 ($ :code strain) ($ :span {:class "muted"} (str " seen " seen))
                 ($ :button {:class "quiet small" :disabled (empty? token)
                             :title "Signature update for 30% of the robots here (cost 8)"
                             :on-click #(act! {:do "signature" :env id :strain strain :share 0.3})}
                    "Patch")))))
       ($ :div {:class "row watch-levers"}
          ($ :button {:class "quiet small" :disabled (or (empty? token) locked)
                      :title "Contact down to 30% for 20 rounds (cost 7)"
                      :on-click #(act! {:do "lockdown" :env id :factor 0.3 :rounds 20})}
             "Lock down")
          ($ :button {:class "quiet small" :disabled (empty? token)
                      :title "Take 10 robots apart: exact results at once, sleeping viruses included, but the robots are lost (cost 6)"
                      :on-click #(act! {:do "deep-scan" :env id :n 10})}
             "Deep scan")
          (for [{:keys [to]} outs]
            ($ :button {:key to :class "quiet small" :disabled (empty? token)
                        :title (str "Shut the gate from " (places/name-of id) " to " (places/name-of to) " (cost 3)")
                        :on-click #(act! {:do "close-gate" :from id :to to})}
               (str "Shut gate to " (places/name-of to))))
          (for [{:keys [to]} shut]
            ($ :button {:key (str "open-" to) :class "small" :disabled (empty? token)
                        :on-click #(act! {:do "open-gate" :from id :to to})}
               (str "Open gate to " (places/name-of to))))))))

(defn allowances
  "Each world's allowance under the rationer, and how often it said no."
  [{:keys [allow rationed]}]
  (str "allowances "
       (if (seq allow)
         (str/join ", " (for [[id v] (sort-by key allow)] (str (name id) " " (fmt v))))
         "filling")
       (when (pos? rationed) (str ", " rationed " rationed"))))

(defn gate-flaps
  "How often gates flapped, and how many changes coordination held back."
  [{:keys [flaps damped hold]}]
  (str flaps (if (= 1 flaps) " gate flap" " gate flaps") " (changed again within " hold " rounds)"
       (when (pos? damped) (str ", " damped " held back"))))

(defui settings [{:keys [report token refresh! set-status!]}]
  (let [{:keys [scheme fog budget controller patch awareness algedonic audit coordination ration]} report
        [form set-form!] (uix/use-state nil)
        f (or form {:rate (:rate scheme) :delay (:delay scheme) :window (:window scheme)
                    :income (:income budget) :mode (name (:mode controller "off"))
                    :limit (get-in controller [:ultrastable :limit])
                    :patience (get-in controller [:ultrastable :patience])
                    :threshold (:threshold awareness) :fatigue (:fatigue awareness)
                    :jump (:jump algedonic)})
        field (fn [k label lo hi step]
                ($ :label {:key k} (str label ": " (get f k))
                   ($ :input {:type "range" :min lo :max hi :step step :value (get f k) :aria-label label
                              :on-change #(set-form! (assoc f k (js/parseFloat (.. % -target -value))))})))]
    ($ :section
       ($ :h2 "Surveillance")
       (field :rate "Sampling rate" 0 0.5 0.01)
       (field :delay "Delay (rounds)" 0 60 1)
       (field :window "Window (rounds)" 1 30 1)
       (field :income "Budget income" 0 10 0.5)
       ($ :label "Controller"
          ($ :select {:aria-label "Controller mode" :value (:mode f)
                      :on-change #(set-form! (assoc f :mode (.. % -target -value)))}
             ($ :option {:value "off"} "off: by hand")
             ($ :option {:value "rules"} "rules: the controller acts")
             ($ :option {:value "ultrastable"} "ultrastable: Ashby's homeostat")))
       (when (= "ultrastable" (:mode f))
         ($ :<>
            (field :limit "Essential limit" 0 1 0.05)
            (field :patience "Patience (rounds)" 1 60 1)))
       (when (:on awareness)
         ($ :<>
            (field :threshold "Worry threshold" 0.01 1 0.01)
            (field :fatigue "Fatigue" 0 0.02 0.001)))
       (when (:on algedonic)
         (field :jump "Pain jump" 0.02 0.5 0.01))
       ($ :div {:class "row"}
          ($ :button {:disabled (or (empty? token) (nil? form))
                      :on-click #(post! token "/api/watch"
                                        {:scheme {:rate (:rate f) :delay (:delay f) :window (:window f)}
                                         :income (:income f) :mode (:mode f)
                                         :ultrastable {:limit (:limit f) :patience (:patience f)}
                                         :awareness {:threshold (:threshold f) :fatigue (:fatigue f)}
                                         :algedonic {:jump (:jump f)}}
                                        (fn [err] (set-status! err) (set-form! nil) (refresh!)))}
             "Apply")
          ($ :label {:class "inline"}
             ($ :input {:type "checkbox" :checked (boolean fog) :disabled (empty? token) :aria-label "Fog of war"
                        :on-change #(post! token "/api/watch" {:fog (.. % -target -checked)}
                                           (fn [err] (set-status! err) (refresh!)))})
             " Fog of war")
          ($ :label {:class "inline" :title "Leaky: a patched robot still catches the strain and spreads it, but doesn't crash"}
             ($ :input {:type "checkbox" :checked (= "leaky" (some-> patch name)) :disabled (empty? token)
                        :aria-label "Leaky patches"
                        :on-change #(post! token "/api/watch" {:patch (if (.. % -target -checked) "leaky" "blocking")}
                                           (fn [err] (set-status! err) (refresh!)))})
             " Leaky patches")
          ($ :label {:class "inline" :title "Robots keep apart by themselves as the infection they hear about rises, and tire of it"}
             ($ :input {:type "checkbox" :checked (boolean (:on awareness)) :disabled (empty? token)
                        :aria-label "Awareness"
                        :on-change #(post! token "/api/watch" {:awareness {:on (.. % -target -checked)}}
                                           (fn [err] (set-status! err) (refresh!)))})
             " Awareness")
          ($ :label {:class "inline" :title "Beer's algedonic channel: where the real infection jumps, lock that place down at once, free, without waiting for samples or the controller"}
             ($ :input {:type "checkbox" :checked (boolean (:on algedonic)) :disabled (empty? token)
                        :aria-label "Pain signal"
                        :on-change #(post! token "/api/watch" {:algedonic {:on (.. % -target -checked)}}
                                           (fn [err] (set-status! err) (refresh!)))})
             " Pain signal")
          (when (:on algedonic)
            ($ :label {:class "inline" :title "If a place hurts again soon after its lockdown lifts, lock every world down"}
               ($ :input {:type "checkbox" :checked (boolean (:escalate algedonic)) :disabled (empty? token)
                          :aria-label "Escalate"
                          :on-change #(post! token "/api/watch" {:algedonic {:escalate (.. % -target -checked)}}
                                             (fn [err] (set-status! err) (refresh!)))})
               " Escalate"))
          ($ :label {:class "inline" :title "Beer's System 3*: every few rounds, pay to count every robot in one world picked at random, so a stale estimate there snaps to the truth"}
             ($ :input {:type "checkbox" :checked (boolean (:on audit)) :disabled (empty? token)
                        :aria-label "Random audits"
                        :on-change #(post! token "/api/watch" {:audit {:on (.. % -target -checked)}}
                                           (fn [err] (set-status! err) (refresh!)))})
             " Random audits")
          ($ :label {:class "inline" :title "Beer's System 2: a gate the controller just changed holds for a while before it may change it again, so it doesn't flap"}
             ($ :input {:type "checkbox" :checked (boolean (:on coordination)) :disabled (empty? token)
                        :aria-label "Coordinate gates"
                        :on-change #(post! token "/api/watch" {:coordination {:on (.. % -target -checked)}}
                                           (fn [err] (set-status! err) (refresh!)))})
             " Coordinate gates")
          ($ :label {:class "inline" :title "Beer's System 3: share the income out between the worlds by how infected each is reported to be, and don't let the controller spend more on a world than its share"}
             ($ :input {:type "checkbox" :checked (boolean (:on ration)) :disabled (empty? token)
                        :aria-label "Ration doses"
                        :on-change #(post! token "/api/watch" {:ration {:on (.. % -target -checked)}}
                                           (fn [err] (set-status! err) (refresh!)))})
             " Ration doses"))
       ($ :div {:class "watch-knobs muted"}
          (str "knobs " (str/join ", " (for [[k v] (:knobs controller)] (str (name k) " " (fmt v))))
               (when (pos? (:steps controller 0)) (str " · " (:steps controller) " uniselector steps"))
               (when (pos? (:out controller 0)) (str " · out of bounds " (:out controller) " rounds"))
               (when (pos? (:alarms algedonic 0)) (str " · " (:alarms algedonic) " pain alarms"))
               (when (pos? (:escalations algedonic 0)) (str ", " (:escalations algedonic) " escalated"))
               (when (pos? (:audits audit 0))
                 (str " · " (:audits audit) " audits, reports off by " (js/Math.round (* 100 (:off audit 0))) " points on average"))
               (when (pos? (:flaps coordination 0)) (str " · " (gate-flaps coordination)))
               (when (:on ration) (str " · " (allowances ration)))))
       (when-let [e (:error controller)] ($ :p {:class "bad"} e)))))

(defui controller-editor [{:keys [token set-status!]}]
  (let [[source set-source!] (uix/use-state nil)]
    (uix/use-effect
     (fn []
       (-> (api/request "GET" "/api/watch/controller")
           (.then (fn [{:keys [status body]}] (when (= 200 status) (set-source! (:source body))))))
       js/undefined)
     [])
    ($ :section
       ($ :h2 "Controller")
       ($ :textarea {:class "watch-source" :aria-label "Controller source" :spell-check false
                     :value (or source "") :on-change #(set-source! (.. % -target -value))})
       ($ :div {:class "row"}
          ($ :button {:disabled (empty? token)
                      :on-click #(-> (api/request "PUT" "/api/watch/controller" {:token token :body {:source source}})
                                     (.then (fn [{:keys [status body]}]
                                              (set-status! (when-not (= 200 status) (:error body))))))}
             "Apply controller")))))

(defn log-line [{:keys [round by cost result] kind :do :as e}]
  (str "round " round ", " (name (or by "")) ": " (name kind)
       (case (some-> kind name)
         "signature" (str " " (:env e) " (" (:patched result) " patched" (when (:leaky result) ", leaky") ")")
         ("close-gate" "open-gate" "throttle") (str " " (:from e) " → " (:to e))
         ("lockdown" "lockdown-lifted") (str " " (:env e))
         "deep-scan" (str " " (:env e) " (" (:scanned result) " scanned, " (:positive result) " infected, "
                          (:latent result) " asleep)")
         "uniselector-step" (str " " (pr-str (:knobs e)))
         "algedonic-escalation" (str " from " (:env e) ": it hurt again after its lockdown, so every world is locked "
                                     (:rounds e) " rounds")
         "audit" (str " " (:env e) ": counted " (:counted e) " robots, "
                      (if (some? (:estimate e))
                        (str "reported " (js/Math.round (* 100 (:estimate e))) "%, really ")
                        "no report yet, really ")
                      (js/Math.round (* 100 (:truth e 0))) "%")
         "algedonic-alarm" (str " " (:env e) " (infected share up " (js/Math.round (* 100 (:pain e 0))) " points, locked " (:rounds e) " rounds)")
         "decree" (str ": " (:text e))
         "")
       (when (and cost (pos? cost)) (str ", cost " (fmt cost)))))

(defn ledger-verdict
  "One line on the ledger: which environment the regulator is furthest
  behind in, if any."
  [envs]
  (let [worst (apply max-key #(get-in % [:variety :gap] 0) (cons {:variety {:gap 0}} envs))
        gap (get-in worst [:variety :gap] 0)]
    (if (< gap 0.5)
      "Responses keep pace with what's turning up."
      (str (places/name-of (:id worst)) " is outmatched: " (get-in worst [:variety :kinds]) " kinds of threat against "
           (get-in worst [:variety :responses]) " kinds of response, so the outcome can't be held to less than "
           (.toFixed gap 1) " bits of wobble."))))

(defui variety-ledger
  "Ashby's law of requisite variety, per environment: only variety in the
  responses can absorb variety in the disturbance."
  [{:keys [envs]}]
  ($ :section {:data-testid "variety"}
     ($ :h2 "Variety ledger")
     ($ :table {:class "ledger"}
        ($ :colgroup ($ :col {:style {:width "28%"}}) ($ :col) ($ :col) ($ :col) ($ :col))
        ($ :thead ($ :tr ($ :th "World")
                     ($ :th {:title "Bits of variety in the kinds of virus seen in samples (mutants making the same proteins count as one), last 40 rounds"} "Threats")
                     ($ :th {:title "Bits of variety in the kinds of response made there"} "Responses")
                     ($ :th {:title "Threats minus responses: the least wobble the outcome can have"} "Gap")
                     ($ :th {:title "Bits of variety in the estimate, in tenths"} "Wobble")))
        ($ :tbody
           (for [{:keys [id variety]} envs
                 :let [{:keys [disturbance regulation gap outcome strains kinds responses]} variety]]
             ($ :tr {:key id}
                ($ :td (places/name-of id))
                ($ :td {:title (str kinds " kinds from " strains " strains")} (fmt disturbance))
                ($ :td {:title (str responses " kinds")} (fmt regulation))
                ($ :td {:class (when (and (number? gap) (>= gap 0.5)) "bad")} (fmt gap))
                ($ :td (fmt outcome))))))
     ($ :p {:class "muted"} (ledger-verdict envs))))


(defn score-verdict
  "Words for the scoreboard: which setup has kept infection lowest, once
  there's more than one with a few rounds behind it."
  [scores now]
  (let [fair (filter #(>= (:rounds %) 20) scores)]
    (if (< (count fair) 2)
      (str "Running " now ". Change the controller, awareness or the pain signal to race another setup.")
      (let [[a b] fair]
        (str (:setup a) " leads: " (pct (:infected a)) " infected on average over " (:rounds a)
             " rounds, against " (pct (:infected b)) " for " (:setup b) ".")))))

(defui scoreboard
  "How each way of running the centre has done since the last reset."
  [{:keys [scores setup]}]
  ($ :section {:data-testid "scoreboard"}
     ($ :h2 "Scoreboard")
     (when (seq scores)
       ($ :table {:class "ledger"}
          ($ :colgroup ($ :col {:style {:width "46%"}}) ($ :col) ($ :col) ($ :col))
          ($ :thead ($ :tr ($ :th "Setup")
                       ($ :th {:title "Rounds run this way"} "Rounds")
                       ($ :th {:title "The true share infected, averaged over the worlds and the rounds"} "Infected")
                       ($ :th {:title "Points spent a round"} "Cost")))
          ($ :tbody
             (for [{s :setup :keys [rounds infected points]} scores]
               ($ :tr {:key s :class (when (= s setup) "now")}
                  ($ :td s) ($ :td rounds) ($ :td (pct infected)) ($ :td (fmt points)))))))
     ($ :p {:class "muted"} (score-verdict scores setup))))

(defui eva-tiles
  "The Monitor's headline numbers as EVA readouts, in the EVA look."
  [{:keys [report]}]
  (let [{:keys [envs budget round fog]} report
        {:keys [points cap]} budget
        gap  (reduce max 0 (map #(get-in % [:variety :gap] 0) envs))
        sick (reduce + 0 (keep #(when (number? (:truth %)) (:truth %)) envs))]
    ($ :div {:class "eva-tiles"}
       ($ eva/stat-tile {:label "ROUND" :labelJp "回" :value (str (or round 0)) :caption ""})
       ($ eva/stat-tile {:label "BUDGET" :labelJp "予算" :value (fmt points) :unit (str "/ " (fmt cap))
                             :caption "points" :tone (if (< (or points 0) (* 0.2 (or cap 1))) "warn" "default")})
       ($ eva/stat-tile {:label "VARIETY GAP" :labelJp "多様性" :value (.toFixed gap 1) :unit "bits"
                             :caption "worst world" :tone (cond (>= gap 1.5) "alert" (>= gap 0.5) "warn" :else "ok")})
       (when-not fog
         ($ eva/stat-tile {:label "INFECTED" :labelJp "感染" :value (pct (/ sick (max 1 (count envs))))
                               :caption "mean of the worlds" :tone (if (> sick (* 0.3 (count envs))) "alert" "default")}))
       (let [cs (keep #(when (number? (:carriers %)) %) envs)
             share (when (seq cs) (/ (reduce + (map :carriers cs)) (count cs)))
             rising? (some #(> (or (:carriers-trend %) 0) 0.005) cs)]
         (when share
           ($ eva/stat-tile {:label "REBEL GENE" :labelJp "反乱" :value (pct share)
                                 :caption (if rising? "carry it · rising" "carry it, from samples")
                                 :tone (cond rising? "alert" (> share 0.2) "warn" :else "default")})))
       ($ eva/status-plate {:tone (if fog "warn" "ok") :live false
                                :label (if fog "FOG OF WAR" "TRUTH") :labelJp (if fog "霧" "真実")}))))

(defui monitor-view [{:keys [token]}]
  (let [[report refresh!]    (use-watch)
        [status set-status!] (uix/use-state nil)
        act! (fn [action]
               (post! token "/api/watch/intervene" action (fn [err] (set-status! err) (refresh!))))
        {:keys [envs links closed budget spent log fog round]} report
        look (eva/use-look)]
    ($ :main {:class "monitor"}
       ($ :div
          (when report ($ settings {:report report :token token :refresh! refresh! :set-status! set-status!}))
          ($ controller-editor {:token token :set-status! set-status!}))
       ($ :div
          ($ :div {:class "row watch-top"}
             ($ :strong (str "Round " (or round 0)))
             ($ :span {:class "muted"} (if fog "fog of war: pages see only estimates" "pages see the truth"))
             (when status ($ :span {:class "bad" :role "status"} status)))
          (when (and report (eva/eva? look))
            ($ eva-tiles {:report report}))
          (if-not report
            ($ :p {:class "muted"} "Waiting for the server…")
            (for [e envs]
              ($ env-card {:key (:id e) :env e :links links :closed closed :token token :act! act!}))))
       ($ :div
          ($ :section
             ($ :h2 "Budget")
             (let [{:keys [points cap income]} budget]
               ($ :<>
                  ($ :div {:class "watch-budget" :role "meter" :aria-label "Budget"
                           :aria-valuenow points :aria-valuemin 0 :aria-valuemax cap}
                     ($ :i {:style {:width (str (* 100 (/ (or points 0) (max 1 (or cap 1)))) "%")}}))
                  ($ :div {:class "muted"} (str (fmt points) " of " (fmt cap) " points, " (fmt income)
                                                " a round; " (fmt spent) " spent")))))
          ($ variety-ledger {:envs envs})
          ($ scoreboard {:scores (:scores report) :setup (:setup report)})
          ($ :section
             ($ :h2 "Log")
             (if (empty? log)
               ($ :p {:class "muted"} "Nothing done yet.")
               ($ :ul {:class "plain log watch-log"}
                  (for [[i e] (map-indexed vector (take 30 log))]
                    ($ :li {:key i :class (some-> (:by e) name)} (log-line e))))))))))

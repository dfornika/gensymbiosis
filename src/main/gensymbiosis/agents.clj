(ns gensymbiosis.agents
  "The server's own agents: language models that check in on the game
  from time to time and act in it through tools, like a player's agent
  does over MCP, but from inside the server.

  Each agent (see gensymbiosis.agents.overseer) is a prompt, a briefing
  and some tools. A check-in is one short conversation with a model on
  Amazon Bedrock (gensymbiosis.agents.bedrock): the agent gets its prompt,
  the notebook it wrote last time and a briefing on the game, calls its
  tools a few times, and ends by writing its notebook again. Then it
  sleeps until the next one. The notebook is all it remembers.

  Three kinds of check-in, each with its own model and length:
    :daily   the first of the day, after :at-hour (Pacific): the long look
    :hourly  every :every-min minutes, whether anyone is playing or not
    :quick   every :every-min minutes while someone has a page open

  What it may spend is capped: :daily-cap dollars a day for each agent,
  and :monthly-cap dollars a month for them all, counted from the tokens
  each answer reports at `models` prices. Nothing calls a model unless
  the server's config turns agents on (GENSYMBIOSIS_AGENTS=true) and the
  agent is enabled.

  Settings, spending, notebooks and a log of check-ins are kept in
  agents.edn in the agents' folder (GENSYMBIOSIS_AGENTS_DIR); a prompt in
  <folder>/prompts/<agent>.md takes the place of the one in
  resources/agents. Without a folder, everything lives in memory."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.logging :as log]
            [jsonista.core :as json])
  (:import [java.io File]
           [java.time Instant LocalDate ZonedDateTime ZoneId]
           [java.time.format DateTimeFormatter]
           [java.util.concurrent Executors ScheduledExecutorService TimeUnit]))

;; ---------------------------------------------------------------------------
;; Models and prices

(def models
  "The models an agent may use: Bedrock inference profile and USD per
  million tokens [input output cache-read cache-write], ca-central-1,
  December 2026. `ca.` profiles keep everything in Canada; `global.`
  ones may not."
  (array-map
   "haiku-5.5"   {:label "Claude Haiku 5.5" :id "ca.anthropic.claude-haiku-5-5"
                  :price [0.11 0.55 0.011 0.1375] :cache? true}
   "sonnet-5.5"  {:label "Claude Sonnet 5.5" :id "ca.anthropic.claude-sonnet-5-5"
                  :price [2.20 11.0 0.11 2.75] :cache? true}
   "haiku-4.5"   {:label "Claude Haiku 4.5 (global)" :id "global.anthropic.claude-haiku-4-5-20251001-v1:0"
                  :price [1.0 5.0 0.1 1.25] :cache? true}
   "nova-lite"   {:label "Amazon Nova Lite" :id "ca.amazon.nova-lite-v1:0"
                  :price [0.064 0.256 0.016 0.0] :cache? false}
   "nova-2-lite" {:label "Amazon Nova 2 Lite (global)" :id "global.amazon.nova-2-lite-v1:0"
                  :price [0.32 2.67 0.08 0.0] :cache? false}))

(defn cost
  "What `usage` ({:input :output :cache-read :cache-write} tokens) cost on
  model `m`, in dollars."
  [m {:keys [input output cache-read cache-write]}]
  (let [[pi po pr pw] (:price (models m) [0 0 0 0])]
    (/ (+ (* pi (or input 0)) (* po (or output 0)) (* pr (or cache-read 0)) (* pw (or cache-write 0))) 1e6)))

;; ---------------------------------------------------------------------------
;; Settings

(def kinds [:daily :hourly :quick])

(def default-settings
  "A new agent's settings: off until someone turns it on."
  {:enabled?  false
   :daily-cap 1.0
   :daily     {:on? true :model "sonnet-5.5" :turns 12 :at-hour 7}
   :hourly    {:on? true :model "haiku-5.5" :turns 8 :every-min 60}
   :quick     {:on? true :model "haiku-5.5" :turns 5 :every-min 15}})

(def default-global {:monthly-cap 25.0})

(def zone "Days start at midnight here (as the leaderboard's do)." (ZoneId/of "America/Vancouver"))

(defn today [^long now-ms] (str (LocalDate/ofInstant (Instant/ofEpochMilli now-ms) zone)))
(defn- month [now-ms] (subs (today now-ms) 0 7))
(defn- hour [^long now-ms] (.getHour (ZonedDateTime/ofInstant (Instant/ofEpochMilli now-ms) zone)))
(defn clock [^long now-ms]
  (.format (ZonedDateTime/ofInstant (Instant/ofEpochMilli now-ms) zone)
           (DateTimeFormatter/ofPattern "EEEE d MMMM yyyy, HH:mm zzz")))

(defn- clamp [lo hi x] (max lo (min hi x)))

(defn clean-settings
  "Settings `s` made sensible: known models, turns 1-20, minutes 5-1440,
  caps 0-20 dollars, an hour 0-23."
  [s]
  (let [s (merge-with (fn [a b] (if (map? a) (merge a b) b)) default-settings s)
        kind (fn [k]
               (let [{:keys [model turns every-min at-hour] :as v} (get s k)]
                 (cond-> (assoc v :on? (boolean (:on? v))
                                :model (if (models model) model (get-in default-settings [k :model]))
                                :turns (long (clamp 1 20 (or turns 5))))
                   every-min (assoc :every-min (long (clamp 5 1440 every-min)))
                   at-hour   (assoc :at-hour (long (clamp 0 23 at-hour))))))]
    (-> s
        (assoc :enabled? (boolean (:enabled? s))
               :daily-cap (double (clamp 0 20 (or (:daily-cap s) 1.0))))
        (assoc :daily (kind :daily) :hourly (kind :hourly) :quick (kind :quick)))))

;; ---------------------------------------------------------------------------
;; What's kept

(defn- file-of ^File [dir & parts] (apply io/file dir parts))

(defn- load-state [dir]
  (let [f (some-> dir (file-of "agents.edn"))]
    (or (when (and f (.exists f))
          (try (edn/read-string (slurp f))
               (catch Exception e (log/warn e "Couldn't read" (str f) "- starting the agents afresh") nil)))
        {})))

(defn- save! [{:keys [dir state]}]
  (when dir
    (try
      (let [f   (file-of dir "agents.edn")
            tmp (file-of dir "agents.edn.tmp")]
        (io/make-parents f)
        (spit tmp (pr-str (dissoc @state :running)))
        (.renameTo tmp f))
      (catch Exception e (log/warn e "Couldn't save the agents' state")))))

(defn update!
  "Change what the agents keep (like swap! on it), and save it."
  [ag f & args]
  (let [v (apply swap! (:state ag) f args)]
    (save! ag)
    v))

(defn settings [ag id] (clean-settings (get-in @(:state ag) [:settings id])))
(defn global [ag] (merge default-global (:global @(:state ag))))

(defn set-settings!
  "Change agent `id`'s settings (merged into what it has, then cleaned)."
  [ag id changes]
  (update! ag update-in [:settings id] (fn [s] (clean-settings (merge-with (fn [a b] (if (map? a) (merge a b) b))
                                                                          (clean-settings s) changes))))
  (settings ag id))

(defn set-global! [ag {:keys [monthly-cap]}]
  (when (number? monthly-cap)
    (update! ag assoc-in [:global :monthly-cap] (double (clamp 0 200 monthly-cap))))
  (global ag))

;; Spending

(defn spent-today [ag id now] (get-in @(:state ag) [:spend (today now) id] 0.0))
(defn spent-month
  "Dollars spent this month, by agent `id` or (with no id) by all."
  ([ag now] (reduce + 0.0 (for [[d by] (:spend @(:state ag)) :when (str/starts-with? d (month now))
                                [_ v] by] v)))
  ([ag id now] (reduce + 0.0 (for [[d by] (:spend @(:state ag)) :when (str/starts-with? d (month now))]
                               (get by id 0.0)))))

(defn- spend! [ag id now usd]
  (update! ag (fn [s] (-> s
                          (update-in [:spend (today now) id] (fnil + 0.0) usd)
                          ;; keep about two months of days
                          (update :spend #(into (sorted-map) (take-last 62 (sort-by key %))))))))

(defn broke?
  "Why agent `id` mayn't spend more now, or nil."
  [ag id now]
  (cond
    (>= (spent-today ag id now) (:daily-cap (settings ag id))) "today's budget is spent"
    (>= (spent-month ag now) (:monthly-cap (global ag)))        "this month's budget is spent"))

;; Notebooks and the log

(def log-size 60)
(def notebook-max 4000)

(defn notebook [ag id] (get-in @(:state ag) [:notebook id :text] ""))

(defn- write-notebook! [ag id now text]
  (let [text (let [t (str/trim (str text))] (subs t 0 (min notebook-max (count t))))]
    (update! ag (fn [s]
                  (let [old (get-in s [:notebook id])]
                    (cond-> (assoc-in s [:notebook id] {:text text :at now})
                      old (update-in [:notebooks id] (fn [v] (vec (take-last log-size (conj (or v []) old)))))))))))

(defn check-ins "Agent `id`'s check-ins, newest first." [ag id]
  (reverse (get-in @(:state ag) [:log id])))

(defn- log-check-in! [ag id entry]
  (update! ag update-in [:log id] (fn [v] (vec (take-last log-size (conj (or v []) entry))))))

;; Prompts

(defn default-prompt [id] (some-> (io/resource (str "agents/" id ".md")) slurp))

(defn prompt
  "Agent `id`'s prompt: its own (in the agents' folder, or set here) if
  it has one, else the default from resources/agents."
  [ag id]
  (or (some-> (:dir ag) (file-of "prompts" (str id ".md")) (#(when (.exists ^File %) (slurp %))))
      (get-in @(:state ag) [:prompts id])
      (default-prompt id)
      ""))

(defn own-prompt? [ag id]
  (boolean (or (some-> (:dir ag) (file-of "prompts" (str id ".md")) (#(.exists ^File %)))
               (get-in @(:state ag) [:prompts id]))))

(defn set-prompt!
  "Give agent `id` its own prompt, or (nil or blank) go back to the default."
  [ag id text]
  (let [text (when-not (str/blank? text) (str/replace (str text) "\r\n" "\n"))]
    (if-let [dir (:dir ag)]
      (let [f (file-of dir "prompts" (str id ".md"))]
        (if text (do (io/make-parents f) (spit f text)) (.delete f)))
      (update! ag (fn [s] (if text (assoc-in s [:prompts id] text) (update s :prompts dissoc id)))))
    (prompt ag id)))

;; ---------------------------------------------------------------------------
;; When

(defn due
  "Which kind of check-in agent `id` is due, or nil: the daily one first,
  then the hourly, then a quick one if someone's playing (`active?`)."
  [settings last now active?]
  (let [{:keys [daily hourly quick]} settings
        mins (fn [t] (if t (/ (- now t) 60000.0) Double/MAX_VALUE))]
    (when (:enabled? settings)
      (cond
        (and (:on? daily) (not= (today now) (:daily last)) (>= (hour now) (:at-hour daily 7))) :daily
        (and (:on? hourly) (>= (mins (:broad last)) (:every-min hourly 60)))                     :hourly
        (and (:on? quick) active? (>= (mins (:any last)) (:every-min quick 15)))                  :quick))))

;; ---------------------------------------------------------------------------
;; A check-in

(def ^:private notebook-tool
  {:name "notebook_write"
   :description (str "Write your notebook: everything you want to remember next time (it's all you'll have, "
                     "besides a fresh briefing). What you saw, what you did and why, what you mean to do, "
                     "who you're watching. Plain text, at most " notebook-max " characters. Call it once, last.")
   :input-schema {:type "object" :properties {:text {:type "string"}} :required ["text"]}})

(def ^:private rules
  (str "\n\n---\nHow your check-ins work: you aren't watching all the time. Now and then you wake, read the "
       "notebook you wrote last time and a briefing on the game, act with your tools, and go back to sleep. "
       "Keep your thinking short; act, don't narrate. Before you finish, call notebook_write with what you want "
       "to remember: it is all you will remember."))

(def kind-words
  {:daily  "your daily check-in: the long look. Take stock of the whole game and set your course for the day."
   :hourly "your hourly check-in: see what's changed and make any broad moves."
   :quick  "a quick check-in while players are here: respond to what's happening now, in a few moves at most."})

(defn- tool-result [run args]
  (try (let [r (run args)]
         (if (and (map? r) (:error r)) {:content r :error? true} {:content (or r {:ok true})}))
       (catch Exception e
         (log/warn e "An agent's tool threw")
         {:content {:error (or (ex-message e) (str (class e)))} :error? true})))

(defn check-in!
  "Run one check-in of agent `id` (of kind `kind`) now, and log it.
  Returns the log entry. `sys` is the system the agent's tools act on."
  [ag sys id kind]
  (let [agent    ((:agents ag) id)
        now      ((:now ag))
        st       (settings ag id)
        {:keys [model turns]} (get st kind)
        m        (models model)
        tools    (into (vec ((:tools agent) sys ag)) [notebook-tool])
        by-name  (into {} (map (juxt :name identity)) tools)
        briefing (try ((:briefing agent) sys ag) (catch Exception e (log/warn e "Briefing failed") {:error (ex-message e)}))
        opening  (str "It is " (clock now) ". This is " (kind-words kind)
                      "\n\nYour notebook from last time:\n"
                      (let [n (notebook ag id)] (if (str/blank? n) "(empty: this is your first check-in)" n))
                      "\n\nBriefing:\n" (json/write-value-as-string briefing))
        request  (fn [msgs] {:model (:id m) :system (str (prompt ag id) rules) :messages msgs
                             :tools (mapv #(select-keys % [:name :description :input-schema]) tools)
                             :max-tokens 1024 :cache? (:cache? m)})
        started  (System/currentTimeMillis)]
    (loop [msgs  [{:role :user :content [{:text opening}]}]
           turn  1
           usage {}
           calls []
           noted? false]
      (let [stop (fn [{:keys [why text usage calls noted? turns]}]
                   (let [usd   (cost model usage)
                         entry (cond-> {:at now :kind kind :model model :turns turns :usage usage
                                        :usd usd :tools calls :ms (- (System/currentTimeMillis) started)
                                        :notebook? (boolean noted?)}
                                 text (assoc :dispatch (let [t (str/trim text)] (subs t 0 (min 800 (count t)))))
                                 why  (assoc :stopped why))]
                     (log-check-in! ag id entry)
                     (log/info "Agent" id kind "check-in:" turns "turns," (count calls) "tool calls,"
                               (format "$%.4f" usd) (or why ""))
                     entry))]
        (if-let [why (and (> turn 1) (broke? ag id ((:now ag))))]
          (stop {:why why :usage usage :calls calls :noted? noted? :turns (dec turn)})
          (let [answer (try ((:converse ag) (request msgs))
                            (catch Exception e {:error (or (ex-message e) (str (class e)))}))]
            (if (:error answer)
              (stop {:why (str "the model call failed: " (:error answer))
                     :usage usage :calls calls :noted? noted? :turns (dec turn)})
              (let [usage (merge-with + usage (:usage answer))
                    _     (spend! ag id ((:now ag)) (cost model (:usage answer)))
                    said  (str/join "\n" (keep :text (:content answer)))
                    uses  (keep :tool-use (:content answer))]
                (if (or (empty? uses) (not= :tool_use (:stop-reason answer)))
                  (stop {:why (when (= :max_tokens (:stop-reason answer)) "it ran out of words") :text said
                         :usage usage :calls calls :noted? noted? :turns turn})
                  (let [results (for [{use-id :id :keys [name input]} uses
                                      :let [t (by-name name)
                                            r (cond
                                                (nil? t) {:content {:error (str "there's no tool " name)} :error? true}
                                                (= "notebook_write" name)
                                                (do (write-notebook! ag id ((:now ag)) (:text input)) {:content {:ok true}})
                                                :else (tool-result (:run t) input))]]
                                  {:tool-result (assoc r :id use-id) :name name})
                        results (doall results)
                        noted?  (or noted? (some #(= "notebook_write" (:name %)) results))
                        calls   (into calls (map (fn [{:keys [name] r :tool-result}]
                                                   (cond-> {:tool name} (:error? r) (assoc :error true))))
                                      results)
                        last?   (>= turn turns)
                        reply   (cond-> (mapv #(select-keys % [:tool-result]) results)
                                  (and (= turn (dec turns)) (not noted?))
                                  (conj {:text "That's nearly all your time: write your notebook now."}))]
                    (if (or last? (and noted? (every? #(= "notebook_write" (:name %)) results)))
                      (stop {:why (when (and last? (not noted?)) "out of turns before writing its notebook") :text said
                             :usage usage :calls calls :noted? noted? :turns turn})
                      (recur (into msgs [{:role :assistant :content (:content answer)}
                                         {:role :user :content reply}])
                             (inc turn) usage calls noted?))))))))))))

;; ---------------------------------------------------------------------------
;; Starting, stopping, and the clock

(defn create
  "The agents, for the config's :agents ({:on? :dir :region}). `agents`
  maps an id to {:name :briefing (fn [sys ag]) :tools (fn [sys ag] [tool...])},
  where a tool is {:name :description :input-schema :run (fn [args])}.
  `converse` defaults to Bedrock in :region; `now` to the clock."
  [{:keys [on? dir region]} agents & {:keys [converse now]}]
  (let [dir (when-not (str/blank? dir) dir)]
    {:on?      (boolean on?)
     :dir      dir
     :agents   agents
     :state    (atom (load-state dir))
     :running  (atom #{})
     :converse (or converse
                   ;; Bedrock's SDK loads only once a model is first called.
                   (let [c (delay ((requiring-resolve 'gensymbiosis.agents.bedrock/converse-fn) (or region "ca-central-1")))]
                     (fn [req] (@c req))))
     :now      (or now #(System/currentTimeMillis))
     :executor (atom nil)}))

(defn running? [ag id] (contains? @(:running ag) id))

(defn last-times [ag id] (get-in @(:state ag) [:last id]))

(defn- begin! [ag sys id kind]
  (when (and (:on? ag) (not (running? ag id)) (not (broke? ag id ((:now ag)))))
    (swap! (:running ag) conj id)
    (let [now ((:now ag))]
      (update! ag update-in [:last id]
               (fn [l] (cond-> (assoc l :any now)
                         (#{:daily :hourly} kind) (assoc :broad now)
                         (= :daily kind) (assoc :daily (today now))))))
    (future
      (try (check-in! ag sys id kind)
           (catch Throwable t (log/error t "Agent" id "check-in failed"))
           (finally (swap! (:running ag) disj id))))))

(defn check-in-now!
  "Start a check-in of agent `id` now (kind :hourly unless said), unless
  agents are off, it's already checking in, or it's spent its budget.
  -> nil, or why not."
  ([ag sys id] (check-in-now! ag sys id :hourly))
  ([ag sys id kind]
   (cond
     (not (:on? ag))                 "agents are off on this server (GENSYMBIOSIS_AGENTS)"
     (not ((:agents ag) id))         (str "there's no agent " id)
     (running? ag id)                "it's checking in already"
     (broke? ag id ((:now ag)))      (broke? ag id ((:now ag)))
     :else (do (begin! ag sys id kind) nil))))

(defn tick!
  "Start whatever check-ins are due. `active?` says whether anyone is playing."
  [ag sys active?]
  (doseq [id (keys (:agents ag))
          :let [now  ((:now ag))
                kind (due (settings ag id) (last-times ag id) now active?)]
          :when (and kind (not (running? ag id)) (not (broke? ag id now)))]
    (begin! ag sys id kind)))

(defn start!
  "Look every 30 seconds for check-ins that are due, if agents are on."
  [ag sys active?]
  (when (:on? ag)
    (let [^ScheduledExecutorService ex
          (Executors/newSingleThreadScheduledExecutor
           (reify java.util.concurrent.ThreadFactory
             (newThread [_ r] (doto (Thread. ^Runnable r "agents") (.setDaemon true)))))]
      (.scheduleWithFixedDelay ex
                               ^Runnable (fn [] (try (tick! ag sys (active?))
                                                     (catch Throwable t (log/error t "Agents' clock"))))
                               30 30 TimeUnit/SECONDS)
      (reset! (:executor ag) ex)
      (log/info "Agents on:" (str/join ", " (keys (:agents ag)))
                (if (:dir ag) (str "| kept in " (:dir ag)) "| kept in memory"))))
  ag)

(defn stop! [ag]
  (some-> ^ScheduledExecutorService @(:executor ag) (.shutdownNow))
  (reset! (:executor ag) nil)
  ag)

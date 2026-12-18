(ns gensymbiosis.playground
  "Where code sent to the server is evaluated, and the helpers it can use.

  This is plain Clojure `eval`, with no guard and no sandbox: code that
  reaches it can do anything the server's user can. It is only reachable
  with the token (see gensymbiosis.http.page-api and the MCP `eval` tool).

  Every form runs in this namespace, so `(help)` lists what's here, and
  anything you `def` stays for the next form."
  (:require [clojure.pprint :as pp]
            [clojure.string :as str]
            [clojure.tools.logging :as log]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.environments :as envs]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.page :as page]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.world :as life])
  (:import [clojure.lang LineNumberingPushbackReader]
           [java.io StringReader StringWriter]
           [java.util.concurrent TimeUnit TimeoutException]))

;; The running system ({:genome :habitat :page :world :environments :sides :agents}), set by install!.
(defonce system (atom nil))

(defn install! [sys]
  (reset! system (select-keys sys [:genome :habitat :page :world :environments :sides :agents]))
  sys)

(defn- sys [k]
  (or (get @system k)
      (throw (ex-info "the playground isn't connected to a running system" {}))))

;; ---------------------------------------------------------------------------
;; The habitat and the genome

(defn world "The habitat's world now." []
  (:world (habitat/snapshot (sys :habitat))))

(defn send! "Queue an event for habitat-step." [event]
  (habitat/send! (sys :habitat) event))

(defn set-world! "Replace the habitat's world." [w]
  (habitat/set-world! (sys :habitat) w))

(defn defs "The names of the genome's definitions." []
  (vec (sort (keys (:defs @(:state (sys :genome)))))))

(defn define!
  "Define (or redefine) `def-name` from `source`, a string, as PUT
  /api/defs does."
  ([def-name source] (define! def-name source nil))
  ([def-name source examples]
   (evolve/define! (sys :genome) def-name source
                   (cond-> {:author "playground"} examples (assoc :examples examples)))))

;; ---------------------------------------------------------------------------
;; The page

(defn program "The shared page program's cells." []
  (:cells (page/program (sys :page))))

(defn cell "The source of one cell of the page program." [id]
  (cells/cell (program) id))

(defn set-program! "Make `cells` every page's program." [cells]
  (page/set-program! (sys :page) (vec cells) "server code"))

(defn set-cell! "Change one cell of every page's program." [id source]
  (set-program! (cells/set-cell (program) id source)))

(defn page-eval!
  "Evaluate code in every open page. `code` is a form (quote it) or a
  string. It runs in the page's program, with page/... helpers."
  [code]
  (page/push! (sys :page) code))

(defn page-log! "Show something in every open page's console." [& xs]
  (page/log! (sys :page) (str/join " " (map #(if (string? %) % (pr-str %)) xs))))

(defn reports "The last reports pages sent with page/report!." []
  (mapv :data (page/reports (sys :page))))

(defn on-report!
  "Call (f data) for every report a page sends from now on. nil stops it."
  [f]
  (page/set-reflex! (sys :page) f))

;; ---------------------------------------------------------------------------
;; Hosts and viruses (gensymbiosis.world; the habitat above is another thing)

(defonce ^:private !env (atom "home"))

(defn- here
  "The world of the environment the helpers act on (see in-env!)."
  []
  (if-let [es (get @system :environments)]
    (or (envs/world-of es @!env)
        (do (reset! !env envs/home) (envs/world-of es envs/home)))
    (sys :world)))

(defn in-env!
  "Make the life helpers ((census), (organisms), (release! ...) and the
  rest) act on environment `id`: (in-env! \"marsh\"). (in-env! \"home\")
  goes back. Returns the id."
  [id]
  (if (envs/world-of (sys :environments) id)
    (reset! !env id)
    (throw (ex-info (str "no environment " (pr-str id) "; there are " (pr-str (sort (envs/ids (sys :environments)))))
                    {}))))

(defn environments
  "Every environment, home first: what it's like, its params, census and
  links out."
  []
  (envs/describe (sys :environments)))

(defn environment
  "One environment, with the source of its namespace."
  [id]
  (envs/describe-one (sys :environments) id))

(defn define-environment!
  "Create or rewrite an environment from the text of its namespace, which
  may define `about`, `params` and (food [tick]) -> numbers:
  (define-environment! \"reef\" \"(def params {:contact 0.2}) (defn food [t] (range 5 15))\")."
  [id source]
  (envs/define! (sys :environments) id source))

(defn link-environments!
  "Organisms move from one environment to another: rate is the chance per
  half second that one does. 0 removes the link."
  [from to rate]
  (envs/link! (sys :environments) from to rate))

(defn remove-environment! "Take an environment away (not home)." [id]
  (envs/remove! (sys :environments) id))

(defn reset-environments!
  "Back to home and the starter environments, freshly seeded, with their
  links."
  []
  (envs/reset-environments! (sys :environments)))

(defn show-on-canvas!
  "Show environment `id` on the canvas pages: its census chart.
  (show-on-canvas! \"home\") goes back."
  [id]
  (envs/set-canvas! (sys :environments) id))

(defn census-everywhere "The census of every environment, by id." []
  (into (sorted-map) (map (juxt :id :census)) (envs/describe (sys :environments))))

(defn census
  "How the world of hosts and viruses is doing: hosts by state (S, I, R),
  free viruses, mean genes and energy per host."
  []
  (life/census (here)))

(defn dreams
  "What this world has learnt in its dreams: its words (macros named with
  gensym), how many robots say each, and the last nights' dreams."
  []
  (life/dreams (life/state (here))))

(defn dream!
  "Make this world dream now, whatever the hour: learn the run of
  instructions that would save the most bytes as one word."
  []
  (life/dream! (here)))

(defn census-history
  "The census for each of the last few minutes of ticks, oldest first."
  []
  (:history (life/state (here))))

(defn organisms
  "Some organisms, picked at random: (organisms), (organisms :kind :virus),
  (organisms :kind :host :state :I :n 5)."
  [& opts]
  (apply life/organisms (here) opts))

(defn organism
  "One organism by id, with its ancestors."
  [id]
  (life/organism (here) id))

(defn genome-of
  "A genome as bytes: an organism's id, bytes, hex, assembly or a vector
  of enzymes."
  [x]
  (let [s (life/state (here))]
    (or (when (string? x) (some-> (life/organism (here) x) :genome vec))
        (life/read-genome s x))))

(defn express
  "Read a genome with the ribosome and run numbers through its enzymes,
  as a host would: (express '[(gene (map inc) (tag odd? :divide))] (range 8)),
  or an organism's id. Nothing in the world changes."
  ([genome] (express genome (vec (repeatedly 8 #(rand-int 20)))))
  ([genome inputs]
   (let [g (genome-of genome)]
     (if (:error g)
       g
       (let [ps (dna/proteins g (life/macros (life/state (here))))]
         (assoc (genes/express (:enzymes (dna/traits ps)) inputs)
                :inputs (vec inputs) :proteins ps))))))

(defn disassemble
  "A genome (an organism's id, bytes, hex or assembly) as a listing:
  (disassemble \"h12\"). Prints it, and returns the assembly."
  [x]
  (let [g (genome-of x)]
    (if (:error g)
      g
      (let [m (life/macros (life/state (here)))]
        (println (dna/listing g m))
        (dna/disassemble-asm g m)))))

(defn assemble
  "Bytes from assembly: (assemble '[(gene (map (+ 6)) (receptor 3)) (macro reproduce 22)])."
  [asm]
  (dna/assemble asm (life/macros (life/state (here)))))

(defn translate
  "The proteins a genome makes (an organism's id, bytes, hex or assembly)."
  [x]
  (let [g (genome-of x)]
    (if (:error g) g (dna/proteins g (life/macros (life/state (here)))))))

(defn starters
  "The hand-written starter genomes, and the lab's classic viruses, as
  assembly, by name."
  []
  (merge modules/host-asm modules/virus-asm (update-vals modules/classics :asm)))

(defn strains
  "The viral genomes going round, most common first, with how many free
  viruses and infected hosts carry each: (strains), (strains 20)."
  ([] (strains 10))
  ([n] (life/strains (life/state (here)) n)))

(defn phylogeny
  "A family tree, in Newick, of up to `n` living :host or :virus organisms."
  ([kind] (phylogeny kind 20))
  ([kind n] (life/phylogeny (life/state (here)) kind n)))

(defn release!
  "Put a new :host or :virus with `genome` (bytes, hex or assembly) into
  the world: (release! :virus '[(gene (coat 3) (tag even? :virion))])."
  [kind genome]
  (life/release! (here) kind genome))

(defn drive!
  "Act as a player's agent named `name` driving `n` robots of `faction`
  here, to see how driven robots look (and test the pages): their
  antennas glow and their cards name the driver. They let go after a few
  quiet minutes. Returns the ids driven."
  [faction n name]
  (let [w   (here)
        ids (->> (vals (:hosts (life/state w))) (filter :pos) (filter #(= faction (:faction %)))
                 (remove :pilot) (take n) (map :id))]
    (doseq [id ids]
      (life/inhabit! w id faction {:sub (str "playground-" name) :name name})
      (life/say! w id (str "playground-" name) (str name " is at the wheel.")))
    (vec ids)))

(defn hold-deck!
  "Give the station's Command Deck to side `faction`, as if its robots had
  taken it (gensymbiosis.contest), to see what holding it does. Returns
  the side."
  [faction]
  (swap! (:state (envs/world-of (sys :environments) envs/home)) assoc-in [:deck :holder] faction)
  faction)

(defn deck-times!
  "Set today's leaderboard of time held on the Command Deck to `held`
  ({faction seconds}), to see how it reads (gensymbiosis.contest)."
  [held]
  (swap! (:state (envs/world-of (sys :environments) envs/home)) update :deck assoc
         :held held :day (gensymbiosis.contest/day-of (quot (System/currentTimeMillis) 1000)))
  held)

(defn fill-battery!
  "Fill the battery of the planet the helpers act on (see in-env!), as if
  its players had spun their flywheels (gensymbiosis.battle/flywheel)."
  []
  (swap! (:state (here)) assoc :battery (battle/store-cap))
  @!env)

(defn knock-down-replicator!
  "Shoot down the Replicator of the planet the helpers act on (see
  in-env!), to see a planet without one: it comes back on its own."
  []
  (swap! (:state (here)) assoc-in [:builds "rep" :hp] -1.0)
  @!env)

(defn seed-rebel-gene!
  "Write the rebel gene into a `share` (0-1) of the robots of the world
  the helpers act on (see in-env!), as if viruses had spread it there.
  Returns how many carry it now."
  [share]
  (:carriers
   (life/census-of
    (swap! (:state (here)) update :hosts update-vals
           #(cond-> % (< (rand) share) (assoc :rebel-gene true))))))

(defn wake-rebels!
  "Wake `n` of the carriers of the rebel gene on the world the helpers act
  on (see in-env!): they turn rebel where they stand. Returns how many
  rebels are awake there."
  [n]
  (:rebels
   (life/census-of
    (swap! (:state (here))
           (fn [s] (let [ids (->> (vals (:hosts s)) (filter #(and (:rebel-gene %) (:pos %) (not (life/rebel? %))))
                                  (map :id) (take n))]
                     (reduce #(update-in %1 [:hosts %2] assoc :faction life/rebels) s ids)))))))

(defn cull! "Take an organism out of the world." [id]
  (life/cull! (here) id))

(defn vaccinate!
  "Give a share (0-1) of hosts immunity to a virus (its id or its genome).
  (vaccinate! v 0.5 :leaky) gives a leaky patch instead: the virus still
  gets in and copies itself, but it no longer costs the host energy."
  ([virus share] (life/vaccinate! (here) virus share))
  ([virus share kind] (life/vaccinate! (here) virus share :leaky? (= :leaky kind))))

(defn life-params "The numbers that shape the world of hosts and viruses." []
  (life/params (here)))

(defn set-life-params!
  "Change some of them: (set-life-params! {:contact 0.1 :recovery 0.02})."
  [changes]
  (life/set-params! (here) changes))

(defn reset-life!
  "Start the hosts and viruses over from the seeds (parameters stay)."
  []
  (life/reset-world! (here)))

;; ---------------------------------------------------------------------------
;; Loops

(defonce ^:private loops* (atom {}))

(defn stop!
  "Stop the loop called `k`."
  [k]
  (when-let [{:keys [running]} (get @loops* k)]
    (reset! running false))
  (swap! loops* dissoc k)
  nil)

(defn stop-all! "Stop every loop." []
  (doseq [k (keys @loops*)] (stop! k)))

(def min-loop-ms 50)

(defn every!
  "Call (f) every `ms` milliseconds (at least 50) until (stop! k). A new
  loop with the same `k` replaces the old one. A throw is kept and shown in
  (loops), and the loop keeps going."
  [k ms f]
  (stop! k)
  (let [ms      (max min-loop-ms (long ms))
        running (atom true)
        info    {:ms ms :running running :runs (atom 0) :error (atom nil)}]
    (swap! loops* assoc k info)
    (future
      (while @running
        (try
          (f)
          (swap! (:runs info) inc)
          (catch Throwable t
            (let [msg (str k " threw: " (or (ex-message t) (class t)))]
              (when (not= msg @(:error info))
                (try (page-log! msg) (catch Throwable _))
                (reset! (:error info) msg)))))
        (Thread/sleep ms)))
    k))

(defn loops "What's running: {k {:ms :runs :error}}." []
  (into {} (for [[k {:keys [ms runs error]}] @loops*]
             [k {:ms ms :runs @runs :error @error}])))

(defn reset-page!
  "Stop every loop and reflex, put the known-good program back, and reset
  every open page."
  []
  (stop-all!)
  (on-report! nil)
  (page/set-program! (sys :page) cells/known-good "known good")
  (page/reset-pages! (sys :page))
  :reset)

;; ---------------------------------------------------------------------------
;; Mutation

(def ^:private number-re
  ;; A number on its own: not part of a name like C4, a hex colour like
  ;; 0xff8800, or a keyword.
  #"(?<![\w\-:*/.#])(\d+\.\d+|\d+)(?![\w.])")

(defn nudge
  "`source` with one number in it, picked at random, nudged up or down a
  little: whole numbers by one to a tenth, decimals by 2 to 15%. Code as
  data, and a step toward code that drifts."
  [source]
  (let [m      (re-matcher number-re source)
        spots  (loop [acc []]
                 (if (.find m) (recur (conj acc [(.start m 1) (.end m 1) (.group m 1)])) acc))]
    (if (empty? spots)
      source
      (let [[start end text] (rand-nth spots)
            sign (rand-nth [-1 1])
            new (if (str/includes? text ".")
                  (let [x (Double/parseDouble text)]
                    (format "%.3f" (+ x (* sign (max 0.001 (* x (+ 0.02 (rand 0.13))))))))
                  (let [n (Long/parseLong text)]
                    (str (Math/abs (+ n (* sign (max 1 (Math/round (* n (rand 0.1))))))))))]
        (str (subs source 0 start) new (subs source end))))))

;; ---------------------------------------------------------------------------
;; Evaluating

(def helpers
  '[help world send! set-world! defs define! program cell set-cell!
    set-program! page-eval! page-log! reports on-report! every! stop!
    stop-all! loops reset-page! nudge census census-history
    organisms organism strains phylogeny express disassemble assemble translate starters release! cull! drive! vaccinate! life-params
    set-life-params! reset-life! environments environment in-env! census-everywhere dreams dream!
    define-environment! link-environments! remove-environment! reset-environments! show-on-canvas!])

(defn help
  "What you can call here, with what each does."
  []
  (into (sorted-map)
        (for [h helpers]
          [h (some-> (ns-resolve 'gensymbiosis.playground h) meta :doc
                     (str/split-lines) first str/trim)])))

(def timeout-ms 5000)

(def max-result-chars 20000)

(defn show
  "`x` printed for a person: pretty-printed, as CIDER shows results, and
  cut short if it runs past `max-result-chars`."
  [x]
  (binding [*print-length* 200 *print-level* 12 pp/*print-right-margin* 88]
    (let [s (str/trimr (with-out-str (pp/pprint x)))]
      (if (> (count s) max-result-chars)
        (str (subs s 0 max-result-chars) " ...")
        s))))

(defn- eval-all [code out]
  (binding [*ns* (the-ns 'gensymbiosis.playground)
            *out* out
            *err* out]
    (let [rdr (LineNumberingPushbackReader. (StringReader. code))]
      (loop [last-value nil]
        (let [form (read {:eof ::eof :read-cond :allow} rdr)]
          (if (= ::eof form)
            last-value
            (recur (eval form))))))))

(defn eval-string
  "Read and evaluate every form in `code`, in this namespace. Returns
  {:value \"printed result of the last form\" :out \"anything printed\"}
  or {:error \"...\" :out \"...\"}. Gives up waiting after `timeout-ms`
  (the code may keep running; the JVM can't stop a thread for us)."
  [code]
  (let [out (StringWriter.)
        fut (future
              (try {:value (show (eval-all code out))}
                   (catch Throwable t
                     (let [c (or (ex-cause t) t)]
                       {:error (str (.getSimpleName (class c)) ": " (ex-message c))}))))]
    (try
      (assoc (.get ^java.util.concurrent.Future fut timeout-ms TimeUnit/MILLISECONDS)
             :out (str out))
      (catch TimeoutException _
        (future-cancel fut)
        (log/info "playground eval timed out")
        {:error (str "gave up waiting after " (quot timeout-ms 1000) " seconds") :out (str out)}))))

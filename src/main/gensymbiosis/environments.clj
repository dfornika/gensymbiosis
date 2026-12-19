(ns gensymbiosis.environments
  "Several worlds of hosts and viruses side by side, with migration
  between them.

  Each environment is a world (gensymbiosis.world) ticking on its own,
  defined by a small Clojure namespace, gensymbiosis.env.<id>, that anyone
  with the token can rewrite while it runs. The namespace may define:

    about   a line saying what the place is like
    params  overrides for the world's numbers (world/default-params):
            food band, contact, how long viruses last, and so on
    food    (fn [tick] -> numbers): what the environment puts out each
            tick; hosts take their batches from it. Without it, 0 to 19
            evenly.
    macros  slot (0-15) -> {:name :doc :bytes}: the local reading of
            macro bytes 240-255, over the defaults (gensymbiosis.life.dna)

  The `home` environment is the one the server starts with, and the one
  the canvas pages see unless someone points them at another (see
  `set-canvas!`): the canvas's census belongs to that environment. Links carry organisms from one environment to another: a link
  from A to B with rate r moves one organism (a host, or a free virus)
  with chance r every half second, so lineages, and epidemics, spread
  between places that select for different genomes."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [clojure.core.async :as a]
            [clojure.string :as str]
            [clojure.tools.logging :as log]
            [gensymbiosis.life.bloom :as bloom]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.sides :as sides]
            [gensymbiosis.contest :as contest]
            [gensymbiosis.vitals :as vitals]
            [gensymbiosis.world :as world])
  (:import [clojure.lang LineNumberingPushbackReader]
           [java.io StringReader]
           [java.util.concurrent TimeUnit TimeoutException]))

(def home "home")
(def max-environments 8)
(def id-pattern #"[a-z][a-z0-9-]{0,23}")
(def max-source-chars 20000)
(def define-timeout-ms 2000)
(def food-timeout-ms 200)
(def migrate-ms 500)
(def view-every
  "How many migration rounds between two views sent to pages (see `view`)."
  2)
(def view-points
  "How much of each environment's history a view carries."
  60)
(def galaxy-every
  "Migration rounds between two samples of the galaxy (ten seconds; see
  `sample-galaxy!`)."
  20)
(def vitals-every
  "Migration rounds between two vitals lines (a minute; see gensymbiosis.vitals)."
  (quot vitals/every-ms migrate-ms))
(def galaxy-points
  "How many galaxy samples are kept and sent: fifteen minutes."
  90)

(def home-source
  ";; home: the world every canvas page sees, through its portals.
;; Rewrite this namespace to change the place: `params` overrides the
;; world's numbers, `food` says what it puts out each tick, and `macros`
;; (slot 0-15 -> {:name :doc :bytes}) changes how the local ribosomes read
;; macro bytes 240-255. dna/assemble is there to help write :bytes.
(def about \"Where it all started: food from 0 to 19, the default numbers, and plenty of it.\")

(def params {:max-age 240 :min-hosts 0 :own-divide 0 :knockout 0.5 :faction-cap 40 :rebels 14
             :nutrients 320})

;; The station makes no robots of its own (:min-hosts 0), and the first crew
;; it starts with don't divide (:own-divide 0): robots come from their home
;; planets and reach the station through its gates. They live
;; two minutes (:max-age 240 ticks), and no faction here grows past 40 by
;; dividing (:faction-cap). Half the viruses that get in write
;; themselves into a weapon gene (:knockout 0.5) and disarm the robot until
;; it gets over them. Up to 14 rebels hold out in the bunks, as long as
;; their supplies last: they eat poorly and have weak immune systems.
")

(def starters
  "Environments a fresh server starts with, as id -> source."
  (array-map
   "marsh"
   ";; marsh: crowded and wet. Viruses meet hosts often and last longer out
;; here, and the food comes in small numbers, so hosts that add a lot to
;; what they take do well.
(def about \"Crowded and wet: viruses spread easily and last; food comes in small numbers.\")

(def params {:contact 0.12 :virus-ttl 45 :nutrients 300 :bloom 1.4 :graze 0.03
             :paralogs 0.5 :word-drift 0.3
             :max-age 240 :min-hosts 16 :spawn-rate 2 :knockout 0.5 :faction-cap 40
             :production 6 :defection 0.02})

;; Like every planet, it makes 6 robots a minute for its own side
;; (:production), on top of the 16 it keeps; a robot born here to an
;; invader has a 2% chance per antenna of joining the marsh (:defection).
;;
;; The food grows in a Lenia bloom (gensymbiosis.life.bloom), a drifting
;; pattern of algae: each tick it makes 1.4 numbers of food per unit of
;; bloom (about 300 when it's full grown, so :nutrients goes unused), and
;; each number eaten takes 0.03 / 1.4 of a unit off it. Graze it harder
;; (0.05 or more) and robots strip it bare, starve and leave it to regrow.
;;
;; Its words breed: half the nights a learnt word is copied under a new
;; gensym, and each night a copy may have a byte changed (see
;; world/paralogs).

(defn food [tick]
  (range 0 12))
"

   "highlands"
   ";; highlands: cold and sparse. Food is scarce and its numbers drift with
;; four seasons of 50 seconds; viruses don't last long in the cold.
(def about \"Cold and sparse: little food, numbers that drift with the seasons, short-lived viruses.\")

(def params {:nutrients 120 :virus-ttl 16 :contact 0.05 :code 1 :reward-sum 2
             :fantasies 8 :max-age 240 :min-hosts 16 :spawn-rate 2 :knockout 0.5 :faction-cap 40
             :production 6 :defection 0.02})

;; :fantasies 8: at each nightfall the moon dreams up 8 robots (real
;; genomes with one of its words written in and extra mutations) and tries
;; them in a dream world beside its 8 best; the best fantasy walks out if
;; it did as well as the middle real one (world/dream-world).

;; :reward-sum 2 pays 2 energy a tick to a robot whose firmware leaves
;; food + clock in m0, as Avida pays for logic tasks: on a cold moon with
;; little food, a robot that can do sums can live on them. Nobody here
;; does it yet; write one in the Lab and release it.

;; :code 1 is the ochre genetic code (dna/codes): the moon's ribosomes read
;; coat bytes 144-147 as receptors. Robots and viruses born here are
;; written for it; a virus that comes through a wormhole in the standard
;; code arrives with no coat, unless it already uses bytes 148-151.

;; The moon's ribosomes read one macro their own way: here `reproduce`
;; (byte 240) only divides when there are fewer than 20 robots about.
;; Migrants from elsewhere carry the same byte and get the local meaning.
(def macros
  {0 {:name 'reproduce
      :doc \"a gene whose program divides once energy reaches the operand, unless it's crowded\"
      ;; start (ld crowd) (cmpi 20) (bge 5) (ld energy) (cmpi _) (blt 2) (ldi 1) (st divide) stop
      :bytes [4 160 6 200 20 212 5 160 0 200 :_ 208 2 168 1 176 10 12]}})

(defn food [tick]
  (let [season (quot (mod tick 400) 100)]
    (range (* 4 season) (+ 16 (* 4 season)))))
"

   "dunes"
   ";; dunes: hot and bright. Food is plentiful and comes in big numbers, but
;; everything here changes fast: viruses mutate twice as much, and a robot
;; that got over one is only safe from it for a short while.
(def about \"Hot and bright: plenty of food in big numbers; fast-changing viruses and short immunity.\")

(def params {:nutrients 320 :virus-mutation 1.0 :immunity-ticks 25 :contact 0.06
             :max-age 200 :min-hosts 16 :spawn-rate 2 :knockout 0.5 :faction-cap 40
             :production 6 :defection 0.02})

(defn food [tick]
  (range 8 28))
"

   "canyon"
   ";; canyon: red rock in steps. Food is middling and comes in middling
;; numbers; viruses linger in the shade but don't pass between hosts easily.
;; (Canyon is a placeholder name.)
(def about \"Red rock in steps: middling food; viruses that linger but spread slowly.\")

(def params {:nutrients 220 :virus-ttl 30 :contact 0.05
             :max-age 240 :min-hosts 16 :spawn-rate 2 :knockout 0.5 :faction-cap 40
             :production 6 :defection 0.02})

(defn food [tick]
  (range 4 20))
"))

(def starter-links
  "Each planet starts with its one gate, to the station; sides build any
  others (gensymbiosis.battle/build-gate)."
  [[home "marsh" 0.2] ["marsh" home 0.2]
   [home "highlands" 0.15] ["highlands" home 0.15]
   [home "dunes" 0.15] ["dunes" home 0.15]
   [home "canyon" 0.15] ["canyon" home 0.15]])

;; ---------------------------------------------------------------------------
;; Evaluating an environment's namespace

(defn ns-name-for [id] (symbol (str "gensymbiosis.env." id)))

(defn read-forms [source]
  (let [r (LineNumberingPushbackReader. (StringReader. source))]
    (binding [*read-eval* false]
      (loop [forms []]
        (let [f (read {:eof ::eof} r)]
          (if (= ::eof f) forms (recur (conj forms f))))))))

(defn with-timeout [ms f]
  (let [fut (future (f))]
    (try
      (.get ^java.util.concurrent.Future fut ms TimeUnit/MILLISECONDS)
      (catch TimeoutException _
        (future-cancel fut)
        (throw (ex-info (str "took longer than " ms " ms") {})))
      (catch java.util.concurrent.ExecutionException e
        (throw (or (.getCause e) e))))))

(defn- message [^Throwable t]
  (let [c (or (.getCause t) t)]
    (str (.getSimpleName (class c)) ": " (or (ex-message c) (ex-message t) "no message"))))

(defn- evaluate!
  "Evaluate `source` as the namespace for environment `id`, replacing what
  was there. -> {:about :params :food}, or throws."
  [id source]
  (let [sym (ns-name-for id)]
    (remove-ns sym)
    (let [n (create-ns sym)]
      (with-timeout define-timeout-ms
        (fn []
          (binding [*ns* n]
            (refer 'clojure.core)
            (alias 'genes 'gensymbiosis.life.genes)
            (alias 'dna 'gensymbiosis.life.dna)
            (doseq [f (read-forms source)] (eval f)))))
      (let [get-var (fn [s] (some-> (ns-resolve n s) var-get))]
        {:about  (get-var 'about)
         :params (get-var 'params)
         :food   (get-var 'food)
         :macros (get-var 'macros)}))))

(defn- check
  "Why the evaluated namespace won't do, or nil."
  [{:keys [about params food macros]}]
  (cond
    (and (some? macros) (not (and (map? macros) (= (count macros) (count (world/clean-macros macros 16))))))
    "macros should map slots 0-15 to {:name 'a-name :bytes [...]}, each with up to 24 bytes (0-255) or :_ holes"
    (and (some? about) (not (string? about))) "about should be a string"
    (and (some? params) (not (map? params))) "params should be a map, like {:contact 0.1}"
    (seq (remove (fn [[k v]] (and (world/param-keys k) (number? v) (not (neg? v)))) params))
    (str "unknown params or values that aren't non-negative numbers: "
         (pr-str (into {} (remove (fn [[k v]] (and (world/param-keys k) (number? v) (not (neg? v)))) params)))
         "; the params are " (pr-str (sort world/param-keys)))

    (and (some? food) (not (fn? food))) "food should be a function of the tick"
    (and food (nil? (try (with-timeout food-timeout-ms #(world/food-palette {:food food :tick 0}))
                         (catch Throwable _ nil))))
    (str "food should return some whole numbers for tick 0, within " food-timeout-ms " ms")))

;; ---------------------------------------------------------------------------
;; The environments

(defn create
  "Environments, starting with `home`, the world `w` (already wired to the
  pages)."
  [w]
  {:state (atom {:envs  {home {:id home :world w :source home-source
                               :about (second (re-find #"\(def about \"([^\"]*)\"" home-source))
                               :params {}}}
                 :links {}
                 :moved {}
                 :canvas home})
   :stop  (atom nil)
   :lock  (Object.)
   ;; (attach! world on?) wires a world to the canvas pages, or unwires it.
   :attach (atom nil)
   ;; (on-view view) gets a view of every environment now and then.
   :on-view (atom nil)
   ;; (on-round) is called about once a second, before the view.
   :on-round (atom nil)})

(defn ids [es] (keys (:envs @(:state es))))

(defn world-of
  "The world of environment `id`, or nil."
  [es id]
  (get-in @(:state es) [:envs (or id home) :world]))

(declare view)

(defn canvas
  "The id of the environment the canvas pages show."
  [es]
  (:canvas @(:state es)))

(defn on-canvas!
  "Wire worlds to the canvas pages with `attach!`, (attach! world on?), and
  wire the current canvas environment's world now."
  [es attach!]
  (reset! (:attach es) attach!)
  (when-let [w (world-of es (canvas es))] (attach! w true))
  es)

(defn set-canvas!
  "Show environment `id` on the canvas pages: its census. Returns
  {:canvas id}, or {:error ...}."
  [es id]
  (locking (:lock es)
    (let [old (canvas es)
          w   (world-of es id)]
      (cond
        (nil? w) {:error (str "no environment " (pr-str id) "; there are " (str/join ", " (sort (ids es))))}
        (= id old) {:canvas id}
        :else
        (do (when-let [f @(:attach es)]
              (some-> (world-of es old) (f false))
              (f w true))
            (swap! (:state es) assoc :canvas id)
            (when-let [f @(:on-view es)]
              (try (f (view es))
                   (catch Throwable t (log/warn t "couldn't send the environments to the pages"))))
            {:canvas id})))))

(def id-stride
  "Every world hands out ids in steps of this, each from its own
  starting point, so no two worlds ever give out the same id and a robot
  keeps its id wherever it goes (see `separate-ids!`)."
  max-environments)

(defn separate-ids!
  "Give every world its own share of the ids: all of them count on from
  past the highest id any world has given out, in steps of `id-stride`,
  each from its own offset (home first). Worlds that once moved their
  counters along with each other's newcomers' ids, and so gave out the
  same ids, part ways here."
  [es]
  (let [ws   (->> (:envs @(:state es))
                  (sort-by (fn [[id _]] [(not= id home) id]))
                  (map (comp :world val)))
        top  (reduce max 1 (map #(:next (world/state %) 1) ws))
        base (* id-stride (quot (+ top id-stride -1) id-stride))]
    (doseq [[i w] (map-indexed vector ws)]
      (swap! (:state w) assoc :next (+ base i) :id-stride id-stride))))

(defn- apply-definition! [w {:keys [params food macros]}]
  (swap! (:state w)
         (fn [s]
           (let [s' (cond-> (assoc s :params (merge world/default-params params)
                                   :macros (merge dna/default-macros (world/clean-macros macros 16)))
                      food       (assoc :food food)
                      (nil? food) (dissoc :food))]
             (cond
               (not= (get-in s [:params :code] 0) (get-in s' [:params :code] 0))
               (world/recode-world s' (get-in s [:params :code] 0))
               (not= (:macros s) (:macros s'))
               (-> s'
                   (update :hosts update-vals #(world/read-organism s' %))
                   (update :viruses update-vals #(world/read-organism s' %)))
               :else s')))))

(defn define!
  "Create environment `id`, or rewrite it, from `source` (the text of its
  namespace's forms). A new one starts with the seed organisms. Returns
  the environment's description, or {:error ...}; on an error the
  environment, if it existed, keeps its old definition."
  [es id source]
  (locking (:lock es)
    (let [id  (some-> id str str/trim)
          old (get-in @(:state es) [:envs id])]
      (cond
        (not (and id (re-matches id-pattern id)))
        {:error "an environment's id is a lowercase word: letters, digits and dashes, up to 24"}

        (not (string? source)) {:error "source must be text"}
        (> (count source) max-source-chars) {:error (str "source is longer than " max-source-chars " characters")}

        (and (nil? old) (>= (count (ids es)) max-environments))
        {:error (str "there are already " max-environments " environments; remove one first")}

        :else
        (let [r (try (let [d (evaluate! id source)]
                       (if-let [why (check d)] {:error why} d))
                     (catch Throwable t {:error (message t)}))]
          (if (:error r)
            (do (when old
                  (try (evaluate! id (:source old))
                       (catch Throwable t (log/warn t "couldn't put back environment" id))))
                r)
            (let [w (or (:world old)
                        (doto (world/create)
                          ;; Each environment hands out its own ids, so
                          ;; migrants never meet their namesakes: past
                          ;; everyone's for now, and separate-ids! gives it
                          ;; its own share below.
                          (as-> w (swap! (:state w) assoc
                                         :params (merge world/default-params (:params r))
                                         :next (reduce max 1 (for [[_ {w :world}] (:envs @(:state es))]
                                                               (:next (world/state w) 1)))
                                         :faction id))
                          (world/reset-world!)))]
              (apply-definition! w r)
              ;; Robots born here are of this place's faction.
              (swap! (:state w) assoc :faction id)
              (swap! (:state es) assoc-in [:envs id]
                     {:id id :world w :source source :about (:about r) :params (or (:params r) {})})
              (when (nil? old) (separate-ids! es))
              (when (and (nil? old) @(:stop es))
                (world/start! w))
              {:id id :about (:about r) :params (or (:params r) {}) :food (some? (:food r))
               :census (world/census w) :created (nil? old)})))))))

(defn link!
  "Set the rate (0 to 1, chance per half second that one organism moves)
  from environment `from` to `to`. 0 removes the link. Returns the links,
  or {:error ...}."
  [es from to rate]
  (let [{:keys [envs]} @(:state es)]
    (cond
      (not (and (contains? envs from) (contains? envs to)))
      {:error (str "both ends must be environments; there are " (pr-str (sort (keys envs))))}
      (= from to) {:error "a link goes from one environment to another"}
      (not (and (number? rate) (<= 0 rate 1))) {:error "rate is a number from 0 to 1"}
      :else
      (:links (swap! (:state es) (fn [s] (if (zero? rate)
                                           (update s :links dissoc [from to])
                                           (assoc-in s [:links [from to]] (double rate)))))))))

(defn remove!
  "Take environment `id` away, with its organisms and links. Not home.
  Returns true if it was there, or {:error ...}."
  [es id]
  (locking (:lock es)
    (cond
      (= id home) {:error "home can't be removed; it's where the server's world started"}
      :else
      (if-let [{w :world} (get-in @(:state es) [:envs id])]
        (do (when (= id (canvas es)) (set-canvas! es home))
            (world/stop! w)
            (swap! (:state es) (fn [s] (-> s
                                           (update :envs dissoc id)
                                           (update :links #(into {} (remove (fn [[[f t] _]] (or (= f id) (= t id)))) %))
                                           (update :moved #(into {} (remove (fn [[[f t] _]] (or (= f id) (= t id)))) %)))))
            (remove-ns (ns-name-for id))
            true)
        false))))

(defn links
  "The links as data, with how many organisms each has carried."
  [es]
  (let [{:keys [links moved]} @(:state es)]
    (vec (for [[[from to] rate] (sort-by key links)]
           {:from from :to to :rate rate :moved (get moved [from to] 0)}))))

(defn describe
  "Every environment, home first: what it's like, its overrides, its census
  and its links out."
  ([es] (describe es false))
  ([es source?]
   (let [{:keys [envs]} @(:state es)
         ls (links es)]
     (vec (for [id (cons home (sort (remove #{home} (keys envs))))
                :let [{:keys [about params source] w :world} (get envs id)]]
            (cond-> {:id id :about about :params params
                     :food (some? (:food (world/state w)))
                     :census (world/census w)
                     :links (filterv #(= id (:from %)) ls)}
              source? (assoc :source source :namespace (str (ns-name-for id)))))))))

(defn describe-one [es id]
  (some #(when (= id (:id %)) %) (describe es true)))

(defn sides-of
  "Each side's robots in world state `s`: faction -> {:n how many :energy
  what they could spend on building}."
  [s]
  (into (sorted-map)
        (for [[f hs] (group-by :faction (vals (:hosts s))) :when f]
          [f {:n (count hs) :energy (Math/round (battle/energy-of s f))}])))

(defn gates-of
  "The gate ends in world state `s`: [id side to charge health open], with
  charge and health 0-100 (charge nil at a far end)."
  [s]
  (vec (for [b (sort-by :id (vals (:builds s))) :when (= :gate (:kind b))]
         [(:id b) (:faction b) (:to b)
          (when-let [p (:power b)] (Math/round (* 100.0 (/ p (:full battle/gate-power)))))
          (Math/round (* 100.0 (/ (max 0.0 (:hp b 0)) (:hp (battle/build-kinds :gate)))))
          (battle/end-open? s (:to b) (:faction b))])))

(defn galaxy-sample
  "The galaxy now, for the Galaxy screen's charts: each world's robots by
  side, each side's energy across all worlds, each side's battery and
  each world's share infected."
  [es]
  (let [ss (for [[id {w :world}] (:envs @(:state es))] [id (world/state w)])]
    {:worlds   (into (sorted-map) (for [[id s] ss] [id (into (sorted-map) (map (fn [[f v]] [f (:n v)])) (sides-of s))]))
     :energy   (reduce (fn [m [_ s]] (merge-with + m (into {} (map (fn [[f v]] [f (:energy v)])) (sides-of s))))
                       (sorted-map) ss)
     ;; Each side's battery, kept on its own world (gensymbiosis.battle/spin).
     :battery  (into (sorted-map) (for [[id s] ss :when (not (sides/station? id))]
                                    [id (Math/round (double (battle/battery s id)))]))
     :infected (into (sorted-map) (for [[id s] ss
                                        :let [hs (vals (:hosts s))]]
                                    [id (if (seq hs) (/ (Math/round (* 1000.0 (/ (count (filter #(= :I (:state %)) hs)) (count hs)))) 1000.0) 0.0)]))}))

(defn sample-galaxy!
  "Keep a sample of the galaxy (see `galaxy-sample`): the last `galaxy-points`."
  [es]
  (let [g (galaxy-sample es)]
    (swap! (:state es) update :galaxy (fn [h] (vec (take-last galaxy-points (conj (or h []) g)))))))

(defn view
  "Every environment as the canvas pages draw them: what it's like, its
  census now and lately ([S I R viruses] per tick), how many strains are
  going round and the commonest few, and the links with what they've
  carried. Plain data, small enough to send every second."
  [es]
  {:canvas (canvas es)
   :links  (links es)
   ;; Who holds the Command Deck, and who's trying to take it, with how
   ;; long they've been at it of how long it takes, and today's seconds held
   ;; by each side (gensymbiosis.contest).
   :deck   (some-> (world-of es home) world/state :deck
                   (select-keys [:holder :claim :progress :held :day])
                   (assoc :take-s (get-in contest/config [:deck :take-s])))
   ;; The galaxy over the last while, a sample every ten seconds, oldest
   ;; first (see `sample-galaxy!`).
   ;; How much a side's store holds (gensymbiosis.contest :store).
   :store  {:cap (battle/store-cap)}
   :galaxy {:every-s (/ (* galaxy-every migrate-ms) 1000) :points (:galaxy @(:state es) [])}
   :envs   (vec (for [{:keys [id about params food census]} (describe es)
                      :let [s  (world/state (world-of es id))
                            st (world/strains s 3)]]
                  {:id id :about about :params params :food food :census census
                   :sides (sides-of s)
                   :battery (Math/round (double (battle/battery s id)))
                   :gates (gates-of s)
                   :code (get-in dna/codes [(get-in s [:params :code] 0) :name] "standard")
                   :code-doc (get-in dna/codes [(get-in s [:params :code] 0) :doc])
                   :bloom (some-> (:field s) bloom/picture)
                   :rewards (into (sorted-map) (for [t (keys world/tasks)
                                                     :let [r (get-in s [:params (keyword (str "reward-" (name t)))] 0)]
                                                     :when (pos? r)]
                                                 [t r]))
                   :bored (mapv #(update % :signature dna/hex) (take 3 (world/boredom s)))
                   :running (world/running? (world-of es id))
                   :night (world/night? s)
                   :words (mapv (comp str :name) (vals (world/words s)))
                   :dream (some-> (last (remove #(or (:copied %) (:drifted %) (:fantasies %)) (:dreams s)))
                                  (select-keys [:learnt :night :gain :uses :forgot])
                                  (update :learnt #(some-> % str)) (update :forgot #(some-> % str)))
                   ;; Words copied and copies drifting (see world/paralogs).
                   :paralogs (->> (:dreams s) (filter #(or (:copied %) (:drifted %))) (take-last 2)
                                  (mapv #(select-keys % [:night :copied :as :moved :drifted :at :from :to])))
                   ;; The last night in the dream world (see world/dream-world).
                   :fantasy (some-> (last (filter :fantasies (:dreams s)))
                                    (select-keys [:night :fantasies :best :bar :walked-out]))
                   :history (mapv (juxt :S :I :R :viruses) (take-last view-points (:history s)))
                   ;; Receptors and coats over a longer stretch (see world/types-every),
                   ;; for the Red Queen chart.
                   :types (mapv (fn [c] (mapv #(mapv (fn [k] (get (% c) k 0)) (concat (range 16) [:none]))
                                              [:receptors :coats]))
                                (:types s))
                   :strains (:distinct st)
                   :top     (mapv #(-> % (select-keys [:share :free :infecting :parasite])
                                       (assoc :genome (dna/hex (:genome %))
                                              :proteins (pr-str (binding [dna/*code* (world/code s)]
                                                                  (dna/proteins (:genome %))))))
                                  (:strains st))}))})

(defn on-view!
  "Call (f view) every second or so while migration runs."
  [es f]
  (reset! (:on-view es) f)
  es)

(defn on-round!
  "Call (f) every second or so while migration runs, just before the view
  goes out (gensymbiosis.surveillance does its rounds here)."
  [es f]
  (reset! (:on-round es) f)
  es)

;; ---------------------------------------------------------------------------
;; Migration

(defn- move-along!
  "Organism `x` (public) from world `from` into `to`; back home if `to` is
  full, or if it's a robot whose side's gate end there is shut. A robot a
  player's agent drove keeps its `pilot` either way, and hears which.
  -> [from to id] if it got there."
  ([envs from to x] (move-along! envs from to x nil))
  ([envs from to x pilot]
   (let [src  (get-in envs [from :world])
         dst  (get-in envs [to :world])
         shut (and dst (= :host (:kind x)) (string? (:faction x))
                   (not (battle/end-open? (world/state dst) from (:faction x))))
         r    (when (and dst (not shut)) (world/arrive! dst (str "from " from) [(assoc x :entry from)]))]
     (if (seq (:arrived r))
       (do (when pilot (world/board! dst (:id x) pilot :arrived {:world to :from from}))
           [from to (:id x)])
       ;; Refused (the place is full, or gone): it goes back.
       (do (when src
             (world/arrive! src (str "back from " to) [(assoc x :entry to)])
             (when pilot
               (world/board! src (:id x) pilot :turned-back
                             {:world to :why (cond shut (str "your side's end of the gate on " to " is shut")
                                                   (seq (:refused r)) (first (:refused r))
                                                   :else (str to " didn't take it"))})))
           nil)))))

(defn migrate-once!
  "Roll each link once. A link that comes up sends a free virus along it
  now, a third of the time, or else picks a robot to walk to its gate
  (gensymbiosis.battle/send-to-gate); robots that have reached a gate
  since last time go through. A world that isn't running has no battle,
  so its robots are sent through straight away. Returns the moves made,
  as [from to id]."
  [es]
  ;; Gates shot down or run out of power since last time take their links
  ;; with them (gensymbiosis.battle/lose-gate).
  (doseq [[_ {w :world}] (:envs @(:state es))
          :let [[old] (swap-vals! (:state w) dissoc :gates-lost)]
          [owner to] (:gates-lost old)]
    (link! es owner to 0))
  (let [{:keys [envs links]} @(:state es)
        rolled (vec
                (for [[[from to] rate] links
                      :let [src (get-in envs [from :world])
                            dst (get-in envs [to :world])]
                      :when (and src dst (< (rand) rate))
                      :let [virus? (< (rand) 0.35)
                            o      (volatile! nil)
                            _      (swap! (:state src)
                                          (fn [s]
                                            (cond
                                              virus?
                                              (let [[s' x] (world/emigrate s :viruses-only true)] (vreset! o x) s')
                                              (world/running? src) (battle/send-to-gate s to)
                                              :else
                                              (let [[s' x] (world/emigrate s)] (vreset! o x) s'))))]
                      :when @o
                      :let [m (move-along! envs from to (world/public @o))]
                      :when m]
                  m))
        walked (vec
                (for [[from {w :world}] envs
                      h (world/take-departures! w)
                      :let [to (:exit h)
                            m  (move-along! envs from to (cond-> (world/public (world/plain-spoken (world/state w) h))
                                                           (:raid h) (assoc :raid true))
                                            ;; Its pilot goes through with it.
                                            (:pilot h))]
                      :when m]
                  m))]
    ;; Each world knows where its gates go (to draw them, and for robots
    ;; to walk to).
    ;; A link from a world is its side's gate out; a link into it is the
    ;; far end of the other side's gate. The station has no side, so a
    ;; link with it, either way, is the planet's gate.
    (doseq [[id {w :world}] envs
            :let [both? (fn [f t] (or (= f home) (= t home)))
                  s    (world/state w)
                  ;; A gate lost since the links were read stays lost.
                  lost (:gates-lost s)
                  out (into (sorted-set) (for [[[f t] r] links :when (pos? r)
                                               :when (or (= f id) (and (= t id) (both? f t)))
                                               :when (not (contains? lost [f t]))]
                                           (if (= f id) t f)))
                  in  (into (sorted-set) (for [[[f t] r] links :when (pos? r)
                                               :when (or (= t id) (and (= f id) (both? f t)))
                                               :when (not (contains? lost [f t]))]
                                           (if (= t id) f t)))
                  gs  (into out in)]
            :when (not= [gs out in] [(:gates s) (:gates-out s) (:gates-in s)])]
      (swap! (:state w) assoc :gates gs :gates-out out :gates-in in))
    ;; Every world hears who holds the station's Command Deck
    ;; (gensymbiosis.contest): its robots resist viruses.
    (let [holder (get-in (some-> (get-in envs [home :world]) world/state) [:deck :holder])]
      (doseq [[id {w :world}] envs
              :when (and (not= id home) (not= holder (:deck-holder (world/state w))))]
        (swap! (:state w) assoc :deck-holder holder)))
    (doseq [[from to] (concat rolled walked)]
      (swap! (:state es) update-in [:moved [from to]] (fnil inc 0)))
    (into rolled walked)))

(defn start!
  "Start every world but home's (the system starts home), and migration."
  [es]
  (let [ch (a/chan)]
    (reset! (:stop es) ch)
    (doseq [[id {w :world}] (:envs @(:state es)) :when (not= id home)]
      (when-not (world/running? w) (world/start! w)))
    (a/thread
      (loop [i 0]
        (let [[_ port] (a/alts!! [ch (a/timeout migrate-ms)])]
          (when-not (= port ch)
            (try (migrate-once! es)
                 (catch Throwable t (log/warn t "migration between environments failed")))
            (when (zero? (mod i galaxy-every))
              (try (sample-galaxy! es)
                   (catch Throwable t (log/warn t "couldn't sample the galaxy"))))
            (when (zero? (mod i vitals-every))
              (try (vitals/log! (for [[id {w :world}] (:envs @(:state es)) :when w] [id w]))
                   (catch Throwable t (log/warn t "couldn't write the vitals"))))
            (when (zero? (mod i view-every))
              (when-let [f @(:on-round es)]
                (try (f)
                     (catch Throwable t (log/warn t "the once-a-second round failed"))))
              (when-let [f @(:on-view es)]
                (try (f (view es))
                     (catch Throwable t (log/warn t "couldn't send the environments to the pages")))))
            (recur (inc i))))))
    es))

(defn stop!
  "Stop migration and every world but home's."
  [es]
  (some-> @(:stop es) a/close!)
  (reset! (:stop es) nil)
  (doseq [[id {w :world}] (:envs @(:state es)) :when (not= id home)]
    (world/stop! w)))

(defn install-starters!
  "Add the starter environments and their links (see `starters`)."
  [es]
  (doseq [[id source] starters]
    (let [r (define! es id source)]
      (when (:error r) (log/warn "starter environment" id "didn't load:" (:error r)))))
  (doseq [[from to rate] starter-links]
    (link! es from to rate))
  es)

(defn reset-environments!
  "Back to home and the starters, fresh, with the starter links. Home's own
  world isn't touched (reset-life! does that), but its definition goes back
  to the default."
  [es]
  (set-canvas! es home)
  (doseq [id (remove #{home} (ids es))] (remove! es id))
  (define! es home home-source)
  (swap! (:state es) assoc :links {} :moved {})
  (install-starters! es)
  (describe es))

;; ---------------------------------------------------------------------------
;; Saving

(defn saveable
  "What's worth saving: every definition, the links, and the worlds of all
  but home (which is saved on its own)."
  [es]
  (let [{:keys [envs links canvas watch]} @(:state es)]
    {:canvas canvas
     ;; Surveillance's settings (see gensymbiosis.surveillance/restore!).
     :watch  (some-> watch
                     (select-keys [:scheme :fog :budget :closed :controller :patch :awareness :algedonic :audit :coordination :ration])
                     (update :controller dissoc :error :last-skipped))
     :defs   (vec (for [[id {:keys [source]}] envs] {:id id :source source}))
     :links  (vec (for [[[f t] r] links] [f t r]))
     :worlds (into {} (for [[id {w :world}] envs :when (not= id home)]
                        [id (world/saveable (world/state w))]))}))

(defn restore!
  "Put back environments saved earlier. Returns the ids that didn't load.
  Home's world is saved and restored on its own, so its numbers (which may
  have been changed since its definition was applied) are kept."
  [es {:keys [defs links worlds] :as saved}]
  (let [home-params (:params (world/state (world-of es home)))
        failed (vec (for [{:keys [id source]} defs
                          :let [r (define! es id source)]
                          :when (:error r)]
                      (do (log/warn "saved environment" id "didn't load:" (:error r)) id)))]
    (swap! (:state (world-of es home)) assoc :params home-params)
    (doseq [[id saved] worlds]
      (when-let [w (world-of es id)]
        (world/restore! w saved)))
    (separate-ids! es)
    (swap! (:state es) assoc :links {})
    (doseq [[f t r] links] (link! es f t r))
    (when-let [c (:canvas saved)]
      (when (world-of es c) (set-canvas! es c)))
    (swap! (:state es) assoc :restored? true :watch-saved (:watch saved))
    failed))

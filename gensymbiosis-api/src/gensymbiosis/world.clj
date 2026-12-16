(ns gensymbiosis.world
  "A small world of hosts and (computer) viruses that lives on the server
  and keeps going whether or not anyone has a page open. A software
  artificial-life simulation: everything here is data in memory.

  Each organism carries a genome, a vector of genes (see
  gensymbiosis.life.genes). One scheduler ticks the whole world; there is
  no thread per organism. Every tick:

  - Hosts feed. The environment puts out a fixed number of numbers, and
    each host in turn takes a batch of them (while they last) and runs
    them through its genome. Numbers that come out in the food band are
    energy. Living costs energy, and so does every gene and every step of
    expression, so genomes are under pressure to be short and to the
    point.
  - A host whose genome emits :divide, with enough energy, divides: the
    child gets a mutated copy of its genome, sometimes crossed with
    another host's (sex), and half its energy.
  - Free viruses drift. Now and then one meets a host. A susceptible host
    (S) is infected (I): the virus splices its genes into the host's
    genome, at a random place, and is gone. From then on the host
    expresses the viral genes along with its own, and every :virion they
    emit makes a new virus: a copy of the viral genes, sometimes mutated,
    sometimes with a neighbouring host gene picked up on the way out.
    Making virions costs the host energy.
  - Infected hosts recover now and then: the viral genes are cut out (if
    they can still be found; if mutation has changed them, they stay, part
    of the host now), and the host is immune (R) for a while, then
    susceptible again but remembering the virus, so it stays immune to
    viruses enough like it.
  - Hosts die of hunger or old age, viruses of age.
  - The world keeps itself going: when hosts get scarce, new ones are
    spawned, and when no virus has been around for a while, a new one
    spills over, built from a host's genes.
  - Every so often, if a page is open, an organism leaves through a
    portal and comes out on the canvas. Organisms that fall into a portal
    on a page come back here (see `arrive!`).

  Every organism remembers its parent, so lineages (a phylogeny) can be
  traced. The numbers that shape all this are `params`, which can be
  changed while it runs."
  (:require [clojure.core.async :as a]
            [clojure.tools.logging :as log]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.life.schema :as schema]))

;; ---------------------------------------------------------------------------
;; Parameters and seeds

(def default-params
  {:tick-ms        500   ; how often the world ticks
   :nutrients      240   ; numbers the environment puts out each tick
   :batch          8     ; how many each host takes
   :food-low       10    ; numbers in [food-low, food-high) are food,
   :food-high      20    ; (at most one per number taken)
   :food-value     0.5   ; energy per number of food
   :metabolism     0.8   ; energy a host burns each tick
   :gene-cost      0.05  ; ... and per gene
   :step-cost      0.002 ; ... and per step of expression
   :budget         256   ; steps of expression a host gets each tick
   :divide-at      20    ; energy a host needs to divide
   :max-energy     40    ; energy a host can store
   :mate           0.2   ; chance a division crosses in another host's genes
   :mutation       0.6   ; changes per copied genome, on average
   :max-age        600   ; ticks
   :virion-cost    1.0   ; energy per virion
   :max-virions    1     ; virions a host can make per tick
   :virus-ttl      30    ; ticks a free virus lasts
   :contact        0.05  ; chance per tick a free virus meets a host
   :recovery       0.04  ; chance per tick an infected host recovers
   :immunity-ticks 60    ; how long a recovered host is immune to everything
   :memory         4     ; viruses a host remembers
   :cross-immunity 0.5   ; how alike (0-1) a virus must be to one remembered to be stopped
   :pickup         0.1   ; chance a virion takes a host gene with it
   :virus-mutation 0.3   ; changes per virion genome, on average
   :max-hosts      200
   :max-viruses    300
   :min-hosts      8     ; fewer and new hosts are spawned
   :spillover      40    ; ticks with no virus before a new one appears
   :migrate-every  16})  ; ticks between organisms leaving for an open page

(def param-keys (set (keys default-params)))

(def seed-hosts
  '[[(map (+ 5)) (tag (> 12) :divide)]
    [(filter (> 3)) (map (+ 6)) (tag even? :divide)]
    [(map (mod 15)) (map (+ 2)) (tag (> 8) :divide)]])

(def seed-viruses
  '[[(tag odd? :virion)]
    [(map inc) (tag (> 10) :virion)]])

(def history-size 240)
(def lineage-size 4000)
(def dead-size 500)
(def max-virus-genes 8)

;; ---------------------------------------------------------------------------
;; Organisms

(defn- id-number [id] (some-> (re-matches #"[hv](\d+)" (str id)) second parse-long))

(defn- next-id [s kind]
  [(str (if (= kind :host) "h" "v") (:next s)) (update s :next inc)])

(defn- drift-hue [hue] (mod (+ (or hue (rand-int 360)) (- (rand 16) 8)) 360.0))

(defn- remember-birth [s {:keys [id parent kind hue]}]
  (let [s (assoc-in s [:lineage id] {:parent parent :kind kind :born (:tick s) :hue hue})]
    (if (> (count (:lineage s)) (+ lineage-size 200))
      (update s :lineage #(into {} (take-last lineage-size (sort-by (comp id-number key) %))))
      s)))

(defn- add-organism [s {:keys [kind] :as o}]
  (let [[id s] (if (:id o) [(:id o) s] (next-id s kind))
        o      (assoc o :id id)
        s      (cond-> s
                 (and (id-number id) (>= (id-number id) (:next s))) (assoc :next (inc (id-number id))))]
    (-> s
        (assoc-in [(if (= kind :host) :hosts :viruses) id] o)
        (remember-birth o))))

(defn new-host [genome & {:keys [parent hue energy]}]
  {:kind :host :genome (vec genome) :parent parent :hue (or hue (rand-int 360))
   :energy (or energy 12.0) :age 0 :state :S :memory []})

(defn new-virus [genome & {:keys [parent hue ttl host]}]
  {:kind :virus :genome (vec genome) :parent parent :hue (or hue (rand-int 360))
   :ttl ttl :host host :age 0})

(defn public
  "An organism as it's shown and sent: plain data."
  [o]
  (cond-> (into {} (remove (comp nil? val)) (select-keys o [:id :kind :genome :parent :hue :state :age :host]))
    (:energy o)    (assoc :energy (/ (Math/round (* 10.0 (:energy o))) 10.0))
    (:infection o) (assoc :infection (select-keys (:infection o) [:virus :genes :since]))
    (seq (:memory o)) (assoc :memory (:memory o))))

;; ---------------------------------------------------------------------------
;; A tick

(defn- immune? [p host vgenome]
  (or (= :R (:state host))
      (some #(>= (genes/similarity % vgenome) (:cross-immunity p)) (:memory host))))

(defn- feed
  "One host takes a batch of numbers and runs them through its genome.
  -> [host' {:virions n :divide? bool}]"
  [p host batch]
  (let [{:keys [out steps]} (genes/express (:genome host) batch {:budget (:budget p)})
        food    (min (count batch)
                     (count (filter #(and (number? %) (<= (:food-low p) %) (< % (:food-high p))) out)))
        virions (if (:infection host) (min (:max-virions p) (count (filter #{:virion} out))) 0)
        food    (* food (:food-value p))
        cost    (+ (:metabolism p) (* (:gene-cost p) (count (:genome host))) (* (:step-cost p) steps)
                   (* virions (:virion-cost p)))]
    [(-> host
         (update :energy #(min (:max-energy p) (+ % food (- cost))))
         (update :age inc))
     {:virions virions :divide? (boolean (some #{:divide} out))}]))

(defn- make-virion [p host]
  (let [{:keys [virus genes]} (:infection host)
        g (genes/pick-up (:genome host) genes (:pickup p))
        g (if (< (rand) (:virus-mutation p)) (genes/mutate g 1) g)]
    (new-virus (vec (take max-virus-genes g)) :parent virus :host (:id host)
               :hue (drift-hue (:virus-hue (:infection host))) :ttl (:virus-ttl p))))

(defn- divide [p s host]
  (let [mate  (when (< (rand) (:mate p))
                (some-> (vals (:hosts s)) seq rand-nth :genome))
        g     (cond-> (:genome host) mate (genes/crossover mate))
        g     (genes/mutate g (:mutation p))
        half  (/ (:energy host) 2.0)
        inf   (:infection host)
        child (cond-> (new-host g :parent (:id host) :hue (drift-hue (:hue host)) :energy half)
                ;; The virus goes with the genes, if they made it across.
                (and inf (genes/find-segment g (:genes inf)))
                (assoc :state :I :infection (assoc inf :since (:tick s))))]
    [(assoc host :energy half) child]))

(defn- recover [p tick host]
  (let [{:keys [genes]} (:infection host)]
    (-> host
        (update :genome genes/excise genes)
        (dissoc :infection)
        (assoc :state :R :r-until (+ tick (:immunity-ticks p)))
        (update :memory #(vec (take-last (:memory p) (conj (vec %) genes)))))))

(def max-palette 256)

(defn food-palette
  "The numbers the environment puts out this tick, if its `:food` function
  (fn [tick] -> numbers) gives any: whole numbers within plus or minus limit, at
  most `max-palette` of them. nil means the default, 0 to 19 evenly. A
  food function that throws or returns nonsense counts as nil."
  [{:keys [food tick]}]
  (when food
    (try
      (let [v (into [] (comp (filter integer?) (map #(max (- genes/limit) (min genes/limit (long %)))) (take max-palette))
                    (let [x (food tick)] (if (sequential? x) x (seq x))))]
        (when (seq v) v))
      (catch Throwable _ nil))))

(defn- step-hosts
  "Feed every host, then births, virions, recoveries and deaths."
  [{:keys [params tick] :as s}]
  (let [p      params
        palette (food-palette s)
        pick   (if palette #(nth palette (rand-int (count palette))) #(rand-int 20))
        order  (shuffle (vec (vals (:hosts s))))
        pool   (volatile! (:nutrients p))
        events (volatile! [])
        hosts  (reduce
                (fn [acc host]
                  (let [n     (min (:batch p) @pool)
                        _     (vswap! pool - n)
                        batch (vec (repeatedly n pick))
                        [host {:keys [virions divide?]}] (feed p host batch)]
                    (vswap! events conj [(:id host) virions divide?])
                    (assoc acc (:id host) host)))
                {}
                order)
        s      (assoc s :hosts hosts)]
    (reduce
     (fn [s [id virions divide?]]
       (let [host (get-in s [:hosts id])]
         (cond
           (or (<= (:energy host) 0) (> (:age host) (:max-age p)))
           (update s :hosts dissoc id)

           :else
           (let [room-v (- (:max-viruses p) (count (:viruses s)))
                 s (reduce add-organism s (repeatedly (max 0 (min virions room-v)) #(make-virion p host)))
                 host (cond
                        (and (= :I (:state host)) (< (rand) (:recovery p))) (recover p tick host)
                        (and (= :R (:state host)) (>= tick (:r-until host 0))) (assoc host :state :S)
                        :else host)
                 s (assoc-in s [:hosts id] host)]
             (if (and divide? (>= (:energy host) (:divide-at p)) (< (count (:hosts s)) (:max-hosts p)))
               (let [[host child] (divide p s host)]
                 (-> s (assoc-in [:hosts id] host) (add-organism child)))
               s)))))
     s
     @events)))

(defn- infect [s virus host]
  (let [at (rand-int (inc (count (:genome host))))]
    (assoc-in s [:hosts (:id host)]
              (-> host
                  (update :genome genes/splice (:genome virus) at)
                  (assoc :state :I
                         :infection {:virus (:id virus) :genes (:genome virus)
                                     :since (:tick s) :virus-hue (:hue virus)})))))

(defn- step-viruses [{:keys [params] :as s}]
  (let [p params]
    (reduce
     (fn [s {:keys [id] :as v}]
       (let [v (-> v (update :ttl dec) (update :age inc))]
         (cond
           (<= (:ttl v) 0) (update s :viruses dissoc id)

           (and (seq (:hosts s)) (< (rand) (:contact p)))
           (let [host (rand-nth (vec (vals (:hosts s))))]
             (cond
               (= :I (:state host)) (assoc-in s [:viruses id] v)
               (immune? p host (:genome v)) (update s :viruses dissoc id)
               :else (-> s (update :viruses dissoc id) (infect v host))))

           :else (assoc-in s [:viruses id] v))))
     s
     (vals (:viruses s)))))

(defn- spawn [{:keys [params hosts viruses] :as s}]
  (let [p     params
        short (- (:min-hosts p) (count hosts))
        s     (reduce add-organism s
                      (for [_ (range (max 0 short))]
                        (new-host (genes/mutate (rand-nth seed-hosts) 1))))
        quiet (if (or (seq viruses) (some :infection (vals (:hosts s)))) 0 (inc (:quiet s 0)))]
    (if (>= quiet (:spillover p))
      ;; Spillover: a few genes from some host, and a way to make virions.
      (let [donor (some-> (vals (:hosts s)) seq rand-nth :genome)
            g     (if donor
                    (conj (vec (take (inc (rand-int 2)) (shuffle donor)))
                          (list 'tag (genes/random-pred) :virion))
                    (rand-nth seed-viruses))]
        (-> s (assoc :quiet 0) (add-organism (new-virus g :ttl (:virus-ttl p)))))
      (assoc s :quiet quiet))))

(defn census-of [{:keys [tick hosts viruses]}]
  (let [hs (vals hosts)
        by (frequencies (map :state hs))
        n  (count hs)
        avg (fn [f] (if (zero? n) 0 (/ (Math/round (* 10.0 (/ (reduce + (map f hs)) n))) 10.0)))]
    {:tick tick :hosts n :S (by :S 0) :I (by :I 0) :R (by :R 0) :viruses (count viruses)
     :genes (avg (comp count :genome)) :energy (avg :energy)}))

(defn- bury
  "Remember `o`, which left the world at this tick, for `cause` (a short
  phrase), so it can still be looked up and its line traced. Keeps the
  most recent `dead-size`."
  [s o cause & {:as more}]
  (let [s (assoc-in s [:dead (:id o)] (merge (public o) {:died (:tick s) :cause cause} more))]
    (if (> (count (:dead s)) (+ dead-size 50))
      (update s :dead #(into {} (take-last dead-size (sort-by (comp :died val) %))))
      s)))

(defn- record-deaths
  "Bury everyone in `before` who isn't in `after`, with why they went."
  [before after]
  (let [p        (:params before)
        infected (into {} (keep (fn [h] (when-let [v (get-in h [:infection :virus])] [v (:id h)])))
                       (vals (:hosts after)))
        after    (reduce (fn [s [id h]]
                           (if (get-in s [:hosts id])
                             s
                             (bury s h (if (> (inc (:age h 0)) (:max-age p)) "old age" "starved"))))
                         after
                         (:hosts before))]
    (reduce (fn [s [id v]]
              (cond
                (get-in s [:viruses id]) s
                (infected id) (bury s v "infected a host" :infected (infected id))
                (<= (dec (or (:ttl v) 1)) 0) (bury s v "expired")
                :else (bury s v "stopped by an immune host")))
            after
            (:viruses before))))

(defn step
  "The world one tick on. Pure apart from randomness."
  [s]
  (let [s' (-> s (update :tick inc) step-hosts step-viruses spawn)
        s' (record-deaths (assoc s :tick (:tick s')) s')]
    (update s' :history #(vec (take-last history-size (conj % (census-of s')))))))

(defn emigrate
  "Take one organism out of the world, to leave through a portal.
  -> [s organism], or [s nil] when there's no one."
  [s]
  (let [pick (cond
               (and (seq (:viruses s)) (< (rand) 0.35)) [:viruses (rand-nth (vec (keys (:viruses s))))]
               (> (count (:hosts s)) (:min-hosts (:params s))) [:hosts (rand-nth (vec (keys (:hosts s))))])]
    (if-let [[k id] pick]
      (let [o (get-in s [k id])]
        [(-> s (update k dissoc id) (bury o "left through a portal")) o])
      [s nil])))

(defn seeded
  "A fresh world: a few hosts from each seed genome, and a few viruses.
  Ids count up from `next` (default 1)."
  ([] (seeded default-params))
  ([params] (seeded params 1))
  ([params next]
   (let [s {:tick 0 :next next :hosts {} :viruses {} :history [] :lineage {} :dead {} :quiet 0 :params params}
         s (reduce add-organism s (for [g seed-hosts _ (range 8)] (new-host (genes/mutate g 0.5))))]
     (reduce add-organism s (for [g seed-viruses _ (range 3)] (new-virus g :ttl (:virus-ttl params)))))))

;; ---------------------------------------------------------------------------
;; Running it

(defn create
  "A world. `on-tick` is called after every tick with the new state (on the
  scheduler's thread); `on-emigrate` with each organism that leaves."
  []
  {:state       (atom (seeded))
   :stop        (atom nil)
   :on-tick     (atom nil)
   :on-emigrate (atom nil)
   :can-migrate (atom (constantly false))})

(defn state [w] @(:state w))

(defn census [w] (census-of (state w)))

(defn tick!
  "Advance the world one tick, now. Returns the census."
  [{:keys [state on-tick on-emigrate can-migrate]}]
  (let [s   (swap! state step)
        out (when (and (zero? (mod (:tick s) (get-in s [:params :migrate-every])))
                       (@can-migrate))
              (let [o (volatile! nil)]
                (swap! state (fn [s] (let [[s' x] (emigrate s)] (vreset! o x) s')))
                @o))]
    (when-let [f @on-tick] (f @state))
    (when (and out @on-emigrate) (@on-emigrate out))
    (census-of @state)))

(defn start!
  "Tick the world on its own thread until stop!."
  [{:keys [state stop] :as w}]
  (let [ch (a/chan)]
    (reset! stop ch)
    (a/thread
      (loop []
        (let [[_ port] (a/alts!! [ch (a/timeout (get-in @state [:params :tick-ms] 500))])]
          (when-not (= port ch)
            (try (tick! w)
                 (catch Throwable t (log/warn t "the world's tick failed")))
            (recur)))))
    w))

(defn stop! [{:keys [stop]}]
  (some-> @stop a/close!)
  (reset! stop nil))

(defn running? [w] (some? @(:stop w)))

(def max-wait-ticks 240)

(defn wait-ticks!
  "Let `n` ticks pass and return {:from census :to census :history [...]}
  for them. A running world is waited on (up to `timeout-ms`); one that
  isn't running is ticked here, so tests and scripts get the same."
  ([w n] (wait-ticks! w n 60000))
  ([w n timeout-ms]
   (let [n     (max 1 (min max-wait-ticks n))
         from  (census w)
         goal  (+ (:tick from) n)
         until (+ (System/currentTimeMillis) timeout-ms)]
     (if (running? w)
       (loop []
         (when (and (< (:tick (state w)) goal) (< (System/currentTimeMillis) until))
           (Thread/sleep 25)
           (recur)))
       (dotimes [_ n] (tick! w)))
     (let [s (state w)]
       {:from    from
        :to      (census-of s)
        :history (filterv #(> (:tick %) (:tick from)) (:history s))}))))

(defn on-tick! [w f] (reset! (:on-tick w) f))
(defn on-emigrate! [w f] (reset! (:on-emigrate w) f))
(defn can-migrate! [w f] (reset! (:can-migrate w) f))

;; ---------------------------------------------------------------------------
;; Looking, and changing things

(defn organisms
  "The organisms now, public, filtered by :kind (:host or :virus) and
  :state (:S :I :R), at most `n` of them, picked at random."
  [w & {kind :kind st :state n :n :or {n 20}}]
  (let [s   (state w)
        all (concat (when (not= kind :virus) (vals (:hosts s)))
                    (when (not= kind :host) (vals (:viruses s))))
        all (cond->> all st (filter #(= st (:state %))))]
    (mapv public (take n (shuffle (vec all))))))

(defn organism
  "One organism by id (public), with its line of ancestors as far as the
  world remembers them, or nil. One that died or left recently comes back
  with :alive false, :died (the tick) and :cause."
  [w id]
  (let [s (state w)
        o (or (some-> (or (get-in s [:hosts id]) (get-in s [:viruses id])) public (assoc :alive true))
              (some-> (get-in s [:dead id]) (assoc :alive false)))]
    (when o
      (assoc o
             :ancestors (loop [p (:parent o) acc []]
                          (if (and p (< (count acc) 50))
                            (if-let [e (get-in s [:lineage p])]
                              (recur (:parent e) (conj acc (assoc e :id p)))
                              (conj acc {:id p}))
                            acc))))))

(defn params [w] (:params (state w)))

(defn set-params!
  "Change some of the parameters (known keys, numbers only). Returns the
  parameters, or {:error ...}."
  [w changes]
  (let [bad (remove (fn [[k v]] (and (param-keys k) (number? v) (not (neg? v)))) changes)]
    (if (seq bad)
      {:error (str "unknown parameters or values that aren't non-negative numbers: " (pr-str (into {} bad))
                   "; the parameters are " (pr-str (sort param-keys)))}
      (:params (swap! (:state w) update :params merge changes)))))

(defn reset-world!
  "Start the world over from the seeds, keeping the parameters (and the
  environment's food)."
  [w]
  (swap! (:state w) (fn [s] (merge (seeded (:params s) (:next s)) (select-keys s [:food]))))
  (census w))

(defn- read-genome [g]
  (let [g (if (string? g)
            (try (binding [*read-eval* false] (read-string g)) (catch Exception _ ::bad))
            g)]
    (if (sequential? g) (vec g) g)))

(defn release!
  "Put a new organism into the world: a :host or a :virus with `genome`
  (a vector of genes, or EDN text of one). Returns it (public), or
  {:error ...} if the genome isn't viable."
  [w kind genome & {:keys [hue]}]
  (let [g (read-genome genome)]
    (cond
      (not (#{:host :virus} kind)) {:error "kind is :host or :virus"}
      (not (schema/genome? g)) {:error (or (some schema/explain-gene (when (sequential? g) g))
                                           (str "a genome is a vector of 1 to " genes/max-genes " genes"))}
      :else
      (let [o  (if (= kind :host)
                 (new-host g :hue hue)
                 (new-virus g :hue hue :ttl (get-in (state w) [:params :virus-ttl])))
            id (volatile! nil)]
        (swap! (:state w) (fn [s] (let [[i s] (next-id s kind)]
                                    (vreset! id i)
                                    (add-organism s (assoc o :id i)))))
        (organism w @id)))))

(defn cull!
  "Take an organism out of the world. Returns true if it was there."
  [w id]
  (let [[old] (swap-vals! (:state w)
                          (fn [s]
                            (if-let [o (or (get-in s [:hosts id]) (get-in s [:viruses id]))]
                              (-> s (update :hosts dissoc id) (update :viruses dissoc id) (bury o "culled"))
                              s)))]
    (boolean (or (get-in old [:hosts id]) (get-in old [:viruses id])))))

(defn strains
  "The virus genomes going round, most common first: for each, how many
  free viruses carry it and how many hosts it's infecting now, at most
  `n` of them, plus how many distinct genomes there are in all."
  [s n]
  (let [free  (frequencies (map :genome (vals (:viruses s))))
        inf   (frequencies (keep #(some-> % :infection :genes vec) (vals (:hosts s))))
        total (+ (reduce + (vals free)) (reduce + (vals inf)))
        rows  (->> (into (set (keys free)) (keys inf))
                   (map (fn [g] {:genome g :free (free g 0) :infecting (inf g 0)}))
                   (sort-by (fn [{:keys [free infecting]}] (- (+ free infecting)))))]
    {:distinct (count rows)
     :viruses  (reduce + (vals free))
     :infected (reduce + (vals inf))
     :strains  (mapv (fn [{:keys [free infecting] :as r}]
                       (assoc r :share (if (zero? total) 0.0
                                           (/ (Math/round (* 1000.0 (/ (+ free infecting) total))) 1000.0))))
                     (take n rows))}))

(defn vaccinate!
  "Give a share (0-1) of the hosts a memory of `genome` (a virus's genome,
  or a virus's id), as if they'd had it. Returns how many."
  [w genome-or-id share]
  (let [s (state w)
        g (if (string? genome-or-id)
            (or (get-in s [:viruses genome-or-id :genome]) (read-genome genome-or-id))
            (vec genome-or-id))
        n (volatile! 0)]
    (if-not (schema/genome? g)
      {:error "give a virus's id, or a viable genome"}
      (do (swap! (:state w)
                 (fn [s]
                   (update s :hosts
                           (fn [hs]
                             (into {} (for [[id h] hs]
                                        [id (if (< (rand) share)
                                              (do (vswap! n inc)
                                                  (update h :memory #(vec (take-last (get-in s [:params :memory])
                                                                                     (conj (vec %) g)))))
                                              h)]))))))
          @n))))

(defn arrive!
  "Organisms that fell into portal `portal-id` on a page come into the
  world. Each must be a viable organism (gensymbiosis.life.schema); one
  already here (same id) is not added twice. Returns
  {:arrived [ids] :refused [reasons]}."
  [w portal-id organisms]
  (let [res (volatile! {:arrived [] :refused []})]
    (swap! (:state w)
           (fn [s]
             (vreset! res {:arrived [] :refused []})
             (reduce
              (fn [s o]
                (let [why (schema/explain o)
                      {:keys [id kind]} o
                      k (if (= kind :host) :hosts :viruses)
                      p (:params s)]
                  (cond
                    why (do (vswap! res update :refused conj why) s)
                    (or (get-in s [:hosts id]) (get-in s [:viruses id])) s
                    (>= (count (get s k)) (if (= kind :host) (:max-hosts p) (:max-viruses p)))
                    (do (vswap! res update :refused conj "the world is full") s)
                    :else
                    (let [g   (vec (:genome o))
                          inf (when-let [i (:infection o)]
                                (when (and (= kind :host) (genes/find-segment g (:genes i)))
                                  (assoc i :since (:tick s))))
                          o   (if (= kind :host)
                                (cond-> (new-host g :parent (:parent o) :hue (:hue o)
                                                  :energy (max 4.0 (min (:divide-at p) (double (or (:energy o) 12)))))
                                  inf (assoc :state :I :infection inf))
                                (new-virus g :parent (:parent o) :hue (:hue o) :ttl (:virus-ttl p)))]
                      (vswap! res update :arrived conj id)
                      (add-organism s (assoc o :id id :via portal-id))))))
              s
              (take 32 organisms))))
    @res))

(defn restore!
  "Put back a world saved earlier."
  [w saved]
  (when (and (map? saved) (map? (:hosts saved)) (map? (:viruses saved)))
    (swap! (:state w)
           (fn [s]
             (merge (seeded) saved
                    {:params (merge default-params (select-keys (:params saved) param-keys))}
                    (select-keys s [:food]))))
    true))

(defn saveable
  "What's worth saving: the organisms, the counters and the parameters,
  and the lineage of everyone alive."
  [s]
  (let [alive (concat (vals (:hosts s)) (vals (:viruses s)))
        keep  (loop [todo (keep :parent alive) seen #{}]
                (if-let [[p & more] (seq todo)]
                  (if (or (seen p) (> (count seen) lineage-size))
                    (recur more seen)
                    (recur (cond-> more (get-in s [:lineage p :parent]) (conj (get-in s [:lineage p :parent])))
                           (conj seen p)))
                  seen))]
    (-> (select-keys s [:tick :next :hosts :viruses :params :quiet])
        (assoc :lineage (select-keys (:lineage s) (into keep (map :id alive)))))))

;; ---------------------------------------------------------------------------
;; Phylogeny

(defn phylogeny
  "A tree of up to `n` living organisms of `kind` (:host or :virus),
  picked at random, joined through their remembered ancestors, in Newick:
  tips and ancestors are named by id, branch lengths are in ticks, and
  ancestors with a single line of descent are folded into the branch.
  Lines whose ancestors the world has forgotten start at the root."
  [s kind n]
  (let [alive  (vals (get s (if (= kind :host) :hosts :viruses)))
        tips   (map :id (take n (shuffle (vec alive))))
        tip?   (set tips)
        born   (fn [id] (get-in s [:lineage id :born] 0))
        parent (fn [id] (let [p (get-in s [:lineage id :parent])]
                          (when (get-in s [:lineage p]) p)))
        kids   (reduce (fn [m tip]
                         (loop [id tip m m]
                           (if-let [p (parent id)]
                             (let [known? (contains? m p)
                                   m      (update m p (fnil conj (sorted-set)) id)]
                               (if known? m (recur p m)))
                             (update m ::root (fnil conj (sorted-set)) id))))
                       {}
                       tips)
        render (fn render [id from]
                 (let [ks (get kids id)]
                   (if (and (= 1 (count ks)) (not (tip? id)))
                     (render (first ks) from)
                     (str (when (seq ks)
                            (str "(" (apply str (interpose "," (map #(render % (born id)) ks))) ")"))
                          id ":" (- (born id) from)))))
        roots  (get kids ::root)]
    (cond
      (empty? roots) ";"
      (= 1 (count roots)) (str (render (first roots) (born (first roots))) ";")
      :else (str "(" (apply str (interpose "," (map #(render % (born %)) roots))) ");"))))

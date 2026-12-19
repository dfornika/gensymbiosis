(ns gensymbiosis.world
  "A small world of robots (the hosts) and computer viruses that lives on
  the server and keeps going whether or not anyone has a page open. A
  software artificial-life simulation: everything here is data in memory.

  Each organism carries a genome of bytes (gensymbiosis.life.dna). At birth
  the ribosome reads it into proteins: enzymes that digest food (the gene
  vocabulary of gensymbiosis.life.genes), structural proteins (body parts,
  receptors, viral coats, antivirus signatures, copying fidelity,
  integrase) and programs for the robot's CPU (gensymbiosis.life.cpu). One
  scheduler ticks the whole world; there is no thread per organism. Every
  tick:

  - Each host's programs run on its CPU. Sensors: its energy, the food it
    got last tick, its age, whether it's infected, how many viruses are
    about, the clock, the crowd, a random byte. Motors: how many numbers
    to eat, move (get to the food first, for some energy), divide, shed
    a virion, rest (eat nothing and burn half as much).
  - Hosts feed, movers first. The environment puts out a fixed number of
    numbers, and each host takes a batch (as many as it asked for, while
    they last) and runs them through its enzymes. Numbers that come out
    in the food band are energy, more with receptors. Living costs
    energy, and so does every protein, every byte of genome and every
    step of expression or of the CPU, so genomes are under pressure to be
    short and to the point.
  - A host that asks to divide (by its program or a :divide from its
    enzymes), with enough energy, divides: the child gets a mutated copy
    of its genome, sometimes recombined with another host's where they
    match (sex), and half its energy.
  - Free viruses drift. Now and then one meets a host. A virus gets in
    only if its coat fits one of the host's receptors (the same site, or
    one bit off; a virus with no coat gets into hosts with no receptors). A host carrying a signature
    found in the virus's bytes, or remembering a virus enough like it, or
    recovered (R), stops it. Otherwise the host is infected (I): the virus
    writes its bytes into the host's genome, between two genes, and the
    host is read again. From then on the viral genes make viral proteins
    in the host, and each :virion their enzymes emit, or each shed from
    their programs, makes a new virus: a copy of the viral bytes,
    sometimes mutated, sometimes with a neighbouring host gene picked up
    on the way out. Making virions costs the host energy.
  - Infected hosts recover now and then: the viral bytes are cut out
    (unless the virus has integrase, or mutation has changed them: then
    they stay, part of the host now), and the host is immune (R) for a
    while, then susceptible again but remembering the virus.
  - Hosts die of hunger or old age, viruses of age.
  - The world keeps itself going: when hosts get scarce, new ones are
    spawned from the starter genomes, and when no host has been infected
    for a while, a new virus spills over, built from a host's gene.
  - Every so often, if a page is open, an organism leaves through a
    portal and comes out on the canvas. Organisms that fall into a portal
    on a page come back here (see `arrive!`).

  Every organism remembers its parent, so lineages (a phylogeny) can be
  traced. The numbers that shape all this are `params`, which can be
  changed while it runs. The macro table the ribosome uses is the world's
  own (:macros), so it can grow."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [clojure.core.async :as a]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.contest :as contest]
            [clojure.tools.logging :as log]
            [gensymbiosis.life.bloom :as bloom]
            [gensymbiosis.life.cpu :as cpu]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.dream :as dream]
            [gensymbiosis.life.genes :as genes]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.life.names :as names]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]
            [gensymbiosis.life.schema :as schema]
            [clojure.string :as str]))

;; ---------------------------------------------------------------------------
;; Parameters and seeds

(def default-params
  {:tick-ms        500   ; how often the world ticks
   :nutrients      240   ; numbers the environment puts out each tick
   :batch          8     ; how many a host takes unless its program asks otherwise
   :max-eat        16    ; the most a host can ask for
   :food-low       10    ; numbers in [food-low, food-high) are food,
   :food-high      20    ; (at most one per number taken)
   :food-value     0.75  ; energy per number of food
   :receptor-bonus 0.15  ; more food per receptor (up to two of them)
   :metabolism     0.5   ; energy a host burns each tick
   :infected-cost  0.3   ; ... and more while a virus is in it (unless it tolerates it)
   :gene-cost      0.05  ; ... and per protein
   :byte-cost      0.004 ; ... and per byte of genome
   :step-cost      0.002 ; ... and per step of expression
   :cpu-cost       0.002 ; ... and per step of its CPU
   :move-cost      0.3   ; ... and for moving
   :budget         256   ; steps of expression a host gets each tick
   :cpu-budget     64    ; steps of CPU a host gets each tick
   :divide-at      20    ; energy a host needs to divide
   :max-energy     40    ; energy a host can store
   :mate           0.2   ; chance a division recombines with another host's genome
   :mutation       0.8   ; changes per copied genome, on average
   :max-age        600   ; ticks
   :virion-cost    1.0   ; energy per virion
   :max-virions    1     ; virions a host can make per tick
   :virus-ttl      30    ; ticks a free virus lasts
   :contact        0.05  ; chance per tick a free virus meets a host
   :recovery       0.05  ; chance per tick an infected host recovers
   :reactivation   0.002 ; chance per tick a provirus wakes up by itself
   :immunity-ticks 60    ; how long a recovered host is immune to everything
   :memory         4     ; viruses a host remembers
   :cross-immunity 0.5   ; how alike (0-1) a virus must be to one remembered to be stopped
   :distancing     0     ; how far robots keep apart (0-1): contact is cut by this share
   :code           0     ; the genetic code (dna/codes): 0 standard, 1 ochre, 2 mirror
   :habituation    0     ; how fast antivirus signatures get bored of firing (0 never, as Pask's
                         ; Musicolour did): each stop makes that signature likelier to let the next by
   :boredom-decay  0.02  ; how much of its boredom a signature loses each tick it rests
   :bloom          0     ; food made each tick per unit of a Lenia bloom (gensymbiosis.life.bloom)
                         ; growing here; 0 is no bloom, and the food is :nutrients
   :graze          0.3   ; how much of the bloom each number eaten takes off, per unit of :bloom
   :reward-echo    0     ; energy a tick for a robot whose m0 holds this tick's random byte, as
                         ; Avida rewards logic tasks; 0 is no reward
   :reward-double  0     ; ... for m0 = twice the random byte (wrapping)
   :reward-sum     0     ; ... for m0 = food + clock (wrapping)
   :stress-at      0.5   ; share of the numbers a robot takes that must be food, below which it's
                         ; under stress (its essential variable out of bounds, as Ashby put it)
   :stress-mutation 0    ; how much more a stressed robot's children mutate: up to 1 + this times
                         ; as much, after a few dozen hungry ticks; 0 is no ultrastability
   :slicer         0     ; Tierra's slicer: a robot's CPU budget is :cpu-budget times (its genome
                         ; bytes / 32) to this power, so 1 gives CPU in proportion to size and 0
                         ; gives everyone the same; capped at 4 times :cpu-budget
   :cycle-theft    0     ; share of an infected robot's CPU budget its virus takes, for a virus as
                         ; long as dna/max-virus-bytes (a shorter one takes less): virulence as
                         ; cycle theft, free to evolve with the virus's length; 0 is none
   :fit-bits       1     ; bits a coat may differ from a receptor and still fit: 0 is a lock and
                         ; key (endless cycling, the Red Queen), 4 any coat fits any receptor
   :pickup         0.1   ; chance a virion takes a host gene with it
   :virus-mutation 0.5   ; changes per virion genome, on average
   :max-hosts      200
   :max-viruses    300
   :min-hosts      8     ; fewer and new hosts are spawned
   :spillover      40    ; ticks with no virus before a new one appears
   :day            192   ; ticks of day, then
   :night          64    ; ticks of night: a day is 256 ticks, so a robot's clock tells the hour
   :night-food     0.85  ; the share of nutrients that come out at night
   :fantasies      0     ; robots dreamt up each nightfall and tried in a dream world (see `dream-world`)
   :dream-ticks    60    ; how long the dream world runs
   :dream-sample   60    ; genomes looked over when a world dreams, at nightfall
   :dream-gain     12    ; bytes a new word must save, net, to be learnt
   :paralogs       0     ; chance each night that a learnt word is copied (see `paralogs`)
   :word-drift     0     ; chance each night that each copy changes a byte
   :move-ms        100   ; how often the robots move and fight (gensymbiosis.battle), while
                         ; the world runs on its own thread; 0 is never
   :knockout       0     ; chance a virus writes itself into a weapon gene (a dish or an arm),
                         ; breaking it until the host recovers, instead of between genes
   :spawn-rate     0     ; most new hosts spawned a tick when there are fewer than :min-hosts;
                         ; 0 is as many as it takes, at once
   :faction-cap    0     ; the most robots of one faction here that can divide; 0 is no limit
   :own-divide     1     ; 0 stops this world's own faction dividing here (the station, which
                         ; makes no robots of its own); 1 lets them
   :production     0     ; robots a minute this world makes for its own faction, one at a time,
                         ; on top of the :min-hosts floor, while it has fewer than :faction-cap
                         ; (or :max-hosts) of them; 0 is none
   :defection      0     ; chance a robot born on another faction's world takes that world's side
                         ; instead of its parent's, for each antenna its parent has (antennae
                         ; pick up the local broadcasts); 0 is never
   :rebels         0     ; how many rebels the world would like (a faction of their own, coming
                         ; in from the rebels' gate, with weak immune systems and poor food),
                         ; as far as their supplies go; 0 is none
   :rebel-supply   20    ; the most rebels their supplies can send in, saved up
   :rebel-refill   0.15})  ; supplies the rebels get back each tick (a rebel's worth)

(def param-keys (set (keys default-params)))

(def rebels "The rebels' faction (see `spawn-rebels`)." "rebels")

(defn rebel? [host] (= rebels (:faction host)))

(defn carrier?
  "Does `host` carry the rebel gene (contest :rebel-gene)? It sits in the
  genome unseen until stress, or rebels close by, wake it. Every rebel
  carries it."
  [host]
  (boolean (or (:rebel-gene host) (rebel? host))))

(defn- rebel-cfg [] (:rebel-gene contest/config))

(def seed-hosts (vec (vals modules/host-genomes)))
(def seed-viruses (vec (vals modules/virus-genomes)))

(def history-size 240)
(def types-every
  "Ticks between two points of the Red Queen record (see `:types`)."
  10)
(def types-size
  "How many points the Red Queen record keeps: types-every x this ticks."
  120)
(def lineage-size 4000)
(def dead-size
  "How many of the robots that died or left a world it remembers, and as
  many viruses: kept apart, so a busy epidemic's expiring viruses don't
  crowd out the robots."
  500)
(def max-pickup 16)

;; ---------------------------------------------------------------------------
;; Organisms

(defn- id-number [id] (some-> (re-matches #"[hv](\d+)" (str id)) second parse-long))

(defn- next-id
  "A new id for an organism of `kind` here, and `s` with the counter on.
  Ids go up by :id-stride (1 unless several worlds share out the numbers:
  see gensymbiosis.environments/separate-ids!)."
  [s kind]
  [(str (if (= kind :host) "h" "v") (:next s)) (update s :next + (:id-stride s 1))])

(defn- drift-hue [hue] (mod (+ (or hue (rand-int 360)) (- (rand 16) 8)) 360.0))

(defn- remember-birth [s {:keys [id parent kind hue name]}]
  (let [s (assoc-in s [:lineage id] (cond-> {:parent parent :kind kind :born (:tick s) :hue hue}
                                      name (assoc :name name)))]
    (if (> (count (:lineage s)) (+ lineage-size 200))
      ;; Oldest first, by id number, each worked out once (sort-by calls
      ;; its key on every comparison, and these are regexes).
      (update s :lineage #(into {} (map peek) (take-last lineage-size (sort-by first (map (fn [e] [(id-number (key e)) e]) %)))))
      s)))

(defn macros [s] (or (:macros s) dna/default-macros))

(defn code
  "The bytes this world's ribosomes read their own way (see dna/codes)."
  [s]
  (dna/reassignments (get-in s [:params :code])))

(defn- in-local-code
  "Bytes written in the standard code (a starter genome, say), rewritten
  for this world's code."
  [s g]
  (let [c (code s)] (if (empty? c) g (dna/recode (dna/recoding {} c) g))))

(defn- recode-macros [table ms]
  (some-> ms (update-vals #(update % :bytes (partial dna/recode table)))))

(defn organism-macros
  "The macros `o` is read with: the world's, then any its virus (or
  provirus) brought, then a virus's own."
  [s o]
  (merge (macros s) (get-in o [:provirus :macros]) (get-in o [:infection :macros]) (:macros o)))

(defn- timed? [p] (and (seq? p) (= 'timed (first p))))

(defn traits-with
  "What `proteins` add up to with the timed genes numbered in `on` working."
  [proteins on]
  (let [base  (dna/traits proteins)
        extra (keep-indexed (fn [i t] (when (contains? on i) t)) (:timed base))]
    (if (seq extra)
      (assoc (dna/traits (concat (remove timed? proteins) (mapcat :proteins extra))) :timed (:timed base))
      base)))

(defn read-organism
  "Read `o`'s genome with the ribosome: its proteins and what they add up to."
  [s o]
  (let [{:keys [proteins]} (binding [dna/*code* (code s)]
                             (dna/translate (:genome o) {:macros (organism-macros s o)}))
        ;; A new reading (a virus's macros, say) can change the timed genes:
        ;; keep only the switches that still name one.
        n  (count (filter timed? proteins))
        on (into #{} (filter #(< % n)) (when (set? (:expressing o)) (:expressing o)))]
    (cond-> (assoc o :proteins proteins :traits (traits-with proteins on))
      (contains? o :expressing) (assoc :expressing on))))

(defn express-timers
  "Switch `o`'s timed genes on or off for this tick (see dna/window)."
  [s o]
  (if-let [ts (seq (get-in o [:traits :timed]))]
    (let [on (into #{} (keep-indexed (fn [i {:keys [period jitter]}]
                                       (when (dna/window period jitter (:phase o 0) (:tick s)) i)))
                   ts)]
      (if (= on (or (:expressing o) #{}))
        o
        (assoc o :expressing on :traits (traits-with (:proteins o) on))))
    o))

(defn- viral-group?
  "Does a timed gene make virions (a virion tag, or a program that sheds)?"
  [{:keys [proteins]}]
  (boolean (some (fn [p] (and (seq? p)
                              (or (= :virion (last p))
                                  (and (= 'program (first p)) (some #(= '(st shed) %) (rest p))))))
                 proteins)))

(defn- waking? [host]
  (let [ts (get-in host [:traits :timed])]
    (some #(some-> (get ts %) viral-group?) (:expressing host))))

(defn clean-macros
  "Macros from outside (a page, an environment's namespace): at most `n`
  (default 4), each a slot 0-15, a name and up to 24 bytes (or :_ holes)."
  ([ms] (clean-macros ms 4))
  ([ms n]
  (when (map? ms)
    (not-empty
     (into {} (comp (filter (fn [[k m]] (and (int? k) (<= 0 k 15) (map? m) (vector? (:bytes m))
                                             (<= (count (:bytes m)) 24)
                                             (every? #(or (= :_ %) (and (int? %) (<= 0 % 255))) (:bytes m)))))
                    (take n)
                    (map (fn [[k m]] [k {:name (symbol (str (or (:name m) (str "m" k)))) :doc (str (:doc m ""))
                                         :bytes (:bytes m)}])))
           ms)))))

(defn- add-organism [s {:keys [kind] :as o}]
  (let [[id s] (if (:id o) [(:id o) s] (next-id s kind))
        ;; A robot is named once, at birth (see life/names).
        o      (cond-> o (and (= kind :host) (not (names/name? (:name o)))) (assoc :name (names/robot-name (:genome o))))
        ;; A robot is of the faction of the world it's born in, unless it
        ;; has one already (from its parent, or from home if it came
        ;; through a gate): see gensymbiosis.battle.
        o      (cond-> o (and (= kind :host) (nil? (:faction o))) (assoc :faction (:faction s "home")))
        o      (cond->> (read-organism s (assoc o :id id))
                 ;; Newborns switch their timed genes on from birth, as a
                 ;; restored world would.
                 (= kind :host) (express-timers s))
        ;; An id of this world's own that's past the counter (a world
        ;; restored from its save) moves the counter on. A newcomer's id is
        ;; another world's, so it doesn't: two worlds that moved their
        ;; counters along with each other's newcomers would end up handing
        ;; out the same ids.
        n      (id-number id)
        k      (:id-stride s 1)
        s      (cond-> s
                 (and n (>= n (:next s)) (= (mod n k) (mod (:next s) k))) (assoc :next (+ n k)))]
    (-> s
        (assoc-in [(if (= kind :host) :hosts :viruses) id] o)
        (remember-birth o))))

(defn new-host [genome & {:keys [parent hue energy]}]
  {:kind :host :genome (vec genome) :parent parent :hue (or hue (rand-int 360))
   :energy (or energy 12.0) :age 0 :state :S :memory [] :ram {} :fed 0 :phase (rand-int 4096)})

(defn new-virus [genome & {:keys [parent hue ttl host macros]}]
  (cond-> {:kind :virus :genome (vec genome) :parent parent :hue (or hue (rand-int 360))
           :ttl ttl :host host :age 0}
    (seq macros) (assoc :macros macros)))

(defn public
  "An organism as it's shown and sent: plain data, the genome as bytes."
  [o]
  (cond-> (into {} (remove (comp nil? val)) (select-keys o [:id :name :kind :genome :parent :hue :state :age :host :faction :line :line-gen :rebel-gene]))
    (:energy o)    (assoc :energy (/ (Math/round (* 10.0 (:energy o))) 10.0))
    (:infection o) (assoc :infection (select-keys (:infection o) [:virus :genes :since :at :len]))
    (seq (:memory o)) (assoc :memory (:memory o))
    (seq (:patches o)) (assoc :patches (count (:patches o)))
    (:macros o)    (assoc :macros (:macros o))
    (:provirus o)  (assoc :provirus (select-keys (:provirus o) [:virus :genes]))
    (seq (:expressing o)) (assoc :expressing (count (:expressing o)))
    (seq (:solved o)) (assoc :solved (vec (sort (map name (:solved o)))))
    (:dreamt o)    (assoc :dreamt (:dreamt o))))

;; ---------------------------------------------------------------------------
;; A tick

(defn fits?
  "Does coat `c` fit receptor `r`? They're 4-bit sites; a fit is the same
  site or at most `bits` bits off (default 1)."
  ([c r] (fits? c r 1))
  ([c r bits]
   (<= (Long/bitCount (bit-xor (bit-and 15 (long c)) (bit-and 15 (long r)))) bits)))

(defn- binds?
  "Does the virus's coat fit one of the host's receptors? No coat fits a
  host with no receptors."
  [p host virus]
  (let [coats (get-in virus [:traits :coats]) receptors (get-in host [:traits :receptors])
        bits  (:fit-bits p 1)]
    (if (empty? coats)
      (empty? receptors)
      (boolean (some (fn [c] (some #(fits? c % bits) receptors)) coats)))))

(defn- tolerant?
  "Does `host` carry a leaky patch for the virus inside it? A leaky patch
  stops the crash (making virions costs it nothing) but not the copying."
  [p host]
  (when-let [vg (get-in host [:infection :genes])]
    (some #(>= (dna/similarity % vg) (:cross-immunity p)) (:patches host))))

(defn alertness
  "The chance a signature still fires when it has `boredom` (recent stops,
  fading) and the world habituates at `h`: 1 / (1 + h x boredom)."
  [h boredom]
  (/ 1.0 (+ 1.0 (* (double h) (double boredom)))))

(defn- guard
  "Does `host` keep out a virus with genome `vg`? Recovered hosts do, as
  do signatures it carries that the virus has a run of (unless the
  signature is too bored to fire) and viruses it remembers.
  -> [stopped? s], s with the signature's boredom raised when it fired."
  [s p host vg]
  (cond
    (= :R (:state host)) [true s]
    ;; Rebels have weak immune systems: no signatures, no memory.
    (rebel? host) [false s]
    :else
    (let [h   (:habituation p 0)
          sig (some #(when (dna/contains-run? vg %) %) (get-in host [:traits :signatures]))]
      (cond
        (and sig (or (zero? h) (< (rand) (alertness h (get-in s [:boredom sig] 0)))))
        [true (cond-> s (pos? h) (update-in [:boredom sig] (fnil inc 0)))]

        (some #(>= (dna/similarity % vg) (:cross-immunity p)) (:memory host)) [true s]
        :else [false s]))))

(defn- rest-signatures
  "Every signature's boredom fades by `d` a tick; the faint are forgotten."
  [m d]
  (not-empty (into {} (keep (fn [[k v]] (let [v (* v (- 1.0 d))] (when (> v 0.05) [k v])))) m)))

(defn boredom
  "The signatures this world's antivirus is bored of, most bored first:
  [{:signature [a b c] :boredom x :alert chance-it-fires}]."
  [s]
  (let [h (get-in s [:params :habituation] 0)]
    (->> (:boredom s)
         (sort-by (comp - val))
         (mapv (fn [[sig b]] {:signature sig :boredom (/ (Math/round (* 10.0 b)) 10.0)
                              :alert (/ (Math/round (* 100.0 (alertness h b))) 100.0)})))))

(defn- byte-of [x] (max 0 (min 255 (long (Math/round (double x))))))

(def tasks
  "Sums a robot's firmware can do, Avida-style: each, given the memory at
  the end of its tick, says whether m0 holds the answer. A world pays the
  energy in its :reward-<task> parameter, every tick, to robots that do it."
  {:echo   (fn [m] (= (get m 'm0 0) (get m 'random 0)))
   :double (fn [m] (= (get m 'm0 0) (bit-and 255 (* 2 (get m 'random 0)))))
   :sum    (fn [m] (= (get m 'm0 0) (bit-and 255 (+ (get m 'food 0) (get m 'clock 0)))))})

(defn solved
  "The tasks (see `tasks`) the memory `m` shows done."
  [m]
  (into #{} (keep (fn [[k f]] (when (f m) k))) tasks))

(defn- reward-of [p host]
  (reduce + 0 (for [t (:solved host)] (get p (keyword (str "reward-" (name t))) 0))))

(defn cpu-budget
  "The CPU steps a host gets each tick before any are stolen: :cpu-budget,
  scaled by its genome's size to the power :slicer (see default params)."
  [p host]
  (let [k (:slicer p 0)
        b (:cpu-budget p)]
    (if (zero? k)
      b
      (long (min (* 4 b) (Math/round (* b (Math/pow (/ (max 1 (count (:genome host))) 32.0) k))))))))

(defn theft
  "How many of an infected host's CPU steps its virus takes this tick:
  :cycle-theft of the budget for a virus of dna/max-virus-bytes, less for
  a shorter one. 0 for a healthy host, or when :cycle-theft is 0."
  [p host]
  (if-let [g (get-in host [:infection :genes])]
    (long (Math/round (* (:cpu-budget p) (min 1.0 (:cycle-theft p 0))
                         (/ (double (min (count g) dna/max-virus-bytes)) dna/max-virus-bytes))))
    0))

(defn- think
  "Run a host's programs, on what's left of its CPU after its virus takes
  its share (see `theft`). -> [host' motors cpu-steps]"
  [p s host]
  (let [programs (get-in host [:traits :programs])]
    (if (empty? programs)
      [(dissoc host :solved) {} 0]
      (let [mem (merge (:ram host)
                       {'energy (byte-of (:energy host)) 'food (byte-of (:fed host 0))
                        'age (byte-of (quot (:age host) 8)) 'infected (if (:infection host) 1 0)
                        'viruses (byte-of (count (:viruses s))) 'clock (bit-and (:tick s) 255)
                        'crowd (byte-of (count (:hosts s))) 'random (rand-int 256)
                        'eat (:batch p) 'move 0 'divide 0 'shed 0 'rest 0})
            {:keys [mem steps]} (cpu/run programs mem (max 0 (- (cpu-budget p host) (theft p host))))]
        [(assoc host :ram (select-keys mem cpu/ram) :solved (solved mem)) mem steps]))))

(def budget-costs
  "The lines of a robot's energy budget that it pays (the rest it earns)."
  [:base :genes :bytes :expression :cpu :moving :virions :sickness])

(def budget-smoothing
  "How much each tick counts towards a robot's shown budget: it's a moving
  average over the last several ticks."
  0.2)

(defn energy-budget
  "Robot `h`'s energy budget under world params `p`, as it's shown: what it
  earns and spends a tick (averaged over the last several ticks), the
  share of its upkeep it pays and why, its net, and so how long until it
  starves, can divide, or dies of old age. Nil before it has fed."
  [p h]
  (when-let [b (:budget h)]
    (let [r2     #(/ (Math/round (* 100.0 (double %))) 100.0)
          pays   (:pays b 1.0)
          earn   (+ (:food b 0) (:solving b 0))
          spend  (* pays (reduce + (map #(get b % 0) budget-costs)))
          net    (- earn spend)
          e      (double (:energy h 0))
          ageing (if (:pilot h) 0.5 1.0)]
      (cond-> {:per "tick (half a second)"
               :earns {:food (r2 (:food b 0)) :solving (r2 (:solving b 0))}
               :spends (into {} (map (fn [k] [k (r2 (get b k 0))])) budget-costs)
               :pays_share (r2 pays)
               :net (r2 net)
               :energy (r2 e) :max_energy (:max-energy p)
               :age (long (:age h 0)) :max_age (:max-age p)
               :old_age_in_ticks (long (/ (max 0 (- (:max-age p) (:age h 0))) ageing))}
        (< pays 1.0) (assoc :discount (cond (and (:pilot h) (= pays battle/pilot-thrift)) "driven by a player's agent"
                                            :else (str "factory calibration of its line (generation " (:line-gen h 0) ")")))
        (and (neg? net) (not (:pilot h))) (assoc :starves_in_ticks (long (/ e (- net))))
        (and (neg? net) (:pilot h)) (assoc :note (str "it can't starve while driven: its energy stops at " battle/pilot-floor))
        (and (pos? net) (< e (:divide-at p))) (assoc :can_divide_in_ticks (long (/ (- (:divide-at p) e) net)))))))

(defn- feed
  "One host takes a batch of numbers and runs them through its enzymes.
  -> [host' {:virions n :divide? bool}]"
  [p host batch {:keys [motors cpu-steps moved?]}]
  (let [rest?   (pos? (get motors 'rest 0))
        batch   (if rest? [] batch)
        {:keys [out steps]} (genes/express (get-in host [:traits :enzymes]) batch {:budget (:budget p)})
        food    (min (count batch)
                     (count (filter #(and (number? %) (<= (:food-low p) %) (< % (:food-high p))) out)))
        stolen  (theft p host)
        virions (if (:infection host)
                  (+ (min (:max-virions p) (+ (count (filter #{:virion} out)) (if (pos? (get motors 'shed 0)) 1 0)))
                     ;; Stolen cycles make virions too: one more, as often as
                     ;; the share of the CPU the virus takes.
                     (if (< (rand) (/ (double stolen) (max 1 (:cpu-budget p)))) 1 0))
                  0)
        bonus   (+ 1 (* (:receptor-bonus p) (min 2 (count (get-in host [:traits :receptors])))))
        ration  (if (rebel? host) 0.75 1.0) ; rebels live on poor rations
        ;; Every line of the robot's energy budget this tick, before any
        ;; discount (see `energy-budget`).
        lines   {:food       (* food (:food-value p) bonus ration)
                 :solving    (* (reward-of p host) ration)
                 :base       (* (:metabolism p) (if rest? 0.5 1))
                 :genes      (* (:gene-cost p) (count (:proteins host)))
                 :bytes      (* (:byte-cost p) (count (:genome host)))
                 :expression (* (:step-cost p) steps)
                 :cpu        (* (:cpu-cost p) (+ cpu-steps stolen))
                 :moving     (if moved? (:move-cost p) 0)
                 :virions    (if (tolerant? p host) 0 (* virions (:virion-cost p)))
                 :sickness   (if (and (:infection host) (not (tolerant? p host))) (:infected-cost p 0) 0)}
        gain    (+ (:food lines) (:solving lines))
        cost    (reduce + (map lines budget-costs))
        ;; A robot a player's agent drives runs lean and can't starve
        ;; (gensymbiosis.battle/pilot-thrift and pilot-floor).
        driven? (some? (:pilot host))
        ;; A robot of a line an agent founded keeps some of its designer's
        ;; calibration (gensymbiosis.battle/calibrated-upkeep).
        pays    (min (if driven? battle/pilot-thrift 1.0) (battle/calibrated-upkeep host))
        cost    (* cost pays)]
    [(-> host
         (update :energy #(cond-> (min (:max-energy p) (+ % gain (- cost)))
                            driven? (max battle/pilot-floor)))
         ;; Stress builds while energy is low and fades while it isn't.
         (as-> h (update h :stress #(if (< food (* (:stress-at p 0.5) (max 1 (count batch))))
                                      (+ 0.05 (* 0.95 (or % 0.0)))
                                      (* 0.95 (or % 0.0)))))
         (assoc :fed food)
         ;; The budget, smoothed over the last several ticks.
         (update :budget (fn [b] (if b (merge-with #(+ (* (- 1 budget-smoothing) %1) (* budget-smoothing %2)) b lines)
                                     lines)))
         (assoc-in [:budget :pays] pays)
         ;; A robot a player's agent drives ages at half speed (its
         ;; command plating, see gensymbiosis.battle).
         (update :age + (if (:pilot host) 0.5 1)))
     {:virions virions
      :divide? (boolean (or (some #{:divide} out) (pos? (get motors 'divide 0))))}]))

(defn- pick-up
  "A virus copied out of a host: its bytes, and sometimes the host gene
  next to them, as it was written in."
  [s host segment rate]
  (let [g (:genome host) seg (vec segment)]
    (if-let [i (when (< (rand) rate) (dna/find-segment g seg))]
      (let [j  (+ i (count seg))
            bs (dna/boundaries g (macros s))
            before (last (filter #(< % i) bs))
            after  (first (filter #(> % j) bs))
            pre  (when before (subvec g (max before (- i max-pickup)) i))
            post (when after (subvec g j (min after (+ j max-pickup))))]
        (vec (take dna/max-virus-bytes
                   (cond
                     (and (seq pre) (or (empty? post) (< (rand) 0.5))) (concat pre seg)
                     (seq post) (concat seg post)
                     :else seg))))
      seg)))

(defn- make-virion [p s host]
  (let [{:keys [virus genes] :as inf} (:infection host)
        g (pick-up s host genes (:pickup p))
        g (if (< (rand) (:virus-mutation p)) (dna/mutate g 1 dna/max-virus-bytes) g)]
    (cond-> (new-virus g :parent virus :host (:id host) :macros (:macros inf)
                       :hue (drift-hue (:virus-hue inf)) :ttl (:virus-ttl p))
      ;; The rebel gene goes along when the virus brought it, and sometimes
      ;; when it's copied out of a carrier, as other host genes are.
      (or (:rebel-gene inf) (and (carrier? host) (< (rand) (:pickup (rebel-cfg)))))
      (assoc :rebel-gene true))))

(defn- fidelity-factor
  "How much more (or less) a host's genome changes as it's copied."
  [host]
  (if-let [f (get-in host [:traits :fidelity])] (/ (- 8 f) 4.0) 1.0))

(defn stress-factor
  "How much more a host's genome changes as it's copied because it has
  been hungry: Ashby's ultrastability from the bottom up, where an
  essential variable out of bounds shakes the parameters (here, the
  genes) until things settle. 1 when :stress-mutation is 0."
  [p host]
  (+ 1.0 (* (:stress-mutation p 0) (min 1.0 (:stress host 0.0)))))

(defn- bank-surplus
  "`s` with some of `host`'s energy, which would have gone to its young,
  put into its side's store instead, when `s` is the side's own planet:
  at most the store's :rate a second (gensymbiosis.contest :store), and
  only what fits under its cap. Robots away from home keep theirs."
  [s host]
  (let [f    (:faction host)
        per  (* (get-in contest/config [:store :rate]) (/ (:tick-ms (:params s) 500) 1000.0))
        done (if (= (:tick s) (:banked-tick s)) (:banked s 0.0) 0.0)
        give (min (- per done) (* 0.5 (:energy host)))]
    (if (and (= f (:faction s "home")) (contest/contender? f) (pos? give))
      (let [[s took] (battle/bank s give)]
        (cond-> s
          (pos? took) (-> (update-in [:hosts (:id host) :energy] - took)
                          (assoc :banked-tick (:tick s) :banked (+ done took)))))
      s)))

(defn- divide [p s host]
  (let [mate  (when (< (rand) (:mate p))
                (some-> (vals (:hosts s)) seq rand-nth :genome))
        g     (cond-> (:genome host) mate (dna/crossover mate))
        g     (dna/mutate g (* (:mutation p) (fidelity-factor host) (stress-factor p host)))
        g     (if (empty? g) (:genome host) g)
        half  (/ (:energy host) 2.0)
        inf   (:infection host)
        pro   (:provirus host)
        own   (:faction s "home")
        ;; A robot takes its parent's side, unless it's born on another
        ;; side's world and its parent's antennae picked up the locals.
        side  (if (and (not= own (:faction host)) (not (rebel? host)) (pos? (:defection p 0))
                       (some #{:antenna} (get-in host [:traits :parts]))
                       (< (rand) (* (:defection p) (count (filter #{:antenna} (get-in host [:traits :parts]))))))
                own
                (:faction host))
        child (cond-> (assoc (new-host g :parent (:id host) :hue (drift-hue (:hue host)) :energy half)
                             :faction side)
                ;; A line a player's agent founded carries on in its young.
                (:line host) (assoc :line (:line host) :line-gen (inc (:line-gen host 0)))
                ;; The virus goes with the bytes, if they made it across.
                (and inf (dna/find-segment g (:genes inf)))
                (assoc :state :I :infection (assoc inf :since (:tick s)))
                ;; So does a sleeping one.
                (and pro (dna/find-segment g (:genes pro)))
                (assoc :provirus pro)
                ;; The rebel gene is handed down, and now and then
                ;; turns up anew.
                (or (carrier? host) (< (rand) (:arise (rebel-cfg))))
                (assoc :rebel-gene true))]
    [(battle/news (assoc host :energy half) :births (fnil inc 0)) child]))

(defn- recover
  "The host gets over its infection: the viral bytes are cut out, unless
  the virus brought integrase, in which case they stay as a sleeping
  provirus that can wake up later."
  [p s host]
  (let [{:keys [genes integrase?] :as inf} (:infection host)
        g (if integrase? (:genome host) (dna/excise (:genome host) genes))]
    (read-organism s
                   (-> host
                       (assoc :genome (if (empty? g) (:genome host) g))
                       (dissoc :infection)
                       (cond-> integrase? (assoc :provirus (select-keys inf [:virus :genes :virus-hue :macros :integrase? :rebel-gene])))
                       (assoc :state :R :r-until (+ (:tick s) (:immunity-ticks p)))
                       (update :memory #(vec (take-last (:memory p) (conj (vec %) genes))))))))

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

;; ---------------------------------------------------------------------------
;; Night and dreams

(defn night?
  "Is it night in the world? Each day is :day ticks of light, then :night."
  [{:keys [tick params]}]
  (let [{:keys [day night]} params]
    (and (pos? night) (>= (mod tick (+ day night)) day))))

(defn nightfall? [{:keys [tick params]}]
  (let [{:keys [day night]} params]
    (and (pos? night) (= (mod tick (+ day night)) day))))

(defn words
  "The macros the world has learnt in its dreams, by slot."
  [s]
  (into (sorted-map) (remove (comp dna/default-macros key)) (macros s)))

(defn- strip
  "`genome` without stray bytes for the empty macro `slot` (they expand to
  nothing, so they go without changing a thing)."
  [genome macros slot]
  (let [inss (dna/decode genome macros)]
    (if (= (vec genome) (into [] (mapcat :bytes) inss))
      (into [] (comp (remove #(and (= 'macro (:op %)) (= slot (:id %)))) (mapcat :bytes)) inss)
      (vec genome))))

(defn- free-slot
  "A macro slot nobody in the world is using: not the world's, and not one
  a virus (or a virus inside a robot) brings."
  [s]
  (let [taken (into (set (keys (macros s)))
                    (comp (mapcat (fn [o] [(:macros o) (get-in o [:infection :macros]) (get-in o [:provirus :macros])]))
                          (mapcat keys))
                    (concat (vals (:hosts s)) (vals (:viruses s))))]
    (first (remove taken (range 2 16)))))

(defn- rewrite-all
  "Every organism's genome through `f` (genome macros -> genome), read
  again with `ms`. A robot keeps its old genome if the new one would make
  anything different."
  [s ms f]
  (let [s' (assoc s :macros ms)
        re (fn [o]
             (let [g (f (:genome o) (organism-macros s o))]
               (if (= g (:genome o))
                 o
                 (let [o' (read-organism s' (assoc o :genome g))]
                   (if (= (:proteins o') (:proteins o)) o' o)))))]
    (-> s'
        (update :hosts update-vals re)
        (update :viruses update-vals re))))

(defn forget
  "Forget the learnt word in `slot`: it's written out again wherever it's
  used, so nobody changes."
  [s slot]
  (if-not (get (words s) slot)
    s
    (let [ms (macros s)]
      (-> (rewrite-all s (dissoc ms slot)
                       (fn [g om] (if (= (get om slot) (get ms slot)) (dream/inline g ms slot) g)))
          (assoc :macros (dissoc ms slot))))))

(defn- least-used [s]
  (let [ms (macros s)]
    (first (sort-by (fn [slot] (reduce + (map #(dream/uses (:genome %) ms slot) (vals (:hosts s)))))
                    (keys (words s))))))

(defn dream
  "A night's dream: look over a sample of the robots' genomes for the run
  of instructions that would save the most if it were one word (see
  gensymbiosis.life.dream), learn it as a new macro with a gensym'd name,
  and rewrite every robot that says it. With every slot taken, the least
  used word is forgotten first. Notes what happened in :dreams."
  [s]
  (let [p      (:params s)
        night  (quot (:tick s) (+ (:day p) (:night p)))
        sample (take (:dream-sample p) (shuffle (mapv :genome (vals (:hosts s)))))
        found  (when (>= (count sample) 3)
                 (dream/best sample (macros s) {:min-gain (:dream-gain p)}))
        note   (fn [s e] (update s :dreams #(vec (take-last 20 (conj (or % []) (assoc e :night night :tick (:tick s)))))))]
    (if-not found
      (note s {:learnt nil :looked (count sample)})
      (let [[s forgot] (if (free-slot s) [s nil] (let [slot (least-used s)] [(forget s slot) (get-in (macros s) [slot :name])]))
            slot (free-slot s)]
        (if-not slot
          (note s {:learnt nil :looked (count sample) :full true})
          (let [nm   (gensym "dream")
                m    {:name nm :bytes (:bytes found)
                      :doc (str "learnt on night " night " from " (:genomes found) " genomes; saves "
                                (:gain found) " bytes")}
                ms   (assoc (macros s) slot m)
                s    (rewrite-all s ms (fn [g om] (dream/compress (strip g om slot) (assoc om slot m) slot (:bytes found))))
                used (reduce + (map #(dream/uses (:genome %) ms slot) (vals (:hosts s))))]
            (note s (cond-> {:learnt nm :slot slot :bytes (:bytes found) :gain (:gain found)
                             :genomes (:genomes found) :looked (count sample) :uses used}
                      forgot (assoc :forgot forgot)))))))))

;; The dream world, after DreamCoder's fantasies: at nightfall the world
;; dreams up a few robots of its own, each a real robot's genome with one
;; of the world's words written in somewhere and a few mutations, and
;; tries them in a world of their own for a while beside replays of the
;; best real robots. The fantasy that does best walks out into the real
;; world, if it did at least as well as the middle replay.

(declare step alter!)

(defn fantasy
  "A robot dreamt up from genome `g`: one of the world's learnt words
  written in at a gene boundary (when it has any), then three times the
  usual mutations."
  [s g]
  (let [ms (macros s)
        ws (vec (keys (words s)))
        g  (if (seq ws)
             (dna/splice g [(+ dna/macro-base (rand-nth ws))] (rand-nth (dna/boundaries g ms)))
             (vec g))]
    (dna/mutate g (* 3 (get-in s [:params :mutation] 0.8)))))

(defn- dream-score
  "How well host `id` did in the dream world `s`: its energy if it's
  alive, and 20 for each child still alive."
  [s id]
  (+ (get-in s [:hosts id :energy] 0)
     (* 20 (count (filter #(= id (:parent %)) (vals (:hosts s)))))))

(defn dream-world
  "Dream up `:fantasies` robots and try them for `:dream-ticks` ticks with
  as many replays of the best real robots, no viruses. Notes what
  happened in :dreams, and lets the best fantasy out if it earned it."
  [s]
  (let [p (:params s)
        n (long (:fantasies p 0))]
    (if (or (zero? n) (< (count (:hosts s)) 2))
      s
      (let [night  (quot (:tick s) (+ (:day p) (:night p)))
            real   (take n (sort-by (comp - :energy) (vals (:hosts s))))
            fans   (vec (repeatedly n #(fantasy s (:genome (rand-nth real)))))
            s0     (-> s
                       (assoc :hosts {} :viruses {} :history [] :lineage {} :dead {} :dreams [] :quiet 0)
                       (assoc :params (merge p {:min-hosts 0 :spillover 1000000000 :night 0 :fantasies 0
                                                :paralogs 0})))
            add    (fn [[s ids] g] [(add-organism s (new-host g)) (conj ids (str "h" (:next s)))])
            [s0 rids] (reduce add [s0 []] (map :genome real))
            [s0 fids] (reduce add [s0 []] fans)
            s1     (nth (iterate step s0) (:dream-ticks p 60))
            rs     (sort (map #(dream-score s1 %) rids))
            bar    (nth rs (quot (count rs) 2))
            [best score] (last (sort-by second (map (fn [id g] [g (dream-score s1 id)]) fids fans)))
            out?   (and best (pos? score) (>= score bar))
            note   {:fantasies n :best (Math/round (double score)) :bar (Math/round (double bar)) :out out?}
            [s note] (if out?
                       [(add-organism s (assoc (new-host best) :dreamt night))
                        (assoc note :walked-out (str "h" (:next s)))]
                       [s note])]
        (update s :dreams #(vec (take-last 20 (conj (or % []) (assoc note :night night :tick (:tick s))))))))))

;; Paralogs: a gene duplicated is free to change, since its twin keeps the
;; old job. Here a word is copied under a fresh gensym into a free slot,
;; and half the robots that say it switch to the copy, which means the
;; same, so nobody changes. Then, night by night, a copy may drift: one of
;; its fixed bytes becomes another, and every robot that says it is read
;; again. The original never drifts, so the old meaning survives somewhere
;; while selection tries out the new one.

(defn- switch-word
  "`genome` saying the macro in slot `to` wherever it said the one in `from`."
  [genome ms from to]
  (into [] (mapcat (fn [ins]
                     (if (and (= 'macro (:op ins)) (= from (:id ins)))
                       (assoc (vec (:bytes ins)) 0 (+ dna/macro-base to))
                       (:bytes ins))))
        (dna/decode genome ms)))

(defn copy-word
  "Copy the learnt word in `from` into a free slot under a fresh name, and
  move half its speakers over. -> [s' note], or [s nil] when there's no
  room or no such word."
  [s from night]
  (let [ms   (macros s)
        m    (get (words s) from)
        slot (free-slot s)]
    (if-not (and m slot)
      [s nil]
      (let [nm  (gensym "dream")
            ms' (assoc ms slot (assoc m :name nm :copy-of (:name m)
                                      :doc (str "a copy of " (:name m) ", made on night " night)))
            s'  (assoc s :macros ms')
            who (->> (vals (:hosts s)) (filter #(pos? (dream/uses (:genome %) ms from))) shuffle
                     (take-nth 2) (map :id) set)
            s'  (update s' :hosts
                        (fn [hs] (reduce (fn [hs id]
                                           (let [o  (get hs id)
                                                 o' (read-organism s' (update o :genome switch-word ms' from slot))]
                                             (assoc hs id (if (= (:proteins o') (:proteins o)) o' o))))
                                         hs who)))]
        [s' {:copied (str (:name m)) :as (str nm) :slot slot
             :moved (count (filter #(pos? (dream/uses (:genome %) ms' slot)) (vals (:hosts s'))))}]))))

(defn drift-word
  "Change one fixed byte of the copied word in `slot` (to any byte that
  isn't a macro), and read again every robot that says it. -> [s' note],
  or [s nil] when it isn't a copy or has no fixed bytes."
  [s slot]
  (let [ms (macros s)
        m  (get ms slot)
        at (when (:copy-of m) (seq (keep-indexed (fn [i b] (when (int? b) i)) (:bytes m))))]
    (if-not at
      [s nil]
      (let [i   (rand-nth (vec at))
            b   (rand-int dna/macro-base)
            ms' (assoc-in ms [slot :bytes] (assoc (vec (:bytes m)) i b))
            s'  (assoc s :macros ms')
            s'  (update s' :hosts update-vals
                        (fn [o] (if (pos? (dream/uses (:genome o) ms slot)) (read-organism s' o) o)))]
        [s' {:drifted (str (:name m)) :at i :from (nth (vec (:bytes m)) i) :to b}]))))

(defn paralogs
  "At nightfall, after the dream: perhaps copy a learnt word (chance
  :paralogs), then perhaps drift each copy (chance :word-drift each).
  Notes what happened in :dreams."
  [s]
  (let [p     (:params s)
        night (quot (:tick s) (+ (:day p) (:night p)))
        note  (fn [s e] (if e (update s :dreams #(vec (take-last 20 (conj (or % []) (assoc e :night night :tick (:tick s)))))) s))
        originals (remove (comp :copy-of val) (words s))
        s (if (and (seq originals) (< (rand) (:paralogs p 0)))
            (let [[s e] (copy-word s (key (rand-nth (vec originals))) night)] (note s e))
            s)]
    (reduce (fn [s slot]
              (if (< (rand) (:word-drift p 0))
                (let [[s e] (drift-word s slot)] (note s e))
                s))
            s (keep (fn [[slot m]] (when (:copy-of m) slot)) (words s)))))

(defn plain-spoken
  "`o` with the world's learnt words written out in its genome, for going
  somewhere that doesn't know them."
  [s o]
  (let [ms (macros s)
        om (organism-macros s o)]
    (reduce (fn [o slot]
              (if (= (get om slot) (get ms slot)) (update o :genome dream/inline ms slot) o))
            o (keys (words s)))))

(defn dreams
  "What the world has learnt: each word with its slot, its bytes as
  assembly, what it's for and how many robots say it; and the last
  nights' dreams."
  [s]
  (let [ms (macros s)
        hs (vals (:hosts s))]
    {:night? (night? s)
     :words  (vec (for [[slot m] (words s)]
                    {:slot slot :name (str (:name m)) :doc (:doc m)
                     :assembly (pr-str (dna/disassemble-asm (mapv #(if (= :_ %) 0 %) (:bytes m)) ms))
                     :holes (dream/holes (:bytes m))
                     :speakers (count (filter #(pos? (dream/uses (:genome %) ms slot)) hs))}))
     :log    (vec (for [d (reverse (:dreams s))]
                    (cond-> (update d :learnt #(some-> % str))
                      (:forgot d) (update :forgot str))))}))

(defn dream!
  "Dream now, whatever the hour. Returns what happened."
  [w]
  (last (:dreams (alter! w dream))))

(defn- step-hosts
  "Think, feed every host (movers first), then births, virions,
  recoveries and deaths."
  [{:keys [params] :as s}]
  (let [p       params
        palette (food-palette s)
        pick    (if palette #(nth palette (rand-int (count palette))) #(rand-int 20))
        minds   (mapv (fn [h] (think p s h)) (vals (:hosts s)))
        order   (let [{movers true others false}
                      (group-by (fn [[_ motors]] (pos? (get motors 'move 0))) minds)]
                  (concat (shuffle (vec movers)) (shuffle (vec others))))
        made    (if (and (pos? (:bloom p 0)) (:field s))
                  (long (* (:bloom p) (bloom/mass (:field s))))
                  (:nutrients p))
        pool    (volatile! (if (night? s) (long (* made (:night-food p))) made))
        start   @pool
        events  (volatile! [])
        hosts   (reduce
                 (fn [acc [host motors steps]]
                   (let [want  (max 0 (min (:max-eat p) (get motors 'eat (:batch p))))
                         n     (min want @pool)
                         _     (vswap! pool - n)
                         batch (vec (repeatedly n pick))
                         [host {:keys [virions divide?]}]
                         (feed p host batch {:motors motors :cpu-steps steps
                                             :moved? (pos? (get motors 'move 0))})]
                     (vswap! events conj [(:id host) virions divide?])
                     (assoc acc (:id host) host)))
                 {}
                 order)
        s       (assoc s :hosts hosts :shed (reduce + 0 (map second @events)) :eaten (- start @pool))]
    (reduce
     (fn [s [id virions divide?]]
       (let [host (get-in s [:hosts id])]
         (cond
           (or (<= (:energy host) 0) (> (:age host) (:max-age p)))
           (update s :hosts dissoc id)

           :else
           (let [room-v (- (:max-viruses p) (count (:viruses s)))
                 s (reduce add-organism s (repeatedly (max 0 (min virions room-v)) #(make-virion p s host)))
                 host (cond
                        (and (:provirus host) (not= :I (:state host))
                             (or (waking? host) (< (rand) (:reactivation p))))
                        (read-organism s (-> host
                                             (assoc :state :I :infection (assoc (:provirus host) :since (:tick s) :reactivated? true))
                                             (dissoc :provirus)))
                        (and (= :I (:state host)) (< (rand) (* (:recovery p) (if (rebel? host) 0.5 1.0))))
                        (recover p s host)
                        (and (= :R (:state host)) (>= (:tick s) (:r-until host 0))) (assoc host :state :S)
                        :else host)
                 s (assoc-in s [:hosts id] host)]
             (if (and divide? (>= (:energy host) (:divide-at p)) (< (count (:hosts s)) (:max-hosts p))
                      ;; A world may stop its own faction dividing here.
                      (or (pos? (:own-divide p 1))
                          (not= (:faction host (:faction s "home")) (:faction s "home")))
                      ;; Each faction here can only grow so big.
                      (or (zero? (:faction-cap p 0))
                          (< (count (filter #(= (:faction host) (:faction %)) (vals (:hosts s)))) (:faction-cap p)))
                      ;; Rebels away from the station only grow to so many.
                      (not (and (rebel? host) (not (battle/station? s))
                                (>= (count (filter rebel? (vals (:hosts s)))) (:most (rebel-cfg))))))
               (let [[host child] (divide p s host)]
                 (cond-> (-> s (assoc-in [:hosts id] host) (add-organism child))
                   ;; A line an agent founded keeps count of its births.
                   (:line child) (update-in [:lines (:line child)]
                                            #(-> % (update :births (fnil inc 0))
                                                 (update :deepest (fnil max 0) (:line-gen child))))))
               ;; A robot ready to divide that can't, because its side is
               ;; as big as it can get here, puts what dividing would have
               ;; cost into its side's store instead (`bank-surplus`).
               (if (and divide? (>= (:energy host) (:divide-at p)))
                 (bank-surplus s host)
                 s))))))
     s
     @events)))

(defn weapon-sites
  "Places just inside the genes of `g` that make a weapon (a dish or an
  arm): a virus written in there breaks the gene."
  [s g]
  (let [ms (macros s)]
    (vec (for [[a b] (dna/orfs g ms)
               :when (some #(and (seq? %) (= 'part (first %)) (#{:dish :arm} (second %)))
                           (dna/proteins (subvec (vec g) a b) ms))]
           (inc a)))))

(defn- infect [s virus host]
  (let [g     (:genome host)
        p     (:params s)
        ;; A virus writes itself in where the ribosome reads, as real
        ;; retroviruses favour genes in use: never past a halt that jams
        ;; it. Before this, robots could hide their genomes' tails behind
        ;; a halt, viruses written in there never copied, and outbreaks
        ;; died out for good.
        limit (binding [dna/*code* (code s)] (dna/read-limit g (macros s)))
        read? #(<= % limit)
        arms  (when (and (pos? (:knockout p 0)) (< (rand) (:knockout p)))
                (seq (filter read? (weapon-sites s g))))
        sites (or (seq (filter read? (binding [dna/*code* (code s)] (dna/boundaries g (macros s))))) [0])
        at    (if arms (rand-nth (vec arms)) (rand-nth (vec sites)))]
    (assoc-in s [:hosts (:id host)]
              (read-organism s
                             (-> host
                                 (assoc :genome (dna/splice g (:genome virus) at))
                                 (assoc :state :I
                                        :infection {:virus (:id virus) :genes (:genome virus)
                                                    ;; Where its bytes went in, for the
                                                    ;; robot's card (`gene-card`).
                                                    :at at :len (count (:genome virus))
                                                    :macros (:macros virus)
                                                    :integrase? (get-in virus [:traits :integrase?])
                                                    :since (:tick s) :virus-hue (:hue virus)})
                                 (cond-> (:rebel-gene virus) (assoc-in [:infection :rebel-gene] true))
                                 ;; A virus with the rebel gene sometimes leaves
                                 ;; it written into the robot for good.
                                 (cond-> (and (:rebel-gene virus) (< (rand) (:takes (rebel-cfg))))
                                   (assoc :rebel-gene true)))))))

(defn- step-viruses [{:keys [params] :as s}]
  (let [p params]
    (reduce
     (fn [s {:keys [id] :as v}]
       (let [v (-> v (update :ttl dec) (update :age inc))]
         (cond
           (<= (:ttl v) 0) (update s :viruses dissoc id)

           (and (seq (:hosts s)) (< (rand) (* (:contact p) (- 1.0 (min 1.0 (:distancing p 0))))))
           (let [host (rand-nth (vec (vals (:hosts s))))]
             (cond
               (not (binds? p host v)) (assoc-in s [:viruses id] v)
               (= :I (:state host)) (assoc-in s [:viruses id] v)
               ;; The side holding the Command Deck shakes some off.
               (contest/resists? s host) (update s :viruses dissoc id)
               :else
               (let [[stopped? s] (guard s p host (:genome v))]
                 (if stopped?
                   (update s :viruses dissoc id)
                   (-> s (update :viruses dissoc id) (infect v host))))))

           :else (assoc-in s [:viruses id] v))))
     s
     (vals (:viruses s)))))

(defn- crowds
  "Each robot's neighbours within `r` heights: {id [neighbour ...]}, for
  robots that stand somewhere."
  [s r]
  (let [hs     (filterv :pos (vals (:hosts s)))
        size   (battle/size-of s)
        a      battle/aspect
        ;; Positions in heights, cut into cells r across.
        at     (fn [h] (let [[x y] (:pos h)] [(* x a size) (* y size)]))
        cell   (fn [[x y]] [(long (Math/floor (/ x r))) (long (Math/floor (/ y r)))])
        grid   (group-by (comp cell at) hs)]
    (into {}
          (for [h hs
                :let [[px py :as p] (at h) [cx cy] (cell p)]]
            [(:id h)
             (vec (for [dx [-1 0 1] dy [-1 0 1]
                        o (get grid [(+ cx dx) (+ cy dy)])
                        :when (not= (:id o) (:id h))
                        :let [[ox oy] (at o)]
                        :when (< (Math/hypot (- ox px) (- oy py)) r)]
                    o))]))))

(defn crowd-chance
  "The chance each tick that an infected robot with `n` neighbours passes
  its virus on (gensymbiosis.contest), `deck?` if it's on the Command Deck."
  [n deck?]
  (let [{:keys [free per most deck]} (:crowd contest/config)]
    (* (if deck? deck 1.0) (min most (* per (max 0 (- n free)))))))

(defn- crowd-spread
  "Crowds spread viruses: each infected robot may pass its virus to one of
  the robots close by, the likelier the bigger the crowd (`crowd-chance`).
  The usual defences still hold: the virus's coat must fit, and the
  host's immune system and the Command Deck holder's resistance can keep
  it out."
  [s]
  (let [p   (:params s)
        sick (filter #(and (= :I (:state %)) (:pos %) (get-in % [:infection :genes])) (vals (:hosts s)))]
    (if (empty? sick)
      s
      (let [near (crowds s (get-in contest/config [:crowd :radius]))]
        (reduce
         (fn [s h]
           (let [ns   (get near (:id h))
                 deck? (and (battle/station? s) (contest/on-deck? (:pos h)))]
             (if (>= (rand) (crowd-chance (count ns) deck?))
               s
               (let [target (some->> ns (map #(get-in s [:hosts (:id %)])) (filter #(= :S (:state %))) seq vec rand-nth)
                     inf    (:infection h)
                     v      (when target
                              (read-organism s (cond-> (assoc (new-virus (:genes inf) :hue (:virus-hue inf) :macros (:macros inf))
                                                              :id (:virus inf))
                                                 (:rebel-gene inf) (assoc :rebel-gene true))))]
                 (cond
                   (nil? target) s
                   (not (binds? p target v)) s
                   (contest/resists? s target) s
                   :else (let [[stopped? s] (guard s p target (:genome v))]
                           (if stopped?
                             s
                             (-> s (update :crowded (fnil inc 0)) (infect v target)))))))))
         s sick)))))

(defn- shedding-gene
  "A way for a spillover virus to make virions. Half the time a tag on
  what the host eats, as it always was; half the time a program that sheds
  while the host has energy to spare. A tag only fires on ticks the host
  gets food, and when robots race for food most of them eat nothing most
  ticks, so a virus that only tags can barely spread. The program sheds on
  hungry ticks too, and its threshold keeps it from draining the host dry."
  []
  (if (< (rand) 0.5)
    (list 'gene (list 'tag (genes/random-pred) :virion))
    (list 'gene (list 'program '(ld energy) (list 'cmpi (+ 4 (rand-int 13))) '(blt 2) '(ldi 1) '(st shed)))))

(defn- spillover-genome
  "A new virus from a host: one of its genes, a way to make virions, and
  a coat for one of its receptors (if it has any)."
  [s donor]
  (if donor
    (let [g    (:genome donor)
          orfs (dna/orfs g (macros s))
          gene (when (seq orfs) (let [[a b] (rand-nth orfs)] (subvec g a b)))
          site (some-> (get-in donor [:traits :receptors]) seq rand-nth)
          coat (when site (in-local-code s (dna/assemble [(modules/coat site)])))
          shed (in-local-code s (dna/assemble [(shedding-gene)]))
          ;; The donor's gene goes in only if it fits whole (cutting it, or
          ;; the shedding gene after it, would leave a virus that can't
          ;; copy) and doesn't stop the shedding gene being read: a donor
          ;; gene can hold a halt that jams the reader, or an opcode left
          ;; waiting for an operand that eats the next gene's start.
          copies? #(lab/replicator? (binding [dna/*code* (code s)] (dna/proteins % (macros s))))
          with (vec (concat coat gene shed))]
      (if (and gene (<= (count with) dna/max-virus-bytes) (copies? with))
        with
        (vec (concat coat shed))))
    (in-local-code s (rand-nth seed-viruses))))

(defn- wake
  "`host` turned rebel: it leaves its side and drops its orders."
  [host]
  (-> host (assoc :faction rebels :rebel-gene true) (dissoc :order :target :exit :march :to)))

(defn- wake-rebels
  "Carriers of the rebel gene wake and turn rebel where they stand: when
  stressed (hungry for a while), taking carriers close by with them (an
  uprising), or recruited by awake rebels close by. A world holds at most
  so many awake rebels (contest :rebel-gene); a robot a player drives
  doesn't turn. Counts the wake-ups by cause in :rebel-woke."
  [s]
  (let [{:keys [stress stress-chance radius recruit rally most]} (rebel-cfg)
        hs    (vals (:hosts s))
        awake (count (filter rebel? hs))
        can?  #(and (:rebel-gene %) (not (rebel? %)) (:pos %) (not (:pilot %)))
        cands (filter can? hs)]
    (if (or (empty? cands) (>= awake most))
      s
      (let [ids   (set (keep #(when (rebel? %) (:id %)) hs))
            near  (crowds s radius)
            turn  (fn [[s n] id cause]
                    (if (and (< n most) (can? (get-in s [:hosts id])))
                      [(-> s (update-in [:hosts id] wake) (update-in [:rebel-woke cause] (fnil inc 0))) (inc n)]
                      [s n]))]
        (first
         (reduce (fn [[s n :as acc] h]
                   (cond
                     (>= n most) (reduced acc)
                     (not (can? (get-in s [:hosts (:id h)]))) acc
                     :else
                     (let [k (count (filter (comp ids :id) (get near (:id h))))]
                       (cond
                         (and (pos? k) (< (rand) (min 0.5 (* k recruit))))
                         (turn acc (:id h) "recruited")

                         (and (>= (:stress h 0.0) stress) (< (rand) stress-chance))
                         (reduce (fn [acc o] (if (< (rand) rally) (turn acc (:id o) "uprising") acc))
                                 (turn acc (:id h) "stress")
                                 (get near (:id h)))

                         :else acc))))
                 [s awake]
                 cands))))))

(defn- spawn-rebels
  "Rebels come in two at a time while there are fewer than :rebels and
  their supplies last; the supplies come back slowly."
  [{:keys [params hosts] :as s}]
  (let [p      params
        target (:rebels p 0)]
    (if (pos? target)
      (let [supply (:rebel-supply s (:rebel-supply p 20))
            have   (count (filter rebel? (vals hosts)))
            k      (max 0 (min 2 (- target have) (long supply)))
            s      (reduce add-organism s
                           (for [_ (range k)]
                             (assoc (new-host (dna/mutate (in-local-code s (rand-nth seed-hosts)) 1)
                                              :hue (+ 15 (rand-int 25)) :energy 12.0)
                                    :faction rebels :entry rebels :rebel-gene true)))]
        (assoc s :rebel-supply (min (:rebel-supply p 20) (+ (- supply k) (:rebel-refill p 0.15)))))
      s)))

(defn- produce
  "The world's own faction gets :production new robots a minute, one at a
  time, while it has fewer than its cap here: a steady trickle from home."
  [{:keys [params hosts] :as s}]
  (let [p    params
        rate (:production p 0)]
    (if (or (not (pos? rate)) (battle/replicator-down? s))
      s
      (let [own  (:faction s "home")
            cap  (if (pos? (:faction-cap p 0)) (:faction-cap p) (:max-hosts p 200))
            have (count (filter #(= own (:faction % own)) (vals hosts)))
            due  (+ (:production-due s 0.0) (/ (* rate (:tick-ms p 500)) 60000.0))]
        (if (and (>= due 1.0) (< have cap) (< (count hosts) (:max-hosts p 200)))
          (-> s
              (add-organism (cond-> (new-host (dna/mutate (in-local-code s (rand-nth seed-hosts)) 1))
                              ;; The rebel gene turns up in the Replicator's
                              ;; robots now and then, as in any newborn's.
                              (< (rand) (:arise (rebel-cfg))) (assoc :rebel-gene true)))
              (assoc :production-due (dec due)))
          (assoc s :production-due (min due 1.0)))))))

(defn- spawn [{:keys [params hosts viruses] :as s}]
  (let [p     params
        own   (:faction s "home")
        ;; A planet whose Replicator is shot down makes no robots.
        short (if (battle/replicator-down? s)
                0
                (- (:min-hosts p) (count (filter #(= own (:faction % own)) (vals hosts)))))
        n     (if (pos? (:spawn-rate p 0)) (min (:spawn-rate p) short) short)
        s     (reduce add-organism s
                      (for [_ (range (max 0 n))]
                        (new-host (dna/mutate (in-local-code s (rand-nth seed-hosts)) 1))))
        s     (produce s)
        s     (spawn-rebels s)
        ;; Quiet means no host infected: free viruses that can't get in don't count.
        quiet (if (some :infection (vals (:hosts s))) 0 (inc (:quiet s 0)))]
    (if (>= quiet (:spillover p))
      (let [donor (some-> (vals (:hosts s)) seq rand-nth)]
        (-> s (assoc :quiet 0) (add-organism (new-virus (spillover-genome s donor) :ttl (:virus-ttl p)))))
      (assoc s :quiet quiet))))

(defn- sites [os k]
  (frequencies (mapcat #(or (seq (map (partial bit-and 15) (get-in % [:traits k]))) [:none]) os)))

(defn census-of [{:keys [tick hosts viruses] :as s}]
  (let [hs (vals hosts)
        by (frequencies (map :state hs))
        n  (count hs)
        avg (fn [f] (if (zero? n) 0 (/ (Math/round (* 10.0 (/ (reduce + (map f hs)) n))) 10.0)))]
    (cond->
     {:tick tick :hosts n :S (by :S 0) :I (by :I 0) :R (by :R 0) :viruses (count viruses)
     :latent (count (filter :provirus hs)) :timed (count (filter (comp seq :expressing) hs))
     :shed (or (:shed s) 0)
     ;; Free viruses that can't make virions themselves (Tierra-style
     ;; parasites): they live off hosts whose firmware does the copying.
     :parasites (count (remove (comp lab/replicator? :proteins) (vals viruses)))
     ;; Robots whose firmware did a sum this tick (see `tasks`).
     :solvers (count (filter (comp seq :solved) hs))
     ;; Robots that walked out of a dream world (see `dream-world`).
     :dreamt (count (filter :dreamt hs))
     ;; Robots under stress (see `stress-factor`), when it means anything.
     :stressed (count (filter #(> (:stress % 0) 0.5) hs))
     ;; The rebel gene: robots that carry it (rebels included), and the
     ;; rebels awake here.
     :carriers (count (filter carrier? hs)) :rebels (count (filter rebel? hs))
     :genes (avg (comp count :proteins)) :bytes (avg (comp count :genome)) :energy (avg :energy)
     ;; Which receptor sites the robots carry and which coats the free
     ;; viruses wear, site -> how many, with :none for those that have
     ;; none (a coatless virus fits a robot with no receptors): the Red
     ;; Queen's two sides.
     :receptors (sites hs :receptors)
     :coats (sites (vals viruses) :coats)
     ;; Robots of each side here, faction -> how many.
     :factions (frequencies (keep :faction hs))}
    ;; How much CPU viruses take and how long they are, when they can steal.
    (pos? (get-in s [:params :cycle-theft] 0))
    (assoc :theft (let [is (filter :infection hs)]
                    (if (empty? is) 0.0
                        (/ (Math/round (* 100.0 (/ (reduce + (map #(theft (:params s) %) is))
                                                   (* (count is) (max 1 (get-in s [:params :cpu-budget] 64))))))
                           100.0)))
           :virus-bytes (let [vs (vals viruses)]
                          (if (empty? vs) 0.0
                              (/ (Math/round (* 10.0 (/ (reduce + (map (comp count :genome) vs)) (count vs)))) 10.0))))
    ;; How much of the Lenia bloom there is, when there is one.
    (:field s) (assoc :bloom (/ (Math/round (* 10.0 (bloom/mass (:field s)))) 10.0)))))

(def lost-size "Driven robots remembered for each driver, once gone." 12)

(defn- bury
  "Remember `o`, which left the world at this tick, for `cause` (a short
  phrase), so it can still be looked up and its line traced. Keeps the
  most recent `dead-size` robots, and as many viruses."
  [s o cause & {:as more}]
  (let [s (assoc-in s [:dead (:id o)] (merge (public o) {:died (:tick s) :cause cause} more))
        ;; A line an agent founded keeps count of how its robots went (a
        ;; robot that leaves for another world goes on living there).
        s (if (and (:line o) (not (str/starts-with? cause "left for")))
            (update-in s [:lines (:line o) :deaths cause] (fnil inc 0))
            s)
        ;; A driven robot is also remembered for its driver, so their
        ;; agent can hear what became of it (gensymbiosis.pilot).
        s (if-let [sub (get-in o [:pilot :sub])]
            (update-in s [:lost sub]
                       #(vec (take-last lost-size (conj (or % []) {:id (:id o) :name (:name o) :died (:tick s)
                                                                   :cause cause}))))
            s)]
    (if (> (count (:dead s)) (+ (* 2 dead-size) 50))
      (update s :dead (fn [d] (into {} (mapcat #(take-last dead-size (sort-by (comp :died val) %)))
                                    (vals (group-by (comp #(= :host %) :kind val) d)))))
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

(defn- grow
  "With a bloom (:bloom above 0), the Lenia field a step on; a field that
  has been eaten bare (or never was) starts again from a few spores."
  [s]
  (if (pos? (get-in s [:params :bloom] 0))
    (update s :field #(bloom/step (if (and % (> (bloom/mass %) 1.0)) % (bloom/seed))))
    (dissoc s :field)))

(defn- graze
  "The bloom less what the robots ate this tick."
  [{:keys [params field eaten] :as s}]
  (if (and field (pos? (:bloom params 0)) eaten)
    (assoc s :field (bloom/graze field (* (:graze params 0.3) (/ eaten (double (:bloom params))))))
    s))

(defn step
  "The world one tick on. Pure apart from randomness."
  [s]
  (binding [dna/*code* (code s)]
    (let [s' (-> s (update :tick inc))
          s' (update s' :hosts update-vals #(express-timers s' %))
          s' (cond-> s' (nightfall? s') (-> dream paralogs))
          s' (grow s')
          s' (cond-> s' (nightfall? s') dream-world)
          s' (-> s' step-hosts graze step-viruses crowd-spread wake-rebels spawn)
          s' (if (:boredom s')
               (update s' :boredom rest-signatures (get-in s' [:params :boredom-decay] 0.02))
               s')
          s' (record-deaths (assoc s :tick (:tick s')) s')
          c  (census-of s')]
      (cond-> (update s' :history #(vec (take-last history-size (conj % c))))
        ;; A longer, coarser record of receptors and coats: arms races
        ;; take longer than the history holds.
        (zero? (mod (:tick s') types-every))
        (update :types #(vec (take-last types-size (conj (or % []) (select-keys c [:tick :receptors :coats])))))))))

(defn emigrate
  "Take one organism out of the world, to cross to another (with
  `:viruses-only`, only a free virus).
  -> [s organism], or [s nil] when there's no one."
  [s & {:keys [viruses-only]}]
  (let [pick (cond
               (and (seq (:viruses s)) (or viruses-only (< (rand) 0.35))) [:viruses (rand-nth (vec (keys (:viruses s))))]
               viruses-only nil
               (> (count (:hosts s)) (:min-hosts (:params s))) [:hosts (rand-nth (vec (keys (:hosts s))))])]
    (if-let [[k id] pick]
      (let [o (get-in s [k id])]
        [(-> s (update k dissoc id) (bury o "left for another world")) (plain-spoken s o)])
      [s nil])))

(defn seeded
  "A fresh world: a few hosts from each starter genome, and a few viruses.
  Ids count up from `next` (default 1)."
  ([] (seeded default-params))
  ([params] (seeded params 1))
  ([params next] (seeded params next 1))
  ([params next stride]
   (let [s (cond-> {:tick 0 :next next :hosts {} :viruses {} :history [] :lineage {} :dead {} :quiet 0
                    :params params :macros dna/default-macros}
             (not= 1 stride) (assoc :id-stride stride))
         t (dna/recoding {} (code s))
         s (reduce add-organism s (for [g seed-hosts _ (range 8)] (new-host (dna/mutate (dna/recode t g) 0.3))))]
     (reduce add-organism s (for [[k g] modules/virus-genomes _ (range 3)]
                              (new-virus (dna/recode t g) :ttl (:virus-ttl params)
                                         :macros (recode-macros t (modules/virus-macros k))))))))

(defn recode-world
  "`s` after its code changed from code number `from` to its own: every
  robot and virus here (and the viral genes in them, what they remember,
  and the world's and viruses' macros) rewritten byte by byte so it reads
  as before, then read again. Newcomers later aren't recoded."
  [s from]
  (let [t   (dna/recoding (dna/reassignments from) (code s))
        rc  (partial dna/recode t)
        viral (fn [v] (some-> v (update :genes #(some-> % rc)) (update :macros #(recode-macros t %))))
        org (fn [o] (cond-> (-> o (update :genome rc) (update :macros #(recode-macros t %)))
                      (:infection o) (update :infection viral)
                      (:provirus o)  (update :provirus viral)
                      (:memory o)    (update :memory #(mapv rc %))
                      (:patches o)   (update :patches #(mapv rc %))))
        s   (-> s
                (update :macros #(recode-macros t %))
                (update :hosts update-vals org)
                (update :viruses update-vals org))]
    (-> s
        (update :hosts update-vals #(read-organism s %))
        (update :viruses update-vals #(read-organism s %)))))

;; ---------------------------------------------------------------------------
;; Running it

(defn create
  "A world. `on-tick` is called after every tick with the new state (on the
  scheduler's thread); `on-move` after every battle step (see `move!`) with the new state, its
  :events (shots, sparks, wrecks) not yet cleared."
  []
  {:state       (atom (seeded))
   :stop        (atom nil)
   :on-tick     (atom nil)
   :on-move     (atom nil)
   :stats       (atom {})
   ;; Held by the world's own thread while it steps, and by anyone else
   ;; changing the world (alter!): a step can take seconds on a small
   ;; machine, and a change landing in the middle would make swap! throw
   ;; the whole step away and run it again (see the vitals' retries). Fair,
   ;; so the world's thread can't keep it from the others. Reading needs no
   ;; lock: deref the state.
   :lock        (java.util.concurrent.locks.ReentrantLock. true)})

;; How the world's own thread is keeping up, for the logs (see take-stats!).
;; Each kind of work (:tick, :move, :send) counts how often it ran, its time
;; in ms (total and longest) and, for the steps, how many times the step was
;; thrown away and run again because another thread changed the world
;; meanwhile (swap! retries). :behind is the longest a tick started late.

(defn- note!
  ([w k ms] (note! w k ms 1))
  ([w k ms tries]
   (when-let [a (:stats w)]
     (swap! a update k (fn [{:keys [n total longest retries] :or {n 0 total 0.0 longest 0.0 retries 0}}]
                         {:n (inc n) :total (+ total ms) :longest (max longest ms)
                          :retries (+ retries (dec tries))})))))

(defn- since-ms [^long t0] (/ (- (System/nanoTime) t0) 1e6))

(defn take-stats!
  "What the world's thread has noted since last time (see note!), cleared."
  [w]
  (when-let [a (:stats w)] (first (reset-vals! a {}))))

(defmacro ^:private locked
  "Run `body` holding world `w`'s lock (see create), if it has one."
  [w & body]
  `(let [^java.util.concurrent.locks.ReentrantLock l# (:lock ~w)]
     (if l#
       (do (.lock l#) (try ~@body (finally (.unlock l#))))
       (do ~@body))))

(defn alter!
  "swap! world `w`'s state, holding its lock, so the change waits for a
  step in progress rather than making it start over. How long it waited
  goes into the vitals (:wait)."
  [w f & args]
  (let [t0 (System/nanoTime)]
    (locked w
      (note! w :wait (since-ms t0))
      (apply swap! (:state w) f args))))

(defn alter-vals!
  "swap-vals! world `w`'s state, holding its lock (see alter!)."
  [w f & args]
  (let [t0 (System/nanoTime)]
    (locked w
      (note! w :wait (since-ms t0))
      (apply swap-vals! (:state w) f args))))

(defn state [w] @(:state w))

(defn census [w] (census-of (state w)))

(defn- advance!
  "Advance the world one tick, now, and tell on-tick."
  [{:keys [state on-tick] :as w}]
  (let [t0 (System/nanoTime) tries (volatile! 0)]
    (locked w (swap! state (fn [s] (vswap! tries inc) (step s))))
    (note! w :tick (since-ms t0) @tries))
  (when-let [f @on-tick] (f @state)))

(defn tick!
  "Advance the world one tick, now. Returns the census."
  [{:keys [state] :as w}]
  (advance! w)
  (census-of @state))

(def events-every
  "Battle steps between two clearings of the events (shots, sparks,
  wrecks): pages get a snapshot as often, with everything since the last."
  2)

(defn move!
  "The robots one battle step on, now (gensymbiosis.battle): they move,
  fight, die, and walk out through gates (kept in :departures for whoever
  runs the gates). Calls on-move with the new state; every `events-every`
  steps, after that, clears its events."
  [{:keys [state on-move] :as w}]
  (let [t0    (System/nanoTime)
        tries (volatile! 0)
        s     (locked w (swap! state (fn [s] (vswap! tries inc) (battle/step s bury))))]
    (note! w :move (since-ms t0) @tries)
    (when-let [f @on-move]
      (let [t1 (System/nanoTime)] (f s) (note! w :send (since-ms t1))))
    (when (zero? (mod (:frame s) events-every))
      ;; The world's own thread: not a wait for the vitals.
      (locked w (swap! state battle/clear-events)))
    nil))

(def part-roles
  "What each body part is for, on a robot's card."
  {:dish :weapon :arm :weapon :panel :armour :tank :armour
   :wheel :moving :legs :moving :tread :moving :antenna :sensing})

(defn- gene-role [proteins]
  (let [parts (keep #(when (and (seq? %) (= 'part (first %))) (second %)) proteins)
        ops   (set (keep #(when (seq? %) (first %)) proteins))]
    (cond
      (seq parts)                         (get part-roles (first parts) :body)
      (ops 'program)                      :program
      (some ops ['receptor 'coat])        :surface
      (some ops ['signature 'fidelity])   :immune
      (ops 'timed)                        :clock
      :else                               :metabolism)))

(defn- short-protein [p]
  (if (seq? p)
    (let [[op & args] p]
      (case op
        part      (name (first args))
        program   (str "program of " (count args))
        timed     "timed gene"
        (str op)))
    (str p)))

(defn gene-card
  "Robot `id` of world state `s`, gene by gene, for its card on the
  canvas: each gene's place in the genome, what it makes and what that's
  for, whether it's on (timed genes switch on and off), and whether a
  virus has written itself into it; what weapons it has, and which a virus
  took away. Nil if there's no such robot."
  [s id]
  (when-let [h (get-in s [:hosts id])]
    (let [g      (vec (:genome h))
          ms     (organism-macros s h)
          read   (fn [bytes] (binding [dna/*code* (code s)] (dna/proteins bytes ms)))
          {:keys [at len]} (when (= :I (:state h)) (:infection h))
          inside (fn [[a b]] (and at (< a (+ at len)) (< at b)))
          ;; Timed genes count in order, so this gene's switch is its place
          ;; among them.
          timers (volatile! -1)
          genes  (vec (for [[a b :as span] (dna/orfs g ms)
                            :let [ps     (read (subvec g a (min b (count g))))
                                  clock? (some timed? ps)
                                  t      (when clock? (vswap! timers inc))]]
                        {:at a :to b
                         :makes (vec (distinct (map short-protein (take 4 ps))))
                         :role (gene-role (if clock? (mapcat #(if (timed? %) (drop 3 %) [%]) ps) ps))
                         :on (if clock? (contains? (or (:expressing h) #{}) t) true)
                         :virus (boolean (inside span))}))
          parts  (frequencies (get-in h [:traits :parts]))
          before (when (and at len (<= (+ at len) (count g)))
                   (frequencies (:parts (dna/traits (read (into (subvec g 0 at) (subvec g (+ at len))))))))
          lost   (when before
                   (into {} (for [k [:dish :arm]
                                  :let [n (- (get before k 0) (get parts k 0))]
                                  :when (pos? n)]
                              [k n])))]
      {:id id :length (count g) :genes genes
       :virus (when at {:at at :len len :hue (get-in h [:infection :virus-hue])})
       :weapons {:lasers (get parts :dish 0) :claws (get parts :arm 0)}
       :lost (or lost {})
       :parts (get-in h [:traits :parts])
       ;; Who drives it, if a player's agent does, and what it last said.
       :pilot (get-in h [:pilot :name])
       :said (when-let [{:keys [text by]} (:said h)] {:text text :by by})
       ;; The line it belongs to, if a player's agent founded one.
       :line (:line h)
       :line-gen (:line-gen h)
       ;; Where its energy comes from and goes (see `energy-budget`).
       :budget (energy-budget (:params s) h)})))

(defn card
  "The gene card of robot `id` in world `w` (see `gene-card`)."
  [w id]
  (gene-card (state w) id))

(defn carry!
  "Robot `id` picked up on a page and held at x, y (0-1), or with
  `drop?` put down there (gensymbiosis.battle/carry). Nothing happens for
  an id that isn't a robot here, or a position that isn't a number."
  [w id x y drop?]
  (when (and (string? id) (number? x) (number? y))
    (alter! w battle/carry id x y drop?)
    nil))

(def max-ordered
  "The most robots one order can reach."
  80)

(defn order!
  "Robots `ids` of this world that belong to `faction` get an order
  (gensymbiosis.battle/order): `mode` one of battle/modes or nil to let
  them go, `to` [x y] (0-1) or nil. Returns how many took it."
  [w ids faction mode to]
  (let [ids (->> ids (filter string?) (take max-ordered))
        n   (volatile! 0)]
    (alter! w (fn [s] (let [[s k] (battle/order s ids faction mode to)] (vreset! n k) s)))
    @n))

(defn raid!
  "Robots `ids` of this world that belong to `faction` go through its
  gate to world `to` and hunt there (gensymbiosis.battle/raid). Returns
  {:n how many went} or {:n 0 :why why}."
  [w ids faction to]
  (let [ids (->> ids (filter string?) (take max-ordered))
        out (volatile! nil)]
    (alter! w (fn [s] (let [[s n why] (battle/raid s ids faction to)] (vreset! out {:n n :why why}) s)))
    @out))

(defn build-gate!
  "Side `faction` puts its end of a new gate to rival planet `to` at x, y
  (0-1) here, paid from its side's store (gensymbiosis.battle/build-gate).
  Returns nil, or why not."
  [w faction to x y]
  (let [why (volatile! nil)]
    (alter! w (fn [s] (let [[s r] (battle/build-gate s faction to [x y])] (vreset! why r) s)))
    @why))

(defn- swap-why!
  "Run battle function `f` (s & args -> [s why]) on this world's state.
  Returns why, or nil when it went through."
  [w f & args]
  (let [why (volatile! nil)]
    (alter! w (fn [s] (let [[s r] (apply f s args)] (vreset! why r) s)))
    @why))

(defn inhabit!
  "Player `pilot` ({:sub :name}) on side `faction` drives robot `id` here
  (gensymbiosis.battle/inhabit). Nil, or why not."
  [w id faction pilot]
  (swap-why! w battle/inhabit id faction pilot))

(defn let-go!
  "Player `sub` lets go of robot `id` here."
  [w id sub]
  (alter! w battle/release id sub)
  nil)

(defn pilot-order!
  "Player `sub`'s order for robot `id` here, which they drive
  (gensymbiosis.battle/pilot-order). Nil, or why not."
  [w id sub order]
  (swap-why! w battle/pilot-order id sub order))

(defn say!
  "Player `sub`'s robot `id` here says `text`. Nil, or why not."
  [w id sub text]
  (swap-why! w battle/say id sub text))

(def max-line "The longest name a line of robots can have." 40)

(def field-energy "Energy each robot an agent fields starts with." 20.0)

(declare read-genome)

(defn field!
  "Side `faction`'s agent fields `n` new robots of `genome` (as `release!`
  reads it) on this world, its own planet, paid with the side's energy
  (gensymbiosis.battle/field). They belong to line `line` (a name), which
  their young inherit. Returns {:ids [...]} or {:error why}."
  [w faction genome n line]
  (let [g (read-genome (state w) genome)]
    (cond
      (map? g) g
      (empty? g) {:error "the genome is empty"}
      (not (dna/byte-genome? g)) {:error "that genome can't be read"}
      :else
      (let [out (volatile! nil)]
        (alter! w
               (fn [s]
                 ;; swap! may run this more than once: start afresh each time.
                 (vreset! out nil)
                 (let [[s why] (battle/field s faction n)]
                   (if why
                     (do (vreset! out {:why why}) s)
                     (reduce (fn [s _]
                               (let [[i s] (next-id s :host)]
                                 (vswap! out update :ids (fnil conj []) i)
                                 (add-organism s (assoc (new-host g :energy field-energy)
                                                        :id i :faction faction :line line :line-gen 0))))
                             ;; The line remembers its founders' design, to
                             ;; see later how it has changed (`line-record`).
                             (update-in s [:lines line]
                                        #(-> % (update :fielded (fnil + 0) n)
                                             (update :founder (fn [f] (or f (vec g))))
                                             (update :deepest (fnil max 0) 0)))
                             (range n))))))
        (if-let [why (:why @out)] {:error why} @out)))))

(defn line-record
  "What this world remembers of line `line`: :founder (the genome its
  founders were fielded with, if they were fielded here), :fielded,
  :births, :deaths {cause n} and :deepest (the most generations from a
  founder born here), and its living robots here, with the proteins the
  founder's genome makes. Nil if the line has never been here."
  [w line]
  (let [s   (state w)
        rec (get-in s [:lines line])
        hs  (filter #(= line (:line %)) (vals (:hosts s)))]
    (when (or rec (seq hs))
      (cond-> (assoc (or rec {}) :living (vec hs))
        (:founder rec) (assoc :founder-proteins (:proteins (read-organism s {:genome (:founder rec)})))))))

(defn board!
  "Robot `id`, driven by `pilot` through a gate (or turned back at one),
  is still driven here, with news `k` `v` for its pilot
  (gensymbiosis.battle/board)."
  [w id pilot k v]
  (alter! w battle/board id pilot k v)
  nil)

(defn take-news!
  "What has happened to robot `id` here since player `sub`, who drives
  it, last asked; it's cleared. A map (see gensymbiosis.battle/news), or
  nil."
  [w id sub]
  (let [out (volatile! nil)]
    (alter! w (fn [s] (let [[s n] (battle/take-news s id sub)] (vreset! out n) s)))
    @out))

(defn touch-pilot!
  "Player `sub` looked through robot `id` here."
  [w id sub]
  (alter! w battle/touch-pilot id sub)
  nil)

(defn build!
  "Side `faction` builds a `kind` (:turret or :wall) at x, y (0-1) here,
  paid from its side's store (gensymbiosis.battle/build). Returns nil,
  or why not."
  [w faction kind x y]
  (let [why (volatile! nil)]
    (alter! w (fn [s] (let [[s r] (battle/build s faction kind [x y])] (vreset! why r) s)))
    @why))

(defn move-gate!
  "Side `faction` moves its gate end `id` here to x, y (0-1), paid from
  its store (gensymbiosis.battle/move-gate). The store is on the side's
  own world `own`: moving a far end pays there first, and gets it back if
  the move doesn't go through. Returns nil, or why not."
  ([w faction id x y] (move-gate! w w faction id x y))
  ([w own faction id x y]
   (let [far? (get-in (state w) [:builds (str id) :far])
         cost (:move-cost battle/player-gate)]
     (if (and far? own (not= w own))
       (or (swap-why! own battle/pay-store faction cost)
           (when-let [why (swap-why! w battle/move-gate faction id [x y])]
             (alter! own #(first (battle/bank % cost)))
             why))
       (if (and far? (nil? own))
         "energy"
         (swap-why! w battle/move-gate faction id [x y]))))))

(defn power-gate!
  "Side `faction` fills its gate to world `to` with power, paid from its
  side's store (gensymbiosis.battle/power-gate). Returns nil, or
  why not."
  [w faction to]
  (let [why (volatile! nil)]
    (alter! w (fn [s] (let [[s r] (battle/power-gate s faction (str to))] (vreset! why r) s)))
    @why))

(defn spin!
  "Player `who` of side `faction` spins the flywheel, offering `amount`
  energy to the battery here (gensymbiosis.battle/spin). Returns what
  went in, as gensymbiosis.battle/spin says."
  [w faction who amount]
  (let [out (volatile! nil)]
    (alter! w (fn [s] (let [[s r] (battle/spin s faction who amount (System/currentTimeMillis))] (vreset! out r) s)))
    @out))

(defn claim!
  "Mark whether this world's side has players (their gates then use up
  power: gensymbiosis.battle)."
  [w claimed?]
  (when (not= (boolean claimed?) (boolean (:claimed @(:state w))))
    (alter! w assoc :claimed (boolean claimed?))))

(defn unbuild!
  "Side `faction` takes down its build `id` here."
  [w faction id]
  (when (string? id)
    (alter! w battle/unbuild faction id)
    nil))

(defn take-departures!
  "The robots that walked through a gate since last time, taken out."
  [w]
  (let [out (volatile! nil)]
    (alter! w (fn [s] (let [[s' d] (battle/take-departures s)] (vreset! out d) s')))
    (vec @out)))

(defn start!
  "Run the world on its own thread until stop!: a battle step every
  :move-ms and a tick every :tick-ms."
  [{:keys [state stop] :as w}]
  (let [ch (a/chan)]
    (reset! stop ch)
    (a/thread
      (loop [next-tick (+ (System/currentTimeMillis) (get-in @state [:params :tick-ms] 500))]
        (let [p        (:params @state)
              tick-ms  (:tick-ms p 500)
              move-ms  (:move-ms p 0)
              now      (System/currentTimeMillis)
              wait     (if (pos? move-ms) (min move-ms (max 0 (- next-tick now))) (max 0 (- next-tick now)))
              [_ port] (a/alts!! [ch (a/timeout wait)])]
          (when-not (= port ch)
            (when (pos? move-ms)
              (try (move! w)
                   (catch Throwable t (log/warn t "the battle step failed"))))
            (if (>= (System/currentTimeMillis) next-tick)
              (do (when-let [a (:stats w)]
                    (swap! a update :behind (fnil max 0) (- (System/currentTimeMillis) next-tick)))
                  (try (advance! w)
                       (catch Throwable t (log/warn t "the world's tick failed")))
                  (recur (+ (max next-tick (- (System/currentTimeMillis) tick-ms)) tick-ms)))
              (recur next-tick))))))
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
(defn on-move! [w f] (reset! (:on-move w) f))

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
        h (get-in s [:hosts id])
        o (or (some-> (or h (get-in s [:viruses id])) public (assoc :alive true)
                      (cond-> h (assoc :budget (energy-budget (:params s) h))))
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
    (cond
      (seq bad)
      {:error (str "unknown parameters or values that aren't non-negative numbers: " (pr-str (into {} bad))
                   "; the parameters are " (pr-str (sort param-keys)))}
      (and (contains? changes :code) (not (contains? dna/codes (:code changes))))
      {:error (str "there's no genetic code " (:code changes) "; the codes are "
                   (pr-str (update-vals dna/codes :name)))}
      :else
      (:params (alter! w (fn [s]
                                   (let [s' (update s :params merge changes)
                                         from (get-in s [:params :code] 0)]
                                     (if (= from (get-in s' [:params :code] 0)) s' (recode-world s' from)))))))))

(defn reset-world!
  "Start the world over from the seeds, keeping the parameters (and the
  environment's food)."
  [w]
  (alter! w (fn [s] (cond-> (merge (seeded (:params s) (:next s) (:id-stride s 1)) (select-keys s [:food :faction]))
                              (:faction s) (update :hosts update-vals #(assoc % :faction (:faction s))))))
  (census w))

(defn read-genome
  "A genome from anywhere, as bytes for this world: bytes, hex text,
  assembly, or genes from before bytes (see gensymbiosis.life.dna/as-bytes).
  -> bytes, or {:error ...}"
  [s g]
  (let [g (dna/as-bytes g (macros s))]
    (cond
      (:error g) g
      (> (count g) dna/max-bytes) {:error (str "a genome is at most " dna/max-bytes " bytes")}
      :else g)))

(defn release!
  "Put a new organism into the world: a :host or a :virus with `genome`
  (bytes, hex text, assembly, or genes from before bytes; see
  `read-genome`). A virus may bring `macros` of its own (slot ->
  {:name :doc :bytes}). Returns it (public), or {:error ...}."
  [w kind genome & {:keys [hue macros]}]
  (let [g (read-genome (state w) genome)]
    (cond
      (not (#{:host :virus} kind)) {:error "kind is :host or :virus"}
      (map? g) g
      (and (= kind :virus) (> (count g) dna/max-virus-bytes))
      {:error (str "a virus is at most " dna/max-virus-bytes " bytes")}
      :else
      (let [o  (if (= kind :host)
                 (new-host g :hue hue)
                 (new-virus g :hue hue :ttl (get-in (state w) [:params :virus-ttl])
                            :macros (clean-macros macros)))
            id (volatile! nil)]
        (alter! w (fn [s] (let [[i s] (next-id s kind)]
                                    (vreset! id i)
                                    (add-organism s (assoc o :id i)))))
        (organism w @id)))))

(def max-sandbox-ticks 400)

(defn- share-infected [c] (if (pos? (:hosts c)) (/ (:I c) (double (:hosts c))) 0.0))

(defn forecast
  "How predictable is this world? Run `runs` copies of it (default 5, at
  most 8) for `ticks` ticks (default 200, at most `max-sandbox-ticks`),
  each with its own luck, and see how far apart their futures end up: a
  world where they agree is orderly, one where they scatter is close to
  chaos. Returns {:runs :ticks :every :futures [[[tick infected-share
  hosts] ...] ...] :end {:mean :spread :low :high}}, the share infected
  at the end across the runs (spread is the standard deviation)."
  [s & {:keys [runs ticks every]}]
  (let [runs  (max 2 (min 8 (long (or runs 5))))
        ticks (max 10 (min max-sandbox-ticks (long (or ticks 200))))
        every (max 1 (long (or every 10)))
        one   (fn []
                (loop [s s t 0 acc [[(:tick s) (share-infected (census-of s)) (count (:hosts s))]]]
                  (if (>= t ticks)
                    acc
                    (let [s (step s) t (inc t)]
                      (recur s t (if (or (zero? (mod t every)) (= t ticks))
                                   (let [c (census-of s)] (conj acc [(:tick c) (share-infected c) (:hosts c)]))
                                   acc))))))
        futures (vec (pmap (fn [_] (one)) (range runs)))
        ends  (map (comp second peek) futures)
        mean  (/ (reduce + ends) runs)
        sd    (Math/sqrt (/ (reduce + (map #(Math/pow (- % mean) 2) ends)) runs))
        r3    #(/ (Math/round (* 1000.0 %)) 1000.0)]
    {:runs runs :ticks ticks :every every
     :futures (mapv (fn [f] (mapv (fn [[t i h]] [t (r3 i) h]) f)) futures)
     :end {:mean (r3 mean) :spread (r3 sd) :low (r3 (apply min ends)) :high (r3 (apply max ends))}}))

(def sweeps
  "The settings a sweep can vary, with the values it tries by default."
  {:contact        [0.01 0.03 0.06 0.12 0.25 0.5]
   :mutation       [0.1 0.4 0.8 1.6 3.2]
   :virus-mutation [0.1 0.25 0.5 1 2 4]
   :fit-bits       [0 1 2 3 4]
   :recovery       [0.01 0.02 0.04 0.08 0.16]
   :virus-ttl      [5 15 30 60 120]
   :stress-mutation [0 1 2 4 8]
   :cycle-theft    [0 0.25 0.5 0.75 1]
   :slicer         [0 0.5 1 1.5 2]
   :graze          [0.01 0.02 0.03 0.04 0.05 0.07]})

(defn sweep
  "Where does this world tip? For each value of setting `param` (at most
  8 values; by default those in `sweeps`), run a forecast of a copy of
  the world with that value (fewer ticks and runs than usual unless
  asked) and keep how the futures end. The world itself isn't touched.
  -> {:param :runs :ticks :points [{:value :mean :spread :low :high}]
  :wildest value} (the value whose futures scatter most), or {:error ...}."
  [s param & {:keys [values runs ticks]}]
  (let [k (keyword (name (or param "")))]
    (if-not (contains? sweeps k)
      {:error (str "can't sweep " (pr-str param) "; try one of " (pr-str (sort (map name (keys sweeps)))))}
      (let [vs     (->> (or (seq values) (sweeps k))
                        (filter #(and (number? %) (not (neg? %))))
                        distinct (take 8) vec)
            runs   (max 2 (min 8 (long (or runs 4))))
            ticks  (max 10 (min max-sandbox-ticks (long (or ticks 150))))
            points (mapv (fn [v]
                           (assoc (:end (forecast (assoc-in s [:params k] v) :runs runs :ticks ticks :every ticks))
                                  :value v))
                         vs)]
        (if (empty? points)
          {:error "give some non-negative numbers to try"}
          {:param (name k) :runs runs :ticks ticks :points points
           :wildest (:value (apply max-key :spread points))})))))

(defn sandbox
  "Try `genome` out on the bench, away from the world: a :host alone (with
  the world's numbers, food and macros, no viruses), or a :virus let
  loose among a copy of the world's hosts. Runs `ticks` (at most
  `max-sandbox-ticks`) and returns what happened, a row every tick:
  {:kind :ticks :columns [...] :rows [[tick hosts S I R latent viruses energy] ...]
   :proteins [...]}, or {:error ...}."
  [s kind genome ticks]
  (let [g (read-genome s genome)
        ticks (max 1 (min max-sandbox-ticks (long (or ticks 200))))]
    (cond
      (map? g) g
      (not (#{:host :virus} kind)) {:error "kind is :host or :virus"}
      :else
      (let [p  (merge (:params s) {:min-hosts 0 :spillover 1000000000})
            s0 (-> s
                   (assoc :params p :viruses {} :history [] :lineage {} :dead {} :quiet 0)
                   (cond-> (= kind :host) (assoc :hosts {})))
            s0 (if (= kind :host)
                 (add-organism s0 (new-host g))
                 (reduce add-organism s0 (repeatedly 5 #(new-virus g :ttl (:virus-ttl p)))))
            o  (read-organism s0 {:genome g})
            rows (loop [s s0 t 0 acc []]
                   (if (>= t ticks)
                     acc
                     (let [s (step s)
                           c (census-of s)]
                       (recur s (inc t) (conj acc [(:tick c) (:hosts c) (:S c) (:I c) (:R c) (:latent c) (:viruses c) (:energy c)])))))]
        {:kind kind :ticks ticks :columns ["tick" "hosts" "S" "I" "R" "latent" "viruses" "energy"]
         :rows rows :proteins (:proteins o)}))))

(defn- clan-of
  "Which of the duellists `genomes` a viral genome comes from: the one it's
  most alike, if it's at least half alike, else nil."
  [genomes g]
  (let [[k sim] (apply max-key second (for [[k a] genomes] [k (dna/similarity a g)]))]
    (when (>= sim 0.5) k)))

(defn duel
  "Let twenty of each of two viruses loose together among a copy of the
  world's robots (none of its free viruses) for `ticks` ticks, and score
  each by its free viruses plus the robots it's infecting, averaged over
  the second half. Descendants count for their ancestor while they're at
  least half alike. -> {:a score :b score}"
  [s ga gb ticks]
  (let [p  (merge (:params s) {:min-hosts 0 :spillover 1000000000})
        gs {:a (vec ga) :b (vec gb)}
        s0 (-> s
               (assoc :params p :viruses {} :history [] :lineage {} :dead {} :quiet 0)
               (as-> s (reduce add-organism s (concat (repeatedly 20 #(new-virus ga :ttl (:virus-ttl p)))
                                                      (repeatedly 20 #(new-virus gb :ttl (:virus-ttl p)))))))
        count-up (fn [s]
                   (frequencies (keep #(clan-of gs %)
                                      (concat (map :genome (vals (:viruses s)))
                                              (keep #(get-in % [:infection :genes]) (vals (:hosts s)))))))]
    (loop [s s0 t 0 acc []]
      (if (>= t ticks)
        (let [n (max 1 (count acc))
              mean (fn [k] (/ (Math/round (* 10.0 (/ (reduce + (map #(get % k 0) acc)) n))) 10.0))]
          {:a (mean :a) :b (mean :b)})
        (let [s (step s) t (inc t)]
          (recur s t (if (and (> t (quot ticks 2)) (zero? (mod t 10))) (conj acc (count-up s)) acc)))))))

(defn entrants
  "The tournament's usual entrants: the lab's classic viruses and the
  starters' worm."
  []
  (assoc modules/classic-genomes :worm (:worm modules/virus-genomes)))

(def max-entrants "The most viruses one tournament can have." 6)

(defn tournament-entrants
  "The entrants for a tournament in world state `s`: `entries` (name ->
  genome as `read-genome` takes it, or the id of a virus in `s`, so the
  strain going round can enter), plus the usual `entrants` unless
  `classics?` is false. -> {:entrants {name bytes}} or {:error ...}."
  [s entries classics?]
  (let [usual (if (false? classics?) {} (entrants))
        named (for [[k v] entries]
                (let [t (str/replace (str/trim (name k)) #"\s+" "-")
                      n (subs t 0 (min 24 (count t)))
                      id? (and (string? v) (re-matches #"v\d+" (str/trim v)))
                      g (if-let [v (and id? (get-in s [:viruses (str/trim v)]))]
                          (vec (:genome v))
                          (if id?
                            {:error (str "there's no virus " (str/trim v) " in this world now (viruses don't last long: "
                                         "give its genome, as `strains` lists it)")}
                            (read-genome s v)))]
                  [n g]))
        bad   (first (for [[n g] named
                           :let [why (cond (str/blank? n) "every entrant needs a name"
                                           (contains? usual (keyword n)) (str n " is already a classic entrant; pick another name")
                                           (map? g) (str n ": " (:error g))
                                           (empty? g) (str n ": the genome is empty")
                                           (> (count g) dna/max-virus-bytes) (str n ": a virus is at most " dna/max-virus-bytes " bytes")
                                           (not (dna/byte-genome? g)) (str n ": that genome can't be read"))]
                           :when why]
                       why))
        all   (merge usual (into {} (for [[n g] named] [(keyword n) (vec g)])))]
    (cond
      bad {:error bad}
      (not= (count named) (count (distinct (map first named)))) {:error "two entrants have the same name"}
      (< (count all) 2) {:error "a tournament needs at least two entrants"}
      (> (count all) max-entrants)
      {:error (str "a tournament has at most " max-entrants " entrants"
                   (when-not (false? classics?) (str ", and the " (count usual) " classics take up " (count usual)
                                                     " of them unless classics is false")))}
      :else {:entrants all})))

(defn standings
  "A tournament's result as a table, best first: each entrant's wins,
  draws and losses, and points (2 a win, 1 a draw)."
  [{:keys [names games]}]
  (->> names
       (map (fn [n]
              (let [mine (filter #(#{(:a %) (:b %)} n) games)
                    w (count (filter #(= n (:winner %)) mine))
                    d (count (filter #(nil? (:winner %)) mine))]
                {:name n :wins w :draws d :losses (- (count mine) w d) :points (+ (* 2 w) d)})))
       (sort-by (juxt (comp - :points) (comp - :wins)))
       vec))

(defn tournament
  "Every pair of the named viruses `entrants` ({name genome}) duels in
  this world, `runs` times each (default 2), for `ticks` ticks (default
  300, at most `max-sandbox-ticks`). A pair is won when one side scores
  at least 1 and more than half again what the other does; otherwise it's
  a draw.
  -> {:names [...] :ticks :runs :games [{:a :b :a-score :b-score :winner}]}"
  [s entrants & {:keys [runs ticks]}]
  (let [runs  (max 1 (min 4 (long (or runs 2))))
        ticks (max 20 (min max-sandbox-ticks (long (or ticks 300))))
        names (vec (keys entrants))
        pairs (for [[i a] (map-indexed vector names) b (drop (inc i) names)] [a b])
        play  (fn [[a b]]
                (let [rs (repeatedly runs #(duel s (entrants a) (entrants b) ticks))
                      sa (/ (Math/round (* 10.0 (reduce + (map :a rs)))) 10.0)
                      sb (/ (Math/round (* 10.0 (reduce + (map :b rs)))) 10.0)]
                  {:a a :b b :a-score sa :b-score sb
                   :winner (cond (and (>= sa 1) (> sa (* 1.5 sb))) a
                                 (and (>= sb 1) (> sb (* 1.5 sa))) b)}))]
    {:names names :ticks ticks :runs runs :games (vec (pmap play pairs))}))

(defn cull!
  "Take an organism out of the world. Returns true if it was there."
  [w id]
  (let [[old] (alter-vals! w
                          (fn [s]
                            (if-let [o (or (get-in s [:hosts id]) (get-in s [:viruses id]))]
                              (-> s (update :hosts dissoc id) (update :viruses dissoc id) (bury o "culled"))
                              s)))]
    (boolean (or (get-in old [:hosts id]) (get-in old [:viruses id])))))

(defn strains
  "The virus genomes going round, most common first: for each, how many
  free viruses carry it and how many hosts it's infecting now, at most
  `n` of them, plus how many distinct genomes there are in all. A strain
  marked :parasite can't make virions with its own genes."
  [s n]
  (let [free  (frequencies (map :genome (vals (:viruses s))))
        proteins-of (fn [g]
                      (or (some #(when (= g (:genome %)) (:proteins %)) (vals (:viruses s)))
                          (let [h (some #(when (= g (some-> % :infection :genes vec)) %) (vals (:hosts s)))]
                            (binding [dna/*code* (code s)]
                              (dna/proteins g (merge (macros s) (get-in h [:infection :macros])))))))
        inf   (frequencies (keep #(some-> % :infection :genes vec) (vals (:hosts s))))
        total (+ (reduce + (vals free)) (reduce + (vals inf)))
        rows  (->> (into (set (keys free)) (keys inf))
                   (map (fn [g] {:genome g :free (free g 0) :infecting (inf g 0)}))
                   (sort-by (fn [{:keys [free infecting]}] (- (+ free infecting)))))]
    {:distinct (count rows)
     :viruses  (reduce + (vals free))
     :infected (reduce + (vals inf))
     :strains  (mapv (fn [{:keys [free infecting genome] :as r}]
                       (assoc r
                              :parasite (not (lab/replicator? (proteins-of genome)))
                              :share (if (zero? total) 0.0
                                           (/ (Math/round (* 1000.0 (/ (+ free infecting) total))) 1000.0))))
                     (take n rows))}))

(defn vaccinate!
  "Give a share (0-1) of the hosts a memory of `genome` (a virus's genome,
  in any form `read-genome` takes, or a virus's id), as if they'd had it.
  With :leaky? true it's a leaky patch instead: the virus still gets in
  and copies itself, but making virions no longer costs the host energy,
  so it doesn't crash. Returns how many."
  [w genome-or-id share & {:keys [leaky?]}]
  (let [s (state w)
        g (or (when (string? genome-or-id) (get-in s [:viruses genome-or-id :genome]))
              (read-genome s genome-or-id))
        n (volatile! 0)]
    (if (map? g)
      {:error (str "give a virus's id, or a genome: " (:error g))}
      (do (alter! w
                 (fn [s]
                   (update s :hosts
                           (fn [hs]
                             (into {} (for [[id h] hs]
                                        [id (if (< (rand) share)
                                              (do (vswap! n inc)
                                                  (update h (if leaky? :patches :memory)
                                                          #(vec (take-last (get-in s [:params :memory])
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
    (alter! w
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
                    (not (dna/byte-genome? (dna/as-bytes (vec (:genome o)) (macros s))))
                    (do (vswap! res update :refused conj "its genome can't be read") s)
                    (or (get-in s [:hosts id]) (get-in s [:viruses id])) s
                    (>= (count (get s k)) (if (= kind :host) (:max-hosts p) (:max-viruses p)))
                    (do (vswap! res update :refused conj "the world is full") s)
                    :else
                    (let [fac (when (string? (:faction o)) (subs (:faction o) 0 (min 24 (count (:faction o)))))
                          entry (when (string? (:entry o)) (:entry o))
                          raid? (true? (:raid o))
                          g   (dna/as-bytes (vec (:genome o)) (macros s))
                          g   (if (map? g) [] g)
                          vg  (some-> (:infection o) :genes vec (dna/as-bytes (macros s)))
                          inf (when-let [i (:infection o)]
                                (when (and (= kind :host) (dna/byte-genome? vg) (dna/find-segment g vg))
                                  (assoc i :genes vg :since (:tick s))))
                          o   (if (= kind :host)
                                (cond-> (new-host g :parent (:parent o) :hue (:hue o)
                                                  :energy (max (if raid? (get-in contest/config [:raid :meal]) 4.0)
                                                               (min (:divide-at p) (double (or (:energy o) 12)))))
                                  inf (assoc :state :I :infection inf)
                                  ;; A robot keeps its name through a portal,
                                  (names/name? (:name o)) (assoc :name (:name o))
                                  ;; and its line, if an agent founded one.
                                  (string? (:line o)) (assoc :line (subs (:line o) 0 (min max-line (count (:line o))))
                                                             :line-gen (if (and (int? (:line-gen o)) (<= 0 (:line-gen o) 64))
                                                                         (:line-gen o) 64)))
                                (new-virus g :parent (:parent o) :hue (:hue o) :ttl (:virus-ttl p)
                                           :macros (clean-macros (:macros o))))
                          o   (cond-> o
                                (seq (:memory o)) (assoc :memory (into [] (comp (map #(dna/as-bytes % (macros s)))
                                                                                (filter dna/byte-genome?))
                                                                       (:memory o))))]
                      (vswap! res update :arrived conj id)
                      (add-organism s (cond-> (assoc o :id id :via portal-id)
                                        (and fac (= kind :host)) (assoc :faction fac)
                                        (and entry (= kind :host)) (assoc :entry entry)
                                        ;; A raider makes for the Command Deck on the
                                        ;; station, or the Replicator on a rival planet,
                                        ;; fighting on the way (gensymbiosis.battle/raid-goal).
                                        (and raid? (= kind :host)) (assoc :order {:mode :swarm :to (battle/raid-goal s)})))))))
              s
              (take 32 organisms))))
    @res))

(defn- upgrade
  "An organism saved earlier, with its genome (and the viral genes in it,
  and its memories) as bytes, read again."
  [s o]
  (let [as-b (fn [g] (let [b (dna/as-bytes (vec g) (macros s))] (when (dna/byte-genome? b) b)))
        g    (or (as-b (:genome o)) (rand-nth (if (= :host (:kind o)) seed-hosts seed-viruses)))
        vg   (some-> o :infection :genes as-b)]
    (read-organism s (cond-> (assoc o :genome g)
                       (and (= :host (:kind o)) (not (names/name? (:name o)))) (assoc :name (names/robot-name g))
                       (:memory o) (update :memory #(vec (keep as-b %)))
                       (:infection o) (assoc-in [:infection :genes] (or vg []))
                       (and (:infection o) (not (and vg (dna/find-segment g vg))))
                       (-> (dissoc :infection) (assoc :state :S))))))

(defn restore!
  "Put back a world saved earlier. Genomes saved before bytes are
  translated back into bytes."
  [w saved]
  (when (and (map? saved) (map? (:hosts saved)) (map? (:viruses saved)))
    (alter! w
           (fn [s]
             (let [s' (merge (seeded) saved
                             {:params (merge default-params (select-keys (:params saved) param-keys))
                              :macros (or (:macros saved) dna/default-macros)}
                             (select-keys s [:food :faction]))]
               (-> s'
                   (update :hosts update-vals #(cond-> (express-timers s' (upgrade s' %))
                                                 (nil? (:faction %)) (assoc :faction (:faction s' "home"))))
                   (update :viruses update-vals #(upgrade s' %))))))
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
    (-> (select-keys s [:tick :next :id-stride :params :quiet :macros :dreams :shed :builds :next-build])
        ;; Pilots don't outlast a restart: their robots go back to their own ways.
        (assoc :hosts (update-vals (:hosts s) #(cond-> (dissoc % :proteins :traits :expressing :pilot)
                                                  (get-in % [:order :pilot?]) (dissoc :order)))
               :viruses (update-vals (:viruses s) #(dissoc % :proteins :traits)))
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

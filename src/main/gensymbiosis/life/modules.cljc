(ns gensymbiosis.life.modules
  "Hand-written genes, and the starter genomes built from them, so the
  world starts alive. Written in the assembly of gensymbiosis.life.dna;
  `host-genomes` and `virus-genomes` are the bytes.

  Host modules:
    eat        enzymes that turn raw numbers into food
    reproduce  a program that divides once there's energy for it
    move       a program that hurries to the food after a lean tick
    chassis    body parts and the receptors viruses bind to
    antivirus  a signature that neutralises a matching virus
  Virus modules:
    coat       binds a host receptor (no coat binds hosts with none)
    replicate  makes virions out of the host
    integrase  writes the virus into the host for good: it isn't cut out
               when the host recovers, and children inherit it

  The satellite is a parasite of parasites, like Tierra's: it has a coat
  and nothing else, so it can only be copied out of a host whose own
  firmware makes virions, such as one carrying the rootkit."
  (:require [gensymbiosis.life.dna :as dna]))

;; ---------------------------------------------------------------------------
;; Host modules

(def eat
  {:plus-five '(gene (map (+ 5)))
   :shift     '(gene (filter (> 3)) (map (+ 6)))
   :fold      '(gene (map (mod 15)) (map (+ 2)))})

(defn reproduce
  "Divide once energy is at least `at`."
  [at]
  (list 'gene '(ld energy) (list 'cmpi at) '(blt 2) '(ldi 1) '(st divide)))

(def move
  "After a tick with fewer than 3 numbers of food, move: get to the food
  first next time, for a little energy."
  '(gene (ld food) (cmpi 3) (bge 2) (ldi 1) (st move)))

(defn chassis [receptors & parts]
  (concat ['gene] (map #(list 'part %) parts) (map #(list 'receptor %) receptors)))

;; ---------------------------------------------------------------------------
;; Virus modules

(defn coat [site] (list 'gene (list 'coat site)))

(def replicate-tag
  "Shed a virion after every odd number the host eats."
  '(gene (tag odd? :virion)))

(defn replicate-program
  "Shed a virion each tick the host has at least `at` energy."
  [at]
  (list 'gene '(ld energy) (list 'cmpi at) '(blt 2) '(ldi 1) '(st shed)))

(def integrase '(gene (integrase)))

(defn timed-replicate
  "Like replicate-program, but only during a window every `period` x 16
  ticks: a virus that mostly sleeps."
  [period jitter at]
  (list 'gene (list 'timer period jitter)
        '(ld energy) (list 'cmpi at) '(blt 2) '(ldi 1) '(st shed)))

(defn wake
  "A gene that makes virions only during a window every `period` x 16
  ticks: in a provirus, that's when it wakes up."
  [period jitter]
  (list 'gene (list 'timer period jitter) '(tag zero? :virion)))

(defn hibernate
  "During a window every `period` x 16 ticks, rest (eat nothing, burn
  half) whenever the last meal was poor. With no jitter a whole lineage
  keeps the same season."
  [period jitter]
  (list 'gene (list 'timer period jitter) '(ld food) '(cmpi 2) '(bge 2) '(ldi 1) '(st rest)))

;; A virus's own macro: it brings it, so the ribosome of any host it gets
;; into can read the one byte that stands for it.
(def burst
  {:name 'burst
   :doc "a gene that tags every positive number a virion"
   ;; start (tag pos? :virion) stop
   :bytes [4 112 2 12]})

(def virus-macros
  "Macros each starter virus carries, by slot (byte - 240)."
  {:phage {10 burst}})

;; ---------------------------------------------------------------------------
;; Starter genomes

(def virus-asm
  {:worm    [(coat 3) replicate-tag]
   :rootkit [(coat 5) integrase (replicate-program 12) (wake 8 4)]
   :phage   [(coat 1) '(bytes 250)]
   :satellite [(coat 5)]})

(def virus-genomes
  (update-vals virus-asm dna/assemble))

;; Classics for the lab bench, named after Core War warriors, though what
;; they do comes from biology: three ways for a virus to live off a robot
;; other than the starters' ways.
(def classics
  {:imp    {:doc "Greedy: every positive number its host eats becomes a virion, where the worm takes only the odd ones."
            :asm [(coat 2) '(gene (tag pos? :virion))]}
   :dwarf  {:doc "A castrator: if it lands after its host's own divide program it stops the host dividing, so the energy goes into virions instead of children. Landing first, it does nothing."
            :asm [(coat 3) replicate-tag '(gene (ldi 0) (st divide))]}
   :gemini {:doc "A hitchhiker: it never sheds, but writes itself into its host's genome and rides down to the host's children, waking now and then."
            :asm [(coat 4) integrase]}})

(def classic-genomes
  (update-vals classics (comp dna/assemble :asm)))

(def worm-signature
  "Three bytes of the worm's replicate gene."
  (let [g (:worm virus-genomes)
        i (dna/find-segment g (dna/assemble [replicate-tag]))]
    (subvec g (inc i) (+ i 4))))

(def host-asm
  {:tinker  [(:plus-five eat) '(macro reproduce 22) move (chassis [3] :wheel :arm)]
   :drifter [(:shift eat) (reproduce 22) (chassis [5] :legs :antenna) (hibernate 24 0)]
   :warden  [(:fold eat) '(macro reproduce 24) (chassis [3 5] :tread :dish)
             (list 'gene (cons 'signature worm-signature))]})

(def host-genomes
  (update-vals host-asm dna/assemble))

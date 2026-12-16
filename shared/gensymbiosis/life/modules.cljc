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
               when the host recovers, and children inherit it"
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

;; ---------------------------------------------------------------------------
;; Starter genomes

(def virus-asm
  {:worm    [(coat 3) replicate-tag]
   :rootkit [(coat 5) integrase (replicate-program 12)]})

(def virus-genomes
  (update-vals virus-asm dna/assemble))

(def worm-signature
  "Three bytes of the worm's replicate gene."
  (let [g (:worm virus-genomes)
        i (dna/find-segment g (dna/assemble [replicate-tag]))]
    (subvec g (inc i) (+ i 4))))

(def host-asm
  {:tinker  [(:plus-five eat) '(macro reproduce 22) move (chassis [3] :wheel :arm)]
   :drifter [(:shift eat) (reproduce 22) (chassis [5] :legs :antenna)]
   :warden  [(:fold eat) '(macro reproduce 24) (chassis [3 5] :tread :dish)
             (list 'gene (cons 'signature worm-signature))]})

(def host-genomes
  (update-vals host-asm dna/assemble))

(ns gensymbiosis.life.cpu
  "The tiny CPU every robot carries, for its program proteins.

  A program is a vector of instructions (made by the ribosome, see
  gensymbiosis.life.dna). Each tick the robot's programs run in turn, each
  from its first instruction with the accumulator at 0, until they end or
  the tick's budget of steps runs out. Memory is sixteen addresses, mapped
  onto the robot:

    energy food age infected viruses clock crowd random   sensors (read)
    eat move divide shed rest                             motors (write)
    m0 m1 m2                                              memory, kept between ticks

  Values are bytes (0 to 255) and arithmetic wraps. The instructions:

    (ld a) (st a)          accumulator from or to address a
    (ldi n)                accumulator = n
    (add a) (sub a)        accumulator plus or minus what's at a
    (addi n) (subi n)      ... plus or minus n
    (cmpi n)               compare the accumulator with n, for the branches
    (blt k) (bge k) (beq k) skip the next k instructions if it was less,
                           greater or equal, or equal
    (jmp d)                jump d instructions on (d from -8 to 7; 0 is the next)
    (mark k) (seek k)      a label, and a jump to just after the next (mark k)
                           on, wrapping round to the start; with no such mark
                           seek does nothing. Only in worlds with the marker
                           code (dna/codes), which reads two spare bytes so
                           (Tierra's template addressing): a jump by label
                           still lands right after bytes are put in or taken out.
    (rnd)                  accumulator = a random byte
    (end)                  stop this program

  Writing to a sensor does nothing. What the motors mean is up to the world
  (gensymbiosis.world)."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]))

(def sensors '[energy food age infected viruses clock crowd random])
(def motors '[eat move divide shed rest])
(def ram '[m0 m1 m2])

(def default-budget 64)

(defn- b8 [x] (bit-and (long x) 255))

(defn- seek
  "The index just after the next (mark k) in `prog` after `pc`, wrapping,
  or nil."
  [prog pc k]
  (let [n (count prog)]
    (some (fn [i] (let [j (mod (+ pc 1 i) n)
                        [op x] (nth prog j)]
                    (when (and (= 'mark op) (= k x)) (inc j))))
          (range n))))

(defn run
  "Run `programs` against `mem` (a map from address to byte) with at most
  `budget` steps in all. -> {:mem mem' :steps n :spent? bool}"
  ([programs mem] (run programs mem default-budget))
  ([programs mem budget]
   (let [sensor? (set sensors)]
     (loop [[prog & more :as progs] (seq programs) mem mem steps 0]
       (if (or (nil? progs) (>= steps budget))
         {:mem mem :steps steps :spent? (>= steps budget)}
         (let [prog (vec prog)
               n    (count prog)
               [mem steps]
               (loop [pc 0 a 0 flag 0 mem mem steps steps]
                 (if (or (>= pc n) (neg? pc) (>= steps budget))
                   [mem steps]
                   (let [[op x] (nth prog pc)
                         steps  (inc steps)
                         at     (fn [k] (get mem k 0))
                         nxt    (inc pc)
                         skip   (fn [c] (if c (+ nxt (long x)) nxt))]
                     (case op
                       ld   (recur nxt (at x) flag mem steps)
                       ldi  (recur nxt (b8 x) flag mem steps)
                       st   (recur nxt a flag (if (sensor? x) mem (assoc mem x a)) steps)
                       add  (recur nxt (b8 (+ a (at x))) flag mem steps)
                       sub  (recur nxt (b8 (- a (at x))) flag mem steps)
                       addi (recur nxt (b8 (+ a x)) flag mem steps)
                       subi (recur nxt (b8 (- a x)) flag mem steps)
                       cmpi (recur nxt a (compare a x) mem steps)
                       blt  (recur (skip (neg? flag)) a flag mem steps)
                       bge  (recur (skip (not (neg? flag))) a flag mem steps)
                       beq  (recur (skip (zero? flag)) a flag mem steps)
                       jmp  (recur (+ nxt (long x)) a flag mem steps)
                       seek (recur (or (seek prog pc x) nxt) a flag mem steps)
                       rnd  (recur nxt (rand-int 256) flag mem steps)
                       end  [mem steps]
                       (recur nxt a flag mem steps)))))]
           (recur more mem steps)))))))

(ns gensymbiosis.life.rng
  "Where the world's luck comes from.

  The simulation calls these instead of clojure.core's rand, rand-int,
  rand-nth and shuffle (each namespace that uses them excludes the core
  ones and refers these). Normally *rng* is unbound and each one hands
  straight on to clojure.core, so the game stays as random as before.

  A test that wants the same luck every run wraps itself in
  (with-seed 42 f): inside it every draw comes from one generator seeded
  with 42, so the same ticks give the same world. The binding follows
  futures and core.async threads started inside it, but a world ticking
  on its own thread draws in whatever order the threads run, so only
  ticks driven one after another (world/tick!) repeat exactly.

  The generator is never kept in world state: that is saved as data, and
  a seeded run shouldn't change what a save looks like."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle]))

(def ^:dynamic *rng*
  "nil, or a function of no arguments that returns a double in [0, 1)."
  nil)

(defn generator
  "A seeded source of doubles in [0, 1), for binding *rng*. The JVM uses
  java.util.Random; ClojureScript has no seeded random of its own, so it
  uses mulberry32, a small 32-bit generator."
  [seed]
  #?(:clj  (let [r (java.util.Random. (long seed))] #(.nextDouble r))
     :cljs (let [a (volatile! (bit-or seed 0))]
             (fn []
               (vswap! a #(bit-or (+ % 0x6D2B79F5) 0))
               (let [t @a
                     t (js/Math.imul (bit-xor t (unsigned-bit-shift-right t 15)) (bit-or t 1))
                     t (bit-xor t (+ t (js/Math.imul (bit-xor t (unsigned-bit-shift-right t 7)) (bit-or t 61))))]
                 (/ (unsigned-bit-shift-right (bit-xor t (unsigned-bit-shift-right t 14)) 0)
                    4294967296))))))

(defn with-seed
  "Call f with every draw in this namespace coming from a generator seeded
  with seed. Works as a clojure.test :each fixture: (partial with-seed 42)."
  [seed f]
  (binding [*rng* (generator seed)]
    (f)))

(defn rand
  "Like clojure.core/rand."
  ([] (if-let [r *rng*] (r) (clojure.core/rand)))
  ([n] (if-let [r *rng*] (* n (r)) (clojure.core/rand n))))

(defn rand-int
  "Like clojure.core/rand-int."
  [n]
  (if *rng* (int (rand n)) (clojure.core/rand-int n)))

(defn rand-nth
  "Like clojure.core/rand-nth."
  [coll]
  (if *rng* (nth coll (rand-int (count coll))) (clojure.core/rand-nth coll)))

(defn shuffle
  "Like clojure.core/shuffle: a vector of coll's items in a random order."
  [coll]
  (if *rng*
    (let [v (transient (vec coll))]
      (loop [v v i (dec (count v))]
        (if (pos? i)
          (let [j  (rand-int (inc i))
                vi (nth v i)]
            (recur (-> v (assoc! i (nth v j)) (assoc! j vi)) (dec i)))
          (persistent! v))))
    (clojure.core/shuffle coll)))

(ns gensymbiosis.ui.page.program
  "The page's program: a vector of cells of Clojure source, evaluated in
  order by SCI into one namespace. (Cells as data, and the known-good
  program, are in gensymbiosis.page.cells, shared with the server.)"
  (:require [datascript.core :as d]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.sprites :as sprites]
            [gensymbiosis.life.station :as station]
            [gensymbiosis.life.genes :as genes]
            [sci.core :as sci]))

(def parse cells/parse)
(def unparse cells/unparse)
(def known-good cells/known-good)

;; ---------------------------------------------------------------------------
;; SCI

(defn hsl
  "Hue 0-360, saturation and lightness 0-1 -> a colour number like 0xff8800."
  [h s l]
  (let [h (/ (mod h 360) 360)
        q (if (< l 0.5) (* l (+ 1 s)) (- (+ l s) (* l s)))
        p (- (* 2 l) q)
        channel (fn [t]
                  (let [t (cond (< t 0) (inc t) (> t 1) (dec t) :else t)]
                    (cond
                      (< t (/ 1 6)) (+ p (* (- q p) 6 t))
                      (< t 0.5)     q
                      (< t (/ 2 3)) (+ p (* (- q p) (- (/ 2 3) t) 6))
                      :else         p)))
        byte (fn [x] (js/Math.round (* 255 (max 0 (min 1 x)))))]
    (+ (* 65536 (byte (channel (+ h (/ 1 3)))))
       (* 256 (byte (channel h)))
       (byte (channel (- h (/ 1 3)))))))

(def datascript-ns
  {'q d/q 'pull d/pull 'pull-many d/pull-many 'entity d/entity
   'touch d/touch 'datoms d/datoms 'entid d/entid
   'db-with d/db-with 'empty-db d/empty-db 'tempid d/tempid})

(defn- memo-bounded
  "Memoize `f`, forgetting everything once it holds `n` answers."
  [f n]
  (let [cache (atom {})]
    (fn [& args]
      (let [c @cache]
        (if (contains? c args)
          (get c args)
          (let [v (apply f args)]
            (swap! cache #(assoc (if (>= (count %) n) {} %) args v))
            v))))))

(def sprite-of (memo-bounded sprites/of 600))
(def rig-of (memo-bounded sprites/rig-of 600))
(def backdrop-of (memo-bounded sprites/backdrop 8))

(def life-ns
  "The server's genome code, for the page to use on the organisms that
  come out of its portals: their genomes are bytes (gensymbiosis.life.dna),
  read into proteins; express runs enzymes (gensymbiosis.life.genes)."
  {'translate dna/translate 'proteins dna/proteins 'traits dna/traits
   'listing dna/listing 'disassemble dna/disassemble 'assemble dna/assemble
   'hex dna/hex 'boundaries dna/boundaries 'orfs dna/orfs
   'mutate dna/mutate 'crossover dna/crossover 'similarity dna/similarity
   'splice dna/splice 'excise dna/excise 'express genes/express
   'random-gene genes/random-gene 'dud? genes/dud? 'describe genes/describe
   'sprite sprite-of 'rig rig-of 'backdrop backdrop-of 'palette sprites/palette
   'walkable? station/walkable? 'path station/path 'random-spot station/random-spot
   'room-at station/room-at})

(def page-names
  "Every helper the engine puts in `page`. A context made without the
  engine (in tests, say) gets do-nothing stand-ins, so a program that
  mentions them still evaluates."
  '[db transact! settings set-setting! cells cell set-cell! log! send! report!
    every! stop! stop-all! read compile census environments])

(defn- stand-ins []
  (into {} (for [n page-names] [n (fn [& _] nil)])))

(defn context
  "A fresh SCI context for a program: plain Clojure, datascript.core as
  `d`, JavaScript's Math, `hsl`, the gene code as `life`, and `page-ns`
  (the engine's helpers for reaching the page and the server) as `page`."
  ([] (context {}))
  ([page-ns]
   (sci/init {:namespaces {'datascript.core datascript-ns
                           'gensymbiosis.page (merge (stand-ins) page-ns)
                           'gensymbiosis.life life-ns
                           'user            {'hsl hsl}}
              :aliases    {'d 'datascript.core
                           'page 'gensymbiosis.page
                           'life 'gensymbiosis.life}
              :classes    {'Math js/Math}})))

(defn describe-error [e]
  (let [{:keys [line column]} (ex-data e)
        msg (or (ex-message e) (str e))]
    (str (when line (str "line " line (when column (str ":" column)) ": ")) msg)))

(def hooks
  "The names the page looks for."
  '[schema controls background setup step draw tap emerge])

(defn- lookup [ctx sym]
  (when-let [v (sci/eval-string* ctx (str "(resolve '" sym ")"))]
    (deref v)))

(defn snapshot
  "The hooks `ctx` defines now, {:step f ...}."
  [ctx]
  (into {} (for [h hooks
                 :let [v (lookup ctx h)]
                 :when (some? v)]
             [(keyword h) v])))

(defn evaluate
  "Evaluate every cell in a fresh context. Returns
  {:values {:step f ...}   the hooks the program defines
   :owners {:step id ...}  which cell last defined each hook
   :errors {id msg ...}    cells that failed to evaluate (the rest still run)
   :ctx    ctx}            the context, for evaluating more code later"
  ([cells] (evaluate cells {}))
  ([cells page-ns]
  (let [ctx (context page-ns)]
    (reduce (fn [acc {:keys [id source]}]
              (let [before (snapshot ctx)
                    error  (try
                             (sci/eval-string* ctx source)
                             nil
                             (catch :default e (describe-error e)))
                    after  (snapshot ctx)
                    owned  (for [[k v] after :when (not (identical? v (get before k)))] k)]
                (cond-> (assoc acc :values after)
                  (seq owned) (update :owners merge (zipmap owned (repeat id)))
                  error       (assoc-in [:errors id] error))))
            {:values {} :owners {} :errors {} :ctx ctx}
            cells))))

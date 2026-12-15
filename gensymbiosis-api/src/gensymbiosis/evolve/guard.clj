(ns gensymbiosis.evolve.guard
  "Reading and checking code that arrives from outside (API callers, agents).

  This is a guard rail, NOT a sandbox. It rejects the obvious ways out of
  'pure data in, data out' (Java interop, eval, I/O, defs, vars, refs) by
  allowlisting symbols before anything is compiled. It does not stop a form
  from looping forever or allocating until the heap is gone, and a clever
  enough form may find a hole. Only run it where that is acceptable."
  (:require [clojure.set]
            [clojure.string]
            [clojure.walk :as walk])
  (:import [clojure.lang Compiler LispReader$ReaderException]
           [java.io PushbackReader StringReader]))

;; Special forms that can't escape on their own. Everything else in
;; Compiler/specials (def, var, set!, new, ., monitor-enter, deftype*,
;; reify*, import*, ...) is rejected.
(def allowed-specials
  '#{if do let* letfn* loop* recur fn* quote throw try catch finally case* &})

(def allowed-core
  "Vars from clojure.core that evolved code may refer to: pure functions on
  data plus the macros that only expand into them."
  '#{;; macros
     fn let letfn loop when when-not when-let when-some when-first if-let if-not
     if-some cond condp case and or -> ->> as-> cond-> cond->> some-> some->>
     doseq dotimes for comment assert
     ;; predicates and comparison
     = not= == < > <= >= not identical? compare nil? some? true? false? boolean?
     zero? pos? neg? even? odd? number? integer? int? pos-int? neg-int? nat-int?
     double? ratio? decimal? string? keyword? symbol? map? vector? list? set?
     seq? coll? sequential? associative? sorted? counted? empty? fn? ifn?
     contains? every? not-every? not-any? some distinct? uuid? inst? NaN? infinite?
     ;; numbers
     + - * / inc dec quot rem mod max min abs rand rand-int
     parse-long parse-double parse-boolean parse-uuid
     ;; strings and text
     str subs format name namespace keyword symbol
     re-find re-matches re-seq re-pattern
     pr-str prn-str print-str
     ;; collections
     list list* vector vec hash-map array-map sorted-map hash-set set sorted-set
     get get-in assoc assoc-in dissoc update update-in merge merge-with
     select-keys keys vals key val find zipmap frequencies group-by
     update-keys update-vals conj disj into empty not-empty count
     first second last butlast rest next nfirst nnext ffirst fnext
     cons concat seq rseq reverse sort sort-by shuffle
     take take-while take-last drop drop-while drop-last nth nthrest nthnext
     map mapv map-indexed mapcat filter filterv remove keep keep-indexed
     reduce reduce-kv reductions transduce sequence eduction completing
     partition partition-all partition-by split-at split-with
     interleave interpose distinct dedupe flatten range repeat cycle
     peek pop subvec replace some-fn every-pred
     ;; functions
     identity constantly comp partial complement juxt apply fnil memoize
     ;; errors
     ex-info ex-message ex-data})

(def allowed-qualified
  "Namespaces whose public vars are all fine to call."
  '#{clojure.string clojure.set})

(defn- allowed-var? [^clojure.lang.Var v]
  (let [ns-name (ns-name (.ns v))
        sym     (.sym v)]
    (or (and (= 'clojure.core ns-name) (contains? allowed-core sym))
        (contains? allowed-qualified ns-name))))

(defn- interop-symbol? [sym]
  (let [n (name sym)]
    (or (and (> (count n) 1) (clojure.string/starts-with? n "."))
        (and (> (count n) 1) (clojure.string/ends-with? n "."))
        (= ".." n))))

(defn- symbol-problem
  "nil if `sym` is acceptable in `ns`, otherwise a string saying why not."
  [ns sym]
  (cond
    (contains? Compiler/specials sym)
    (when-not (contains? allowed-specials sym)
      (str "special form not allowed: " sym))

    (interop-symbol? sym)
    (str "Java interop not allowed: " sym)

    :else
    (let [resolved (try (ns-resolve ns sym) (catch Exception _ ::unresolvable))]
      (cond
        (= ::unresolvable resolved) (str "cannot resolve: " sym)
        (class? resolved)           (str "Java classes not allowed: " sym)
        (var? resolved)             (when-not (allowed-var? resolved)
                                      (str "not on the allowlist: " sym))
        (namespace sym)             (str "cannot resolve: " sym)
        ;; Unqualified and unresolved: a local binding (or a typo, which the
        ;; compiler will report).
        :else                       nil))))

(defn check
  "Return a sorted vector of problems with `form` when evaluated in `ns`.
  Empty means it passed."
  [ns form]
  (let [problems (volatile! #{})]
    (walk/postwalk (fn [x]
                     (when (symbol? x)
                       (when-let [p (symbol-problem ns x)]
                         (vswap! problems conj p)))
                     x)
                   form)
    (vec (sort @problems))))

(defn read-one
  "Read exactly one form from `source` with *read-eval* off. Returns
  {:form f} or {:error msg}."
  [ns ^String source]
  (try
    (binding [*ns* ns
              *read-eval* false
              *default-data-reader-fn* nil]
      (let [r    (PushbackReader. (StringReader. source))
            form (read {:eof ::eof} r)
            more (read {:eof ::eof} r)]
        (cond
          (= ::eof form) {:error "source is empty"}
          (not= ::eof more) {:error "source must contain exactly one form"}
          :else {:form form})))
    (catch LispReader$ReaderException e
      {:error (str "read error: " (ex-message (or (ex-cause e) e)))})
    (catch Exception e
      {:error (str "read error: " (ex-message e))})))

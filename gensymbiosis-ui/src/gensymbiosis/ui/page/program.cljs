(ns gensymbiosis.ui.page.program
  "The page's program: a vector of cells of Clojure source, evaluated in
  order by SCI into one namespace.

  A cell is {:id \"step\" :source \"(defn step ...)\"}. The program is
  plain data, so it can be saved, sent over the wire, diffed and reset. In
  the source text a cell starts with a line `;; == id ==`."
  (:require [clojure.string :as str]
            [datascript.core :as d]
            [sci.core :as sci]
            [shadow.resource :as rc]))

(def known-good-text (rc/inline "./known_good.sci"))

(def header-re #"^;; == ([a-z][a-z0-9-]*) ==\s*$")

(defn parse
  "Program text -> [{:id :source} ...]. Text before the first header is
  dropped."
  [text]
  (->> (str/split-lines text)
       (reduce (fn [cells line]
                 (if-let [[_ id] (re-matches header-re line)]
                   (conj cells {:id id :lines []})
                   (if (seq cells)
                     (update-in cells [(dec (count cells)) :lines] conj line)
                     cells)))
               [])
       (mapv (fn [{:keys [id lines]}]
               {:id id :source (str/trim (str/join "\n" lines))}))))

(defn unparse
  "[{:id :source} ...] -> program text."
  [cells]
  (str/join "\n\n" (for [{:keys [id source]} cells]
                     (str ";; == " id " ==\n" source))))

(def known-good (parse known-good-text))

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

(defn context
  "A fresh SCI context for a program: plain Clojure, datascript.core as
  `d`, JavaScript's Math, and `hsl`."
  []
  (sci/init {:namespaces {'datascript.core datascript-ns
                          'user            {'hsl hsl}}
             :aliases    {'d 'datascript.core}
             :classes    {'Math js/Math}}))

(defn describe-error [e]
  (let [{:keys [line column]} (ex-data e)
        msg (or (ex-message e) (str e))]
    (str (when line (str "line " line (when column (str ":" column)) ": ")) msg)))

(def hooks
  "The names the page looks for."
  '[schema controls background setup step draw tap])

(defn- lookup [ctx sym]
  (when-let [v (sci/eval-string* ctx (str "(resolve '" sym ")"))]
    (deref v)))

(defn- snapshot [ctx]
  (into {} (for [h hooks
                 :let [v (lookup ctx h)]
                 :when (some? v)]
             [(keyword h) v])))

(defn evaluate
  "Evaluate every cell in a fresh context. Returns
  {:values {:step f ...}   the hooks the program defines
   :owners {:step id ...}  which cell last defined each hook
   :errors {id msg ...}}   cells that failed to evaluate (the rest still run)"
  [cells]
  (let [ctx (context)]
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
            {:values {} :owners {} :errors {}}
            cells)))

(ns gensymbiosis.page.cells
  "The canvas page's program as data, shared by the browser and the server.

  A program is a vector of cells, {:id \"step\" :source \"(defn step ...)\"}.
  In text, each cell starts with a line `;; == id ==`. The known-good
  program lives next to this file, so the page and the server start from
  the same one."
  (:require [clojure.string :as str]
            #?(:clj [clojure.java.io :as io])
            #?(:cljs [shadow.resource :as rc])))

(def known-good-text
  #?(:clj  (slurp (io/resource "gensymbiosis/page/known_good.sci"))
     :cljs (rc/inline "./known_good.sci")))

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

(def max-cells 64)
(def max-chars 200000)

(defn problem
  "Why `cells` isn't a program, or nil if it is one."
  [cells]
  (cond
    (not (vector? cells)) "a program is a vector of cells"
    (> (count cells) max-cells) (str "at most " max-cells " cells")
    (not (every? #(and (map? %)
                       (string? (:id %)) (re-matches #"[a-z][a-z0-9-]{0,40}" (:id %))
                       (string? (:source %)))
                 cells))
    "each cell is {:id \"lower-case-id\" :source \"...\"}"
    (not= (count cells) (count (set (map :id cells)))) "cell ids must be different"
    (> (reduce + (map (comp count :source) cells)) max-chars) (str "at most " max-chars " characters in all")
    :else nil))

(defn set-cell
  "`cells` with cell `id` set to `source`, added at the end if it's new."
  [cells id source]
  (if (some #(= id (:id %)) cells)
    (mapv #(if (= id (:id %)) (assoc % :source source) %) cells)
    (conj (vec cells) {:id id :source source})))

(defn cell
  "The source of cell `id`, or nil."
  [cells id]
  (some #(when (= id (:id %)) (:source %)) cells))

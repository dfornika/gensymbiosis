(ns gensymbiosis.cells.levers
  "Coarse levers on a side's 3×3 matrix. Each lever is a reading of the
  matrix (so it always shows where the matrix stands, drift included) and
  a setter that moves the matrix until the reading matches, changing as
  little else as it can:
  - row i: how much type i is drawn to everyone (the row's mean);
  - column j: how much everyone is drawn to type j (the column's mean);
  - self i: how much type i likes its own kind (one square of the
    diagonal);
  - cohesion: how much more each type likes its own kind than the others
    (diagonal minus the rest), with the overall pull unchanged;
  - spread: how much everyone keeps apart (minus the mean of everything);
  - chase: how lopsided the pulls are round the cycle 1→2→3→1, which makes
    groups move (each type chases the next and flees the one before)."
  (:require [gensymbiosis.cells.sim :as sim]))

(def size 3)

(defn- mean [xs] (/ (reduce + xs) (count xs)))
(defn- cells [] (for [i (range size) j (range size)] [i j]))
(defn- nxt [i] (mod (inc i) size))

(defn read-lever
  "The value of `lever` ([:row i], [:col j], [:self i], [:cohesion],
  [:spread], [:chase] or [:cell i j]) in genome `g`."
  [g [kind a b]]
  (let [m (:within g)]
    (case kind
      :row      (mean (nth m a))
      :col      (mean (map #(nth % a) m))
      :self     (get-in m [a a])
      :cohesion (- (mean (map #(get-in m [% %]) (range size)))
                   (mean (for [[i j] (cells) :when (not= i j)] (get-in m [i j]))))
      :spread   (- (mean (for [[i j] (cells)] (get-in m [i j]))))
      :chase    (mean (map #(* 0.5 (- (get-in m [% (nxt %)]) (get-in m [(nxt %) %]))) (range size)))
      :cell     (get-in m [a b]))))

(defn set-lever
  "Genome `g` moved so that `lever` reads `v` (as near as the -1..1 range
  allows)."
  [g [kind a b :as lever] v]
  (let [d    (- v (read-lever g lever))
        add  (fn [g ij x] (update-in g (into [:within] ij) + x))
        each (fn [g pred x] (reduce (fn [g ij] (if (pred ij) (add g ij x) g)) g (cells)))]
    (sim/clamp-genome
     (case kind
       :row      (each g (fn [[i _]] (= i a)) d)
       :col      (each g (fn [[_ j]] (= j a)) d)
       :self     (add g [a a] d)
       ;; diagonal up by 2d/3 and the rest down by d/3: the gap grows by d
       ;; and the mean of all nine stays put
       :cohesion (-> g
                     (each (fn [[i j]] (= i j)) (* d (/ 2.0 3.0)))
                     (each (fn [[i j]] (not= i j)) (- (* d (/ 1.0 3.0)))))
       :spread   (each g (constantly true) (- d))
       :chase    (reduce (fn [g i] (-> g (add [i (nxt i)] d) (add [(nxt i) i] (- d))))
                         g (range size))
       :cell     (add g [a b] d)))))

(defn cost
  "Energy a change of `delta` on a lever costs: tiny changes are nearly
  free, big jumps cost more than their size."
  [cfg delta]
  (* (:cost-per-unit cfg) (Math/pow (Math/abs (double delta)) (:cost-power cfg))))

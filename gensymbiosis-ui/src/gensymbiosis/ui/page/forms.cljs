(ns gensymbiosis.ui.page.forms
  "Where the forms are in a piece of Clojure text, for evaluating one form
  at a time as CIDER does: the top-level form around the cursor (C-M-x)
  and the form that ends just before it (C-c C-e).

  This is a small reader of shape only: brackets, strings, comments,
  character literals and the prefixes (' ` ~ ~@ @ ^ #' #_ #? #) that stick
  to the form after them. It never fails; an unclosed bracket runs to the
  end of the text and a stray closing one is skipped.")

(def ^:private openers {\( \) \[ \] \{ \}})

(def ^:private closers #{\) \] \}})

(defn- space? [c]
  (or (= c \,) (and c (re-matches #"\s" c))))

(defn- token-end? [c]
  (or (nil? c) (space? c) (openers c) (closers c) (= c \") (= c \;)))

(defn- skip-blank
  "The first index at or after `i` that isn't whitespace or a comment."
  [s i]
  (loop [i i]
    (let [c (get s i)]
      (cond
        (nil? c) i
        (space? c) (recur (inc i))
        (= c \;) (let [nl (.indexOf s "\n" i)]
                   (if (neg? nl) (count s) (recur (inc nl))))
        :else i))))

(defn- string-end
  "The index just after the string whose opening quote is at `i`."
  [s i]
  (loop [j (inc i)]
    (let [c (get s j)]
      (cond
        (nil? c) j
        (= c \\) (recur (+ j 2))
        (= c \") (inc j)
        :else (recur (inc j))))))

(defn- token-from [s i]
  (loop [j i] (if (token-end? (get s j)) j (recur (inc j)))))

(declare read-form)

(defn- read-children
  "Forms from `i` until `close`; returns [children end closed?]."
  [s i close]
  (loop [i i kids []]
    (let [i (skip-blank s i)
          c (get s i)]
      (cond
        (nil? c) [kids i false]
        (= c close) [kids (inc i) true]
        (closers c) (recur (inc i) kids) ; the wrong closer: skip it
        :else (let [node (read-form s i)]
                (recur (:to node) (conj kids node)))))))

(defn- prefix-end
  "How far the prefix starting at `i` runs, or `i` if there is none."
  [s i]
  (let [c (get s i) d (get s (inc i))]
    (cond
      (and (= c \~) (= d \@)) (+ i 2)
      (#{\' \` \~ \@ \^} c) (inc i)
      (and (= c \#) (#{\' \_} d)) (+ i 2)
      (and (= c \#) (= d \?)) (if (= (get s (+ i 2)) \@) (+ i 3) (+ i 2))
      (and (= c \#) (#{\( \{ \"} d)) (inc i)
      :else i)))

(defn read-form
  "The form starting at `i` (not blank): {:from :to :children}, with
  :open? true on a bracket that never closes."
  [s i]
  (let [p (prefix-end s i)]
    (if (> p i)
      ;; A prefix sticks to the form after it.
      (let [j (skip-blank s p)]
        (if (or (nil? (get s j)) (closers (get s j)))
          {:from i :to p :children []}
          (let [inner (read-form s j)]
            {:from i :to (:to inner) :children [inner]})))
      (let [c (get s i)]
        (cond
          (openers c) (let [[kids end closed?] (read-children s (inc i) (openers c))]
                        (cond-> {:from i :to end :children kids}
                          (not closed?) (assoc :open? true)))
          (= c \") {:from i :to (string-end s i) :children []}
          (= c \\) {:from i :to (token-from s (+ i 2)) :children []}
          :else {:from i :to (max (inc i) (token-from s i)) :children []})))))

(defn top-level
  "Every top-level form in `s`, in order."
  [s]
  (loop [i 0 forms []]
    (let [i (skip-blank s i)
          c (get s i)]
      (cond
        (nil? c) forms
        (closers c) (recur (inc i) forms)
        :else (let [node (read-form s i)]
                (recur (:to node) (conj forms node)))))))

(defn top-level-at
  "[from to] of the top-level form around `pos`: the one it is inside or
  touching, else the last one before it, else the first one after it.
  nil when there are no forms."
  [s pos]
  (let [forms (top-level s)]
    (when-let [f (or (first (filter #(<= (:from %) pos (:to %)) forms))
                     (last (filter #(<= (:to %) pos) forms))
                     (first forms))]
      [(:from f) (:to f)])))

(defn- blank-back
  "The index after the last non-blank character before `pos`."
  [s pos]
  (loop [i pos]
    (if (and (pos? i) (space? (get s (dec i)))) (recur (dec i)) i)))

(defn before
  "[from to] of the form that ends just before `pos` (skipping blanks), the
  outermost one if several end there, as CIDER's eval-last-sexp. nil when
  none does."
  [s pos]
  (let [end (blank-back s pos)]
    (loop [nodes (top-level s)]
      (when-let [n (first (filter #(and (< (:from %) end) (<= end (:to %))) nodes))]
        (if (and (= end (:to n)) (not (:open? n)))
          [(:from n) (:to n)]
          (recur (:children n)))))))

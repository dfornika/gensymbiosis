(ns gensymbiosis.ui.hiccup
  "Draws hiccup that arrived as JSON (from habitat-view) as React elements.

  The server's code decides what the page shows, so this is careful about
  what it lets through: a fixed set of tags and attributes, no raw HTML, no
  links, no scripts, and no styles that load anything. Event attributes
  carry data, not code: [:button {:on-click {:type \"inc\"}} \"+\"] sends
  {\"type\": \"inc\"} back to the server when clicked."
  (:require ["react" :as react]
            [clojure.string :as str]))

(def tags
  #{"div" "span" "p" "h1" "h2" "h3" "h4" "strong" "em" "small" "code" "pre"
    "ul" "ol" "li" "button" "label" "input" "br" "hr"
    "table" "thead" "tbody" "tr" "td" "th"
    "svg" "g" "rect" "circle" "ellipse" "line" "polyline" "polygon" "path" "text" "title"})

(def attrs
  "Allowed attribute names (as the view writes them) and their React names."
  {"class" "className" "title" "title" "disabled" "disabled" "placeholder" "placeholder"
   "type" "type" "min" "min" "max" "max" "step" "step" "colspan" "colSpan" "rowspan" "rowSpan"
   "x" "x" "y" "y" "width" "width" "height" "height" "r" "r" "cx" "cx" "cy" "cy" "rx" "rx" "ry" "ry"
   "x1" "x1" "y1" "y1" "x2" "x2" "y2" "y2" "d" "d" "points" "points"
   "fill" "fill" "stroke" "stroke" "stroke-width" "strokeWidth" "stroke-linecap" "strokeLinecap"
   "opacity" "opacity" "fill-opacity" "fillOpacity" "stroke-opacity" "strokeOpacity"
   "transform" "transform" "font-size" "fontSize" "font-family" "fontFamily" "font-weight" "fontWeight"
   "text-anchor" "textAnchor" "dominant-baseline" "dominantBaseline"
   "view-box" "viewBox" "viewBox" "viewBox"})

(def input-types #{"text" "number" "range" "checkbox"})

(defn camel [s]
  (str/replace s #"-([a-z])" (fn [[_ c]] (str/upper-case c))))

(defn- safe-value? [v]
  (or (number? v) (boolean? v)
      (and (string? v) (not (re-find #"(?i)url\s*\(|expression\s*\(|javascript:" v)))))

(defn- style [m]
  (when (map? m)
    (clj->js (into {} (for [[k v] m :when (and (string? k) (safe-value? v))]
                        [(camel k) v])))))

(defn- event-data
  "What an event attribute's value sends: maps as they are, anything else
  wrapped as {\"type\": value}."
  [v]
  (if (map? v) v {"type" v}))

(defn- props [tag m send!]
  (let [p (reduce-kv
           (fn [acc k v]
             (cond
               (= "style" k)
               (if-let [s (style v)] (assoc acc "style" s) acc)

               (= "on-click" k)
               (assoc acc "onClick" (fn [e]
                                      (.stopPropagation e)
                                      (send! (event-data v))))

               ;; Inputs report what was typed (or ticked) along with the event.
               (and (= "input" tag) (#{"on-change" "on-input"} k))
               (assoc acc "onChange" (fn [e]
                                       (let [t (.-target e)
                                             value (if (= "checkbox" (.-type t)) (.-checked t) (.-value t))]
                                         (send! (assoc (event-data v) "value" value)))))

               (and (= "input" tag) (= "value" k) (safe-value? v))
               (assoc acc "defaultValue" v)

               (and (= "type" k) (not (input-types v)))
               acc

               (and (contains? attrs k) (safe-value? v))
               (assoc acc (attrs k) v)

               :else acc))
           {}
           m)]
    (clj->js p)))

(declare children)

(defn element?
  "A vector that starts with a known tag. Any other list is a run of
  children (what `for` returns), even one that starts with a string."
  [node]
  (and (vector? node) (contains? tags (first node))))

(defn element
  "One hiccup node (decoded JSON: strings, numbers, vectors, maps) as a
  React node. `send!` gets the data of any event the node fires."
  [node send!]
  (cond
    (nil? node) nil
    (or (string? node) (number? node) (boolean? node)) (str node)
    (map? node) (js/JSON.stringify (clj->js node))

    (element? node)
    (let [[tag & more] node
          [m kids] (if (map? (first more)) [(first more) (rest more)] [{} more])]
      (apply react/createElement tag (props tag m send!) (children kids send!)))

    (sequential? node)
    (apply react/createElement react/Fragment nil (children node send!))

    :else (str node)))

(defn children
  "Hiccup children as a flat list of React nodes. Runs of children (what
  `for` returns) are spliced in, so React needs no keys."
  [nodes send!]
  (mapcat (fn [n]
            (if (and (sequential? n) (not (element? n)))
              (children n send!)
              [(element n send!)]))
          nodes))

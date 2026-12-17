(ns gensymbiosis.ui.names
  "What the player calls each robot: the name it was born with (from its
  genome, see gensymbiosis.life.names), unless they renamed it here.
  Renames live in this browser's localStorage, so each player keeps their
  own."
  (:require [clojure.string :as str]
            [gensymbiosis.life.names :as names]))

(def storage-key "gensymbiosis-robot-names")

(defn- load []
  (try
    (let [v (js->clj (js/JSON.parse (or (.getItem js/localStorage storage-key) "{}")))]
      (if (map? v) v {}))
    (catch :default _ {})))

;; {"h12|Tavek" "Biscuit"}
(defonce !renamed (atom (load)))

(defn robot? [o] (= :host (keyword (:kind o))))

(defn born-name
  "The name `o` was born with: the server's, or read from its genome."
  [o]
  (when (robot? o)
    (or (not-empty (:name o)) (names/robot-name (:genome o)))))

(defn- rename-key
  ;; Ids repeat between worlds, so the born name goes in the key too.
  [o]
  (str (:id o) "|" (born-name o)))

(defn display-name
  "What to call `o`: its new name if the player gave one, else its born
  name; a virus by its id."
  [o]
  (if (robot? o)
    (or (get @!renamed (rename-key o)) (born-name o))
    (str (:id o))))

(defn renamed? [o] (contains? @!renamed (rename-key o)))

(defn rename!
  "Call `o` `new-name` from now on; a blank name goes back to the born one."
  [o new-name]
  (let [n (some-> new-name str/trim (subs 0 (min 24 (count (str/trim new-name)))))]
    (swap! !renamed (fn [m] (if (str/blank? n) (dissoc m (rename-key o)) (assoc m (rename-key o) n))))
    (.setItem js/localStorage storage-key (js/JSON.stringify (clj->js @!renamed)))))

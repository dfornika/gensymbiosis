(ns gensymbiosis.starters
  "Ready-made definitions to play with, kept as EDN under resources/starters.
  Loading a starter defines its definitions through the usual examples gate,
  then, if it has a :world, gives the habitat that world."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]))

(defn- read-resource [path]
  (some-> (io/resource path) slurp edn/read-string))

(defn names []
  (read-resource "starters/index.edn"))

(defn starter
  "The starter called `starter-name`, or nil."
  [starter-name]
  (when (some #{starter-name} (names))
    (some-> (read-resource (str "starters/" starter-name ".edn"))
            (assoc :name starter-name))))

(defn catalog
  "Every starter: name, title, description, what it defines, whether it sets
  the habitat."
  []
  (mapv (fn [n]
          (let [{:keys [title description defs world]} (starter n)]
            {:name n
             :title title
             :description description
             :defines (mapv :name defs)
             :habitat (some? world)}))
        (names)))

(defn load!
  "Give the habitat the starter's world (if it has one), then define each of
  its definitions (with its examples, compared with `equiv`). The world goes
  first so the new view never renders the old world.
  Returns {:name :defined [{:name :version}...]} or {:error ... :results [...]}."
  [genome hab starter-name {:keys [equiv author] :or {equiv =}}]
  (if-let [{:keys [defs world]} (starter starter-name)]
    (let [_ (when (some? world) (habitat/set-world! hab world))
          results (mapv (fn [{def-name :name :keys [source examples]}]
                          (assoc (evolve/define! genome def-name source
                                                 {:author (or author (str "starter:" starter-name))
                                                  :examples (vec examples)
                                                  :equiv equiv})
                                 :name def-name))
                        defs)]
      (if (some :error results)
        {:error (str "starter " starter-name " did not load cleanly") :results results}
        {:name starter-name :defined results :habitat (some? world)}))
    {:error (str "no such starter: " starter-name)}))

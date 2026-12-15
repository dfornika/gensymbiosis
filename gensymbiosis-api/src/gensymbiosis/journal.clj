(ns gensymbiosis.journal
  "Keeping the genome, the habitat's world and the page's program in XTDB.

  Every define and rollback is appended to the journal as it happens, and so
  is every change to the canvas page's shared program. The habitat's world
  is saved every few seconds while it changes. On start the journal is
  replayed: each version is restored as it was recorded, then the last
  saved world and program are put back."
  (:require [clojure.core.async :as a]
            [clojure.tools.logging :as log]
            [gensymbiosis.db :as db]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.page :as page]))

(def world-save-ms
  "How often the habitat's world is saved, if it changed."
  5000)

(defn replay!
  "Rebuild the genome and the world from the journal. Returns a summary:
  {:events n :versions n :broken [names...] :world? bool :program? bool}."
  [db genome hab pg]
  (let [events  (db/journal db)
        world   (volatile! nil)
        program (volatile! nil)
        broken  (volatile! [])]
    (doseq [{:keys [kind name] :as e} events]
      (case kind
        :define   (let [{:keys [error]} (evolve/restore! genome name (:entry e))]
                    (when error (vswap! broken conj (str name " v" (get-in e [:entry :version])))))
        :rollback (evolve/restore-active! genome name (:version e))
        :world    (vreset! world (:world e))
        :page     (vreset! program e)
        nil))
    (when-let [w @world]
      (habitat/set-world! hab w))
    (when-let [p @program]
      (page/restore-program! pg p))
    {:events   (count events)
     :versions (count (filter #(= :define (:kind %)) events))
     :broken   @broken
     :world?   (some? @world)
     :program? (some? @program)}))

(defn- append! [db event]
  (try
    (db/append! db event)
    (catch Exception e
      (log/error e "Could not write to the journal; this change is in memory only:" (:kind event)))))

(defn- record-log-entry! [db defs {:keys [event name version author at]}]
  (case event
    :define   (append! db {:kind :define :name name
                           :entry (get-in defs [name :versions (dec version)])})
    :rollback (append! db {:kind :rollback :name name :version version :author author :at at})
    nil))

(defn start!
  "Write every new define and rollback to the journal, and save the world
  every few seconds while it changes. Returns a handle for stop!."
  [db genome hab pg]
  (let [k    (keyword "gensymbiosis.journal" (str (gensym "record")))
        stop (a/chan)]
    (add-watch (:state pg) k
               (fn [_ _ old new]
                 (let [p (:program new)]
                   (when (not= (:version p) (get-in old [:program :version]))
                     (append! db {:kind :page :cells (:cells p) :author (:author p) :at (:at p)})))))
    (add-watch (:state genome) k
               (fn [_ _ old new]
                 (let [before (count (:log old))]
                   (doseq [entry (drop before (:log new))]
                     (record-log-entry! db (:defs new) entry)))))
    (a/thread
      (loop [saved (:world (habitat/snapshot hab))]
        (let [[_ ch] (a/alts!! [stop (a/timeout world-save-ms)])]
          (when-not (= ch stop)
            (let [world (:world (habitat/snapshot hab))]
              (when-not (identical? world saved)
                (append! db {:kind :world :world world}))
              (recur world))))))
    {:db db :genome genome :habitat hab :page pg :watch-key k :stop stop}))

(defn stop!
  "Stop recording, saving the world one last time."
  [{:keys [db genome habitat page watch-key stop]}]
  (remove-watch (:state genome) watch-key)
  (remove-watch (:state page) watch-key)
  (a/close! stop)
  (append! db {:kind :world :world (:world (habitat/snapshot habitat))}))

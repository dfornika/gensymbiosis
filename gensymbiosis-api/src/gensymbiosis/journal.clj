(ns gensymbiosis.journal
  "Keeping the genome and the habitat's world in XTDB.

  Every define and rollback is appended to the journal as it happens, and
  the habitat's world is saved every few seconds while it changes. On start
  the journal is replayed: each version is restored as it was recorded, then
  the last saved world is put back."
  (:require [clojure.core.async :as a]
            [clojure.tools.logging :as log]
            [gensymbiosis.db :as db]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]))

(def world-save-ms
  "How often the habitat's world is saved, if it changed."
  5000)

(defn replay!
  "Rebuild the genome and the world from the journal. Returns a summary:
  {:events n :versions n :broken [names...] :world? bool}."
  [db genome hab]
  (let [events (db/journal db)
        world  (volatile! nil)
        broken (volatile! [])]
    (doseq [{:keys [kind name] :as e} events]
      (case kind
        :define   (let [{:keys [error]} (evolve/restore! genome name (:entry e))]
                    (when error (vswap! broken conj (str name " v" (get-in e [:entry :version])))))
        :rollback (evolve/restore-active! genome name (:version e))
        :world    (vreset! world (:world e))
        nil))
    (when-let [w @world]
      (habitat/set-world! hab w))
    {:events   (count events)
     :versions (count (filter #(= :define (:kind %)) events))
     :broken   @broken
     :world?   (some? @world)}))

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
  [db genome hab]
  (let [k    (keyword "gensymbiosis.journal" (str (gensym "record")))
        stop (a/chan)]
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
    {:db db :genome genome :habitat hab :watch-key k :stop stop}))

(defn stop!
  "Stop recording, saving the world one last time."
  [{:keys [db genome habitat watch-key stop]}]
  (remove-watch (:state genome) watch-key)
  (a/close! stop)
  (append! db {:kind :world :world (:world (habitat/snapshot habitat))}))

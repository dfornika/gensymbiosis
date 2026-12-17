(ns gensymbiosis.db
  "XTDB, over its Postgres wire protocol.

  Everything the app writes is an append-only journal: one row per event in
  the `journal` table, with the event itself as an EDN string. Nothing is
  ever updated in place, so replaying the journal from the top rebuilds the
  genome and the habitat's world, and XTDB keeps the whole history anyway.

  Plain JDBC with the stock Postgres driver, so there's nothing XTDB-specific
  to install: point :url at any XTDB (see docker-compose.yml)."
  (:require [clojure.edn :as edn]
            [clojure.tools.logging :as log])
  (:import [java.sql Connection DriverManager PreparedStatement ResultSet]
           [java.time Instant]
           [java.util UUID]))

(set! *warn-on-reflection* true)

(defn- wait-for
  "Try to connect for up to `wait-ms`, since XTDB can take a while to start
  (under docker compose it starts alongside the app). Throws the last error."
  [^String url wait-ms]
  (let [deadline (+ (System/currentTimeMillis) wait-ms)]
    (loop []
      (let [result (try
                     (with-open [c (DriverManager/getConnection url)]
                       (.isValid c 5))
                     (catch java.sql.SQLException e e))]
        (cond
          (true? result) true
          (< (System/currentTimeMillis) deadline)
          (do (log/info "Waiting for XTDB...") (Thread/sleep 2000) (recur))
          :else (throw (ex-info (str "Could not reach XTDB: " (ex-message result))
                                {} result)))))))

(defn connect
  "A database handle for `url` (a jdbc:postgresql:// URL), or nil when `url`
  is blank. Waits up to :wait-ms (default a minute) for XTDB to answer."
  [{:keys [url wait-ms] :or {wait-ms 60000}}]
  (when (seq url)
    (wait-for url wait-ms)
    {:url url
     ;; Every journal row gets a seq that only goes up, even within one ms.
     :seq (atom (* 1000 (.toEpochMilli (Instant/now))))}))

(defn- connection ^Connection [{:keys [url]}]
  (DriverManager/getConnection ^String url))

(defn append!
  "Write `event` (a map with at least :kind) to the journal. Returns the
  event with its :seq. Throws if the write fails."
  [db event]
  (let [seq-no (swap! (:seq db) inc)
        event  (assoc event :seq seq-no)]
    (with-open [c  (connection db)
                ps (.prepareStatement c "INSERT INTO journal (_id, seq_no, kind, edn) VALUES (?, ?, ?, ?)")]
      (doto ^PreparedStatement ps
        (.setString 1 (str (UUID/randomUUID)))
        (.setLong 2 seq-no)
        (.setString 3 (name (:kind event)))
        (.setString 4 (pr-str event))
        (.executeUpdate)))
    event))

(defn- read-edn [s]
  (try
    (edn/read-string s)
    (catch Exception e
      (log/warn "Skipping a journal row that isn't EDN:" (ex-message e))
      nil)))

(defn journal
  "Every journal event, oldest first. Empty when there is no journal yet."
  [db]
  (try
    (with-open [c  (connection db)
                st (.createStatement c)
                rs (.executeQuery st "SELECT seq_no, edn FROM journal ORDER BY seq_no")]
      (loop [out []]
        (if (.next ^ResultSet rs)
          (recur (if-let [e (read-edn (.getString ^ResultSet rs "edn"))] (conj out e) out))
          (do
            ;; Keep new seqs after the newest one, whatever the clock says.
            (when-let [last-seq (:seq (peek out))]
              (swap! (:seq db) max last-seq))
            out))))
    (catch java.sql.SQLException e
      ;; A brand-new XTDB has no journal table until the first insert.
      (if (re-find #"(?i)table|not found|does not exist" (str (ex-message e)))
        []
        (throw e)))))

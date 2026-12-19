(ns gensymbiosis.profiling
  "Profiles of the running server, with the JVM's own Flight Recorder
  (JFR): an admin starts a recording for so many minutes (/auth/profiles),
  it samples every thread's stack about every 10-20 ms, garbage
  collection, allocation, locks and more, and writes a .jfr file to
  GENSYMBIOSIS_PROFILES_DIR when it ends. Read one with the JDK's `jfr`
  tool, e.g. `jfr view hot-methods file.jfr`, or JDK Mission Control.
  The \"profile\" settings cost a percent or two of CPU while recording,
  and nothing otherwise. See \"Profiling\" in docs/observability.md."
  (:require [clojure.tools.logging :as log])
  (:import (java.io File)
           (java.time Duration LocalDateTime ZoneOffset)
           (java.time.format DateTimeFormatter)
           (jdk.jfr Configuration Recording RecordingState)))

(set! *warn-on-reflection* true)

(def max-minutes 120)
(def keep-files "Recordings kept; the oldest go first." 6)
(def file-pattern #"gensymbiosis-\d{8}-\d{6}-\d+m\.jfr")

(defn dir
  "Where recordings go: GENSYMBIOSIS_PROFILES_DIR, else a folder in the
  system's temporary directory."
  ^File []
  (File. (or (not-empty (System/getenv "GENSYMBIOSIS_PROFILES_DIR"))
             (str (System/getProperty "java.io.tmpdir") "/gensymbiosis-profiles"))))

(defonce ^:private current (atom nil)) ; {:recording :name :started :minutes}

(defn- live? [^Recording r]
  (contains? #{RecordingState/NEW RecordingState/DELAYED RecordingState/RUNNING} (.getState r)))

(defn recording
  "The recording in progress: {:name :started :minutes :ends} (ms since
  the epoch), or nil."
  []
  (when-let [{:keys [^Recording recording started minutes] :as c} @current]
    (when (live? recording)
      (-> c (dissoc :recording) (assoc :ends (+ started (* 60000 minutes)))))))

(defn files
  "The recordings written so far, newest first: [{:name :bytes :modified}]."
  []
  (->> (.listFiles (dir))
       (filter (fn [^File f] (and (.isFile f) (re-matches file-pattern (.getName f)))))
       (sort-by (fn [^File f] (.lastModified f)) >)
       (mapv (fn [^File f] {:name (.getName f) :bytes (.length f) :modified (.lastModified f)}))))

(defn file
  "The recording called `name`, if it is one: a File, or nil."
  ^File [name]
  (when (and (string? name) (re-matches file-pattern name))
    (let [f (File. (dir) ^String name)]
      (when (.isFile f) f))))

(defn- prune! []
  (doseq [{:keys [name]} (drop keep-files (files))]
    (some-> (file name) .delete)))

(defn- start-locked! [minutes]
  (let [minutes (max 1 (min max-minutes (long (or minutes 30))))]
    (if (recording)
      "a recording is running already"
      (let [d     (dir)
            _     (.mkdirs d)
            stamp (.format (LocalDateTime/now ZoneOffset/UTC) (DateTimeFormatter/ofPattern "yyyyMMdd-HHmmss"))
            name  (str "gensymbiosis-" stamp "-" minutes "m.jfr")
            r     (Recording. (Configuration/getConfiguration "profile"))]
        (prune!)
        (doto r
          (.setName name)
          (.setToDisk true)
          (.setDuration (Duration/ofMinutes minutes))
          (.setDestination (.toPath (File. d name)))
          (.start))
        (reset! current {:recording r :name name :started (System/currentTimeMillis) :minutes minutes})
        (log/info "Profiling for" minutes "minutes, into" (str (File. d name)))
        nil))))

(defonce ^:private start-lock (Object.))

(defn start!
  "Record for `minutes` (1 to max-minutes) with JFR's \"profile\" settings.
  One at a time: a second request waits for the first to have started (it
  can take seconds on a small machine), then is told why not.
  -> nil, or why not."
  [minutes]
  (locking start-lock
    (start-locked! minutes)))

(defn stop!
  "End the recording in progress now; its file is written as if it had run
  its time. -> nil, or why not."
  []
  (if-let [{:keys [^Recording recording name]} (when (recording) @current)]
    (do (.stop recording)
        (log/info "Profiling stopped early:" name)
        nil)
    "no recording is running"))

(defn size-label [bytes]
  (let [b (double bytes)]
    (cond (< b 1024) (str (long b) " B")
          (< b 1048576) (format "%.0f KB" (/ b 1024))
          :else (format "%.1f MB" (/ b 1048576)))))

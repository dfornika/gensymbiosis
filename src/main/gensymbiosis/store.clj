(ns gensymbiosis.store
  "Core domain: a single EDN value of application state.

  Held in an atom, optionally persisted to an EDN file on every write.
  Pure Clojure, no HTTP concerns."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.pprint :as pprint])
  (:import [java.io File PushbackReader]
           [java.nio.file CopyOption Files StandardCopyOption]))

(defn- read-file [^File f]
  (with-open [r (PushbackReader. (io/reader f))]
    (edn/read {:eof nil} r)))

(defn- write-file!
  "Write `v` to `f` via a temp file and an atomic move, so a crash mid-write
  never leaves a half-written state file behind."
  [^File f v]
  (when-let [parent (.getParentFile f)]
    (.mkdirs parent))
  (let [tmp (File/createTempFile "state" ".edn.tmp" (or (.getParentFile f) (File. ".")))]
    (spit tmp (with-out-str (pprint/pprint v)))
    (Files/move (.toPath tmp) (.toPath f)
                (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE
                                        StandardCopyOption/REPLACE_EXISTING]))))

(defn create
  "Create a store. Options:
   :path     file to load from and persist to (nil = in-memory only)
   :initial  value to start with when there is no file yet (default {})"
  [{:keys [path initial] :or {initial {}}}]
  (let [file (some-> path io/file)
        init (if (and file (.exists ^File file))
               (read-file file)
               initial)]
    {:file  file
     :state (atom init)
     :lock  (Object.)}))

(defn value
  "Current state value."
  [store]
  @(:state store))

(defn update!
  "Apply `f` to the state (like swap!) and persist. Returns the new value."
  [{:keys [file state lock]} f & args]
  (locking lock
    (let [v (apply swap! state f args)]
      (when file (write-file! file v))
      v)))

(defn replace!
  "Replace the whole state with `v` and persist. Returns `v`."
  [store v]
  (update! store (constantly v)))

(ns gensymbiosis.accounts
  "Who may play on a public server.

  Nobody gets a password here. People sign in with Google (see
  gensymbiosis.google and gensymbiosis.http.auth-api); the first time, that
  makes an account, keyed by Google's stable subject id. A new account is
  pending, and can't play, until an admin approves it. Admins (by email,
  from the config) are always approved and can approve others; emails on
  the allow list are approved as soon as they sign in.

  The accounts live in one EDN file, written whole on every change (a
  handful of people, so that's fine), and read back on start. With no file
  they live in memory only and are gone on a restart."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.logging :as log])
  (:import [java.nio.file Files StandardCopyOption]
           [java.time Instant]))

(def statuses #{:pending :approved :rejected})

(defn emails
  "A comma-separated string (or a collection) of emails, as a set of
  lower-case, trimmed addresses."
  [s]
  (->> (if (string? s) (str/split s #",") s)
       (map #(str/lower-case (str/trim (str %))))
       (remove str/blank?)
       set))

(defn- read-file [file]
  (when (and file (.exists (io/file file)))
    (let [m (edn/read-string (slurp file))]
      (when-not (map? m)
        (throw (ex-info (str "Accounts file isn't a map: " file) {:file file})))
      m)))

(defn create
  "Accounts, read from `accounts-file` if it exists. `admins` and `allow`
  are emails, as a comma-separated string or a collection."
  [{:keys [accounts-file admins allow]}]
  (let [m (or (read-file accounts-file) {})]
    (when accounts-file
      (log/info "Accounts:" (count m) "read from" accounts-file))
    {:file   accounts-file
     :admins (emails admins)
     :allow  (emails allow)
     :state  (atom m)}))

(defn- save!
  "Write every account to the file: to a temporary file beside it first,
  then moved over the old one, so a crash mid-write can't leave half a
  file."
  [{:keys [file]} m]
  (when file
    (let [target (io/file file)
          tmp    (io/file (str file ".tmp"))]
      (some-> (.getParentFile target) .mkdirs)
      (spit tmp (pr-str m))
      (try
        (Files/move (.toPath tmp) (.toPath target)
                    (into-array [StandardCopyOption/REPLACE_EXISTING StandardCopyOption/ATOMIC_MOVE]))
        (catch java.nio.file.AtomicMoveNotSupportedException _
          (Files/move (.toPath tmp) (.toPath target)
                      (into-array [StandardCopyOption/REPLACE_EXISTING])))))))

(defn- change! [accts f]
  (locking accts
    (let [m (swap! (:state accts) f)]
      (save! accts m)
      m)))

(defn admin? [accts {:keys [email]}]
  (contains? (:admins accts) (some-> email str/lower-case)))

(defn- view [accts a]
  (when a
    (cond-> (assoc a :admin? (admin? accts a))
      (admin? accts a) (assoc :status :approved))))

(defn account
  "The account for Google subject `sub`, or nil. Admins always read as
  approved, whatever the file says."
  [accts sub]
  (view accts (get @(:state accts) sub)))

(defn approved? [accts sub]
  (= :approved (:status (account accts sub))))

(defn sign-in!
  "Someone signed in with Google as `sub` (with this email and name): make
  their account if it's new, pending unless they're an admin or on the
  allow list, and keep their email and name current. Returns the account."
  [accts {:keys [sub email name]}]
  (let [email (str/lower-case email)
        now   (str (Instant/now))
        auto? (or (contains? (:admins accts) email) (contains? (:allow accts) email))]
    (change! accts
             (fn [m]
               (let [old (get m sub)]
                 (assoc m sub
                        (cond-> (merge {:sub sub :created now :status :pending} old
                                       {:email email :name name :seen now})
                          (and auto? (not= :rejected (:status old))) (assoc :status :approved))))))
    (account accts sub)))

(defn decide!
  "Approve or reject the account `sub` (status :approved, :rejected or
  :pending again), recording who did it. Returns the account, or nil if
  there's no such account."
  [accts sub status by]
  {:pre [(statuses status)]}
  (when (get @(:state accts) sub)
    (change! accts #(update % sub assoc :status status :decided-by by :decided (str (Instant/now))))
    (account accts sub)))

(defn all
  "Every account, oldest first."
  [accts]
  (->> (vals @(:state accts))
       (map #(view accts %))
       (sort-by :created)))

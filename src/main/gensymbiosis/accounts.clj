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
  they live in memory only and are gone on a restart.

  An approved account can also make access tokens, for an AI agent (or any
  MCP client) to act as that person on /mcp. Only a SHA-256 hash of each is
  kept; the token itself is shown once, when it's made. A token counts only
  while its account is approved, so rejecting someone shuts their agents
  out too."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.tools.logging :as log])
  (:import [java.nio.charset StandardCharsets]
           [java.nio.file Files StandardCopyOption]
           [java.security MessageDigest SecureRandom]
           [java.time Instant]
           [java.util Base64 HexFormat]))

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
    (cond-> (-> a (dissoc :tokens) (assoc :admin? (admin? accts a)))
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

(defn set-side!
  "Account `sub` now plays for `faction` (see gensymbiosis.sides)."
  [accts sub faction]
  (when (get @(:state accts) sub)
    (change! accts #(assoc-in % [sub :side] faction))
    (account accts sub)))

(defn all
  "Every account, oldest first."
  [accts]
  (->> (vals @(:state accts))
       (map #(view accts %))
       (sort-by :created)))

;; ---------------------------------------------------------------------------
;; Access tokens, for agents

(def token-prefix
  "Every access token starts with this, so one is easy to spot (and to
  tell from the server's own admin token)."
  "gsb_")

(def max-tokens "How many tokens one account may have at once." 5)

(defn- random-text [n]
  (let [b (byte-array n)]
    (.nextBytes (SecureRandom.) b)
    (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) b)))

(defn- sha256-hex [^String s]
  (.formatHex (HexFormat/of)
              (.digest (MessageDigest/getInstance "SHA-256") (.getBytes s StandardCharsets/UTF_8))))

(defn tokens
  "The account's tokens, oldest first, without their hashes:
  {:id :label :created}."
  [accts sub]
  (->> (vals (get-in @(:state accts) [sub :tokens]))
       (map #(dissoc % :hash))
       (sort-by :created)))

(defn mint-token!
  "Make an access token for the account `sub`, labelled `label` (so its
  owner can tell their tokens apart). Returns {:token :id :label :created}:
  the only time the token itself is seen. Or {:error ...} if there's no
  such approved account or it has `max-tokens` already."
  [accts sub label]
  (let [a (account accts sub)]
    (cond
      (not= :approved (:status a)) {:error "only an approved account can make tokens"}
      (>= (count (tokens accts sub)) max-tokens) {:error (str "at most " max-tokens " tokens; revoke one first")}
      :else
      (let [token (str token-prefix (random-text 32))
            id    (random-text 6)
            label (let [l (str/trim (str label))]
                    (if (str/blank? l) "agent" (subs l 0 (min 60 (count l)))))
            t     {:id id :label label :created (str (Instant/now)) :hash (sha256-hex token)}]
        (change! accts #(assoc-in % [sub :tokens id] t))
        (assoc (dissoc t :hash) :token token)))))

(defn revoke-token!
  "Take token `id` away from the account `sub`. Returns true if it had it."
  [accts sub id]
  (boolean
   (when (get-in @(:state accts) [sub :tokens id])
     (change! accts #(update-in % [sub :tokens] dissoc id))
     true)))

(defn token-account
  "The account `token` belongs to, with :token-id and :token-label, or nil
  if it isn't one. Whether that account may play is the caller's
  question (see approved?)."
  [accts token]
  (when (and (string? token) (str/starts-with? token token-prefix))
    (let [h (sha256-hex token)]
      (some (fn [[sub a]]
              (some (fn [[id t]]
                      (when (MessageDigest/isEqual (.getBytes ^String h StandardCharsets/UTF_8)
                                                   (.getBytes ^String (str (:hash t)) StandardCharsets/UTF_8))
                        (assoc (account accts sub) :token-id id :token-label (:label t))))
                    (:tokens a)))
            @(:state accts)))))

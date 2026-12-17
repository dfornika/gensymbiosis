(ns gensymbiosis.http.auth-api
  "Sign-in with Google, and an admin page to let people in.

  On whenever sign-in is (always in public mode; see gensymbiosis.config).
  Then everything but /health and /auth needs an approved account: a page
  load without one goes to /auth, any other request gets 401. The session
  is a cookie, encrypted and signed with GENSYMBIOSIS_SESSION_SECRET,
  httpOnly, SameSite=Lax and Secure when the server's address is https. It
  holds only the Google subject id (and, while signing in, the state and
  nonce; and a CSRF token for the forms). Whether that account may play is
  looked up on every request, so an approval or a rejection counts at once.

    GET  /auth                 who you are here, and a sign-in button
    GET  /auth/sign-in         off to Google
    GET  /auth/callback        back from Google
    POST /auth/sign-out
    GET  /auth/admin           admins: every account, with approve and reject
    POST /auth/admin/decide    admins: sub, status (approved, rejected, pending)"
  (:require [clojure.string :as str]
            [clojure.tools.logging :as log]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.google :as google]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [ring.middleware.session :refer [wrap-session]]
            [ring.middleware.session.cookie :refer [cookie-store]])
  (:import [java.security MessageDigest]
           [java.time Instant]))

(def cookie-name "gensymbiosis")

(defn session-store
  "The cookie store, keyed by the first 16 bytes of SHA-256 of `secret`."
  [secret]
  (let [k (.digest (MessageDigest/getInstance "SHA-256") (.getBytes (str secret) "UTF-8"))]
    (cookie-store {:key (java.util.Arrays/copyOf k 16)})))

(defn account-of
  "The account of the request's session, as gensymbiosis.accounts/account
  gives it, or nil."
  [accts request]
  (some->> (get-in request [:session :sub]) (accounts/account accts)))

;; ---------------------------------------------------------------------------
;; Pages: plain server-made HTML, no scripts.

(defn- esc [s]
  (-> (str s)
      (str/replace "&" "&amp;") (str/replace "<" "&lt;") (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;") (str/replace "'" "&#39;")))

(defn- html [status title & body]
  {:status  status
   :headers {"Content-Type" "text/html; charset=utf-8"
             "Cache-Control" "no-store"
             "Content-Security-Policy" "default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https://accounts.google.com; frame-ancestors 'none'"}
   :body    (str "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                 "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                 "<title>" (esc title) "</title><style>"
                 "body{font:16px/1.5 system-ui,sans-serif;max-width:40rem;margin:3rem auto;padding:0 1rem;color:#1d2030}"
                 "a.button,button{display:inline-block;font:inherit;padding:.5rem 1rem;border:1px solid #3b5bdb;"
                 "border-radius:.4rem;background:#3b5bdb;color:#fff;text-decoration:none;cursor:pointer}"
                 "button.quiet{background:#fff;color:#3b5bdb}table{border-collapse:collapse;width:100%}"
                 "td,th{text-align:left;padding:.3rem .5rem;border-bottom:1px solid #ddd}form{display:inline}"
                 ".muted{color:#666}</style></head><body><h1>gensymbiosis</h1>"
                 (apply str body)
                 "</body></html>")})

(defn- csrf-field [session]
  (str "<input type=\"hidden\" name=\"csrf\" value=\"" (esc (:csrf session)) "\">"))

(defn- with-csrf
  "The session, with a CSRF token for this page's forms if it had none."
  [session]
  (cond-> (or session {})
    (not (:csrf session)) (assoc :csrf (google/random-token))))

(defn- sign-out-form [session]
  (str "<form method=\"post\" action=\"/auth/sign-out\">" (csrf-field session)
       "<button class=\"quiet\" type=\"submit\">Sign out</button></form>"))

(defn- status-page [accts request]
  (let [session (with-csrf (:session request))
        a       (account-of accts request)
        error   (get-in request [:query-params "error"])
        body    (cond
                  (nil? a)
                  [(when error (str "<p><strong>Sign-in didn't work:</strong> " (esc error) "</p>"))
                   "<p>An artificial-life game of robots, viruses and genomes, for a few people at a time."
                   " Sign in with your Google account. The first time, you'll wait until you're let in.</p>"
                   "<p><a class=\"button\" href=\"/auth/sign-in\">Sign in with Google</a></p>"
                   "<p class=\"muted\">This server never sees your password. It keeps your name, your email"
                   " and Google's id for your account, so it knows you next time.</p>"]

                  (= :approved (:status a))
                  ["<p>Signed in as " (esc (:email a)) ".</p>"
                   "<p><a class=\"button\" href=\"/ui/\">Play</a> "
                   (when (:admin? a) "<a class=\"button\" href=\"/auth/admin\">Let people in</a> ")
                   "</p>" (sign-out-form session)]

                  (= :rejected (:status a))
                  ["<p>Signed in as " (esc (:email a)) ", but this account isn't one that's been let in.</p>"
                   (sign-out-form session)]

                  :else
                  ["<p>Thanks, " (esc (:name a)) ". You're signed in as " (esc (:email a))
                   ", and you're on the list to be let in. Come back to this page once you've heard.</p>"
                   (sign-out-form session)])]
    (assoc (apply html 200 "gensymbiosis: sign in" (remove nil? body)) :session session)))

(defn- admin-page [accts request]
  (let [session (with-csrf (:session request))
        rows    (for [{:keys [sub email name status created admin?]} (accounts/all accts)]
                  (str "<tr><td>" (esc name) "<br><span class=\"muted\">" (esc email) "</span></td>"
                       "<td>" (esc (clojure.core/name status)) (when admin? " (admin)") "</td>"
                       "<td class=\"muted\">" (esc (subs (str created) 0 (min 10 (count (str created))))) "</td><td>"
                       (when-not admin?
                         (str/join " "
                                   (for [[s label] [[:approved "Approve"] [:rejected "Reject"]]
                                         :when (not= s status)]
                                     (str "<form method=\"post\" action=\"/auth/admin/decide\">" (csrf-field session)
                                          "<input type=\"hidden\" name=\"sub\" value=\"" (esc sub) "\">"
                                          "<input type=\"hidden\" name=\"status\" value=\"" (clojure.core/name s) "\">"
                                          "<button" (when (= s :rejected) " class=\"quiet\"") " type=\"submit\">"
                                          label "</button></form>"))))
                       "</td></tr>"))]
    (assoc (html 200 "gensymbiosis: let people in"
                 "<p><a href=\"/auth\">Back</a></p><h2>Accounts</h2>"
                 (if (seq rows)
                   (str "<table><tr><th>Who</th><th>Status</th><th>Since</th><th></th></tr>"
                        (apply str rows) "</table>")
                   "<p class=\"muted\">Nobody has signed in yet.</p>"))
           :session session)))

;; ---------------------------------------------------------------------------
;; Handlers

(defn- redirect [to] {:status 302 :headers {"Location" to "Cache-Control" "no-store"} :body ""})

(defn- csrf-ok? [request]
  (let [want (get-in request [:session :csrf])
        got  (get-in request [:form-params "csrf"])]
    (boolean (and (string? want) (string? got) (evolve-api/constant-time= want got)))))

(defn- sign-in [auth-config]
  (fn [request]
    (let [state (google/random-token)
          nonce (google/random-token)]
      (assoc (redirect (google/authorization-url auth-config state nonce))
             :session (assoc (or (:session request) {}) :oauth {:state state :nonce nonce})))))

(defn- callback [accts auth-config]
  (let [exchange! (or (:exchange auth-config) google/exchange!)]
    (fn [request]
      (let [{:strs [code state error]} (:query-params request)
            oauth  (get-in request [:session :oauth])
            fail   (fn [why]
                     (log/info "Sign-in failed:" why)
                     (assoc (redirect (str "/auth?error=" (java.net.URLEncoder/encode (str why) "UTF-8")))
                            :session (dissoc (or (:session request) {}) :oauth)))]
        (cond
          error                       (fail (str "Google said " error))
          (or (nil? oauth) (str/blank? state) (not (evolve-api/constant-time= state (:state oauth))))
          (fail "that sign-in started somewhere else; try again")
          (str/blank? code)           (fail "no code from Google")
          :else
          (let [claims (exchange! auth-config code)
                r      (if (:error claims)
                         claims
                         (google/check claims {:client-id (:client-id auth-config)
                                               :nonce     (:nonce oauth)
                                               :now       (.getEpochSecond (Instant/now))}))]
            (if-let [who (:ok r)]
              (let [a (accounts/sign-in! accts who)]
                (log/info "Signed in:" (:email a) (name (:status a)))
                ;; A new session (and cookie), so nothing from before sign-in carries over.
                (assoc (redirect (if (= :approved (:status a)) "/ui/" "/auth"))
                       :session (vary-meta {:sub (:sub a) :csrf (google/random-token)} assoc :recreate true)))
              (fail (:error r)))))))))

(defn- sign-out [request]
  (if (csrf-ok? request)
    (assoc (redirect "/auth") :session nil)
    {:status 403 :body {:error "bad or missing CSRF token"}}))

(defn- decide [accts]
  (fn [request]
    (let [a (account-of accts request)
          {:strs [sub status]} (:form-params request)
          status (keyword status)]
      (cond
        (not (:admin? a))           {:status 403 :body {:error "admins only"}}
        (not (csrf-ok? request))    {:status 403 :body {:error "bad or missing CSRF token"}}
        (not (accounts/statuses status)) {:status 400 :body {:error "status is approved, rejected or pending"}}
        (accounts/decide! accts sub status (:email a))
        (do (log/info (:email a) "set" sub "to" (name status))
            (redirect "/auth/admin"))
        :else {:status 404 :body {:error "no such account"}}))))

(defn routes [{:keys [config accounts]}]
  (when accounts
    (let [auth-config (:auth config)]
      [["/auth" {:no-doc true}
        ["" {:get {:handler (fn [request] (status-page accounts request))}}]
        ["/sign-in" {:get {:handler (sign-in auth-config)}}]
        ["/callback" {:get {:handler (callback accounts auth-config)}}]
        ["/sign-out" {:post {:handler sign-out}}]
        ["/admin" {:get {:handler (fn [request]
                                    (if (:admin? (account-of accounts request))
                                      (admin-page accounts request)
                                      (redirect "/auth")))}}]
        ["/admin/decide" {:post {:handler (decide accounts)}}]]])))

;; ---------------------------------------------------------------------------
;; The gate, around everything (the UI's files included)

(defn open-path?
  "Paths anyone may reach: the health check, for the load balancer, and
  the sign-in pages."
  [uri]
  (or (= uri "/health") (= uri "/auth") (str/starts-with? uri "/auth/")))

(defn- page-load? [{:keys [request-method uri headers]}]
  (and (= :get request-method)
       (or (= uri "/") (str/starts-with? uri "/ui"))
       (not= "websocket" (some-> (get headers "upgrade") str/lower-case))))

(defn wrap-gate
  "Let a request through only with an approved account (and put that
  account on the request as ::account), or to an open path."
  [handler accts]
  (fn [request]
    (let [a (account-of accts request)]
      (cond
        (open-path? (:uri request))  (handler (cond-> request a (assoc ::account a)))
        (= :approved (:status a))    (handler (assoc request ::account a))
        (page-load? request)         (redirect "/auth")
        :else {:status 401 :headers {"Content-Type" "application/json"}
               :body "{\"error\":\"sign in first, at /auth\"}"}))))

(defn wrap
  "The gate and the session cookie, around `handler`."
  [handler {:keys [config accounts session-store]}]
  (-> handler
      (wrap-gate accounts)
      (wrap-session {:store        session-store
                     :cookie-name  cookie-name
                     :cookie-attrs {:http-only true
                                    :same-site :lax
                                    :secure    (str/starts-with? (str (get-in config [:auth :base-url])) "https:")
                                    :max-age   (* 30 24 60 60)}})))

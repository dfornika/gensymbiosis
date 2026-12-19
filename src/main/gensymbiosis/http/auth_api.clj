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
    POST /auth/admin/decide    admins: sub, status (approved, rejected, pending)
    GET  /auth/agents          admins: the server's own agents, their settings and spending
    POST /auth/agents/settings admins: id and the settings form
    POST /auth/agents/run      admins: id; check in now
    POST /auth/agents/prompt   admins: id, text (or reset)
    POST /auth/agents/global   admins: monthly-cap
    GET  /auth/profiles        admins: JFR profiles of the server (gensymbiosis.profiling)
    POST /auth/profiles/start  admins: minutes
    POST /auth/profiles/stop   admins
    GET  /auth/profiles/file/:name   admins: download a recording
    GET  /auth/tokens          your access tokens, for AI agents on /mcp
    POST /auth/tokens          make one (label); it's shown this once
    POST /auth/tokens/revoke   id"
  (:require [clojure.string :as str]
            [clojure.tools.logging :as log]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.agents :as agents]
            [gensymbiosis.google :as google]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.http.limits :as limits]
            [gensymbiosis.profiling :as profiling]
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

(defn- csrf-field [session]
  (str "<input type=\"hidden\" name=\"csrf\" value=\"" (esc (:csrf session)) "\">"))

(defn- with-csrf
  "The session, with a CSRF token for this page's forms if it had none."
  [session]
  (cond-> (or session {})
    (not (:csrf session)) (assoc :csrf (google/random-token))))

(def ^:private css
  "The pages' styles, in the web UI's colours (resources/public/ui/app.css),
  light and dark. Inline, as the Content-Security-Policy allows nothing else."
  (str/join
   "\n"
   [":root{color-scheme:light dark;--fg:#1d1d1f;--muted:#6e6e73;--line:#e3e3e8;--bg:#f5f5f7;--panel:#fff;"
    "--accent:#3d5afe;--accent-soft:rgba(61,90,254,.1);--ok:#1b873f;--ok-soft:rgba(27,135,63,.12);"
    "--bad:#c62828;--bad-soft:rgba(198,40,40,.1);--wait:#9a5b00;--wait-soft:rgba(214,140,0,.16);--on-accent:#fff}"
    "@media (prefers-color-scheme:dark){:root{--fg:#e8e8ea;--muted:#9a9aa2;--line:#2e2e35;--bg:#121215;"
    "--panel:#1b1b20;--accent:#8c9eff;--accent-soft:rgba(140,158,255,.14);--ok:#66bb6a;--ok-soft:rgba(102,187,106,.14);"
    "--bad:#ef5350;--bad-soft:rgba(239,83,80,.14);--wait:#ffb74d;--wait-soft:rgba(255,183,77,.14);--on-accent:#101223}}"
    "*{box-sizing:border-box}"
    "body{margin:0;min-height:100vh;font:15px/1.55 system-ui,-apple-system,\"Segoe UI\",sans-serif;color:var(--fg);background:var(--bg)}"
    "a{color:var(--accent);text-underline-offset:.15em}"
    ":focus-visible{outline:2px solid var(--accent);outline-offset:2px}"
    ".top{display:flex;align-items:center;gap:1rem;padding:.7rem 1.5rem;background:var(--panel);border-bottom:1px solid var(--line)}"
    ".brand{display:flex;align-items:center;gap:.6rem;font-weight:650;letter-spacing:-.01em;color:var(--fg);text-decoration:none}"
    ".mark{display:flex;gap:3px}.mark i{width:7px;height:7px;border-radius:50%;background:var(--accent)}"
    ".mark i:nth-child(2){opacity:.6}.mark i:nth-child(3){opacity:.3}"
    ".spacer{flex:1}.who{font-size:.85rem;color:var(--muted)}"
    ".wrap{max-width:44rem;margin:2.5rem auto;padding:0 1.25rem}.wrap.wide{max-width:62rem}.wrap.narrow{max-width:30rem;margin-top:12vh}"
    ".card{background:var(--panel);border:1px solid var(--line);border-radius:14px;padding:1.5rem 1.6rem;box-shadow:0 1px 2px rgba(0,0,0,.04)}"
    ".card+.card{margin-top:1.25rem}"
    "h1{font-size:1.55rem;line-height:1.25;letter-spacing:-.02em;margin:0 0 .5rem}"
    "h2{font-size:.74rem;text-transform:uppercase;letter-spacing:.07em;color:var(--muted);font-weight:600;margin:0 0 .9rem}"
    "p{margin:0 0 1rem}p:last-child{margin-bottom:0}"
    ".lede{color:var(--muted);font-size:1.02rem}"
    ".crumb{display:inline-block;font-size:.875rem;margin-bottom:1.1rem;text-decoration:none}.crumb:hover{text-decoration:underline}"
    ".button,button{display:inline-flex;align-items:center;justify-content:center;gap:.4rem;font:inherit;font-size:.92rem;font-weight:560;"
    "padding:.55rem 1.05rem;border:1px solid var(--accent);border-radius:9px;background:var(--accent);color:var(--on-accent);text-decoration:none;cursor:pointer;"
    "transition:background .15s,filter .15s,border-color .15s}"
    ".button:hover,button:hover{filter:brightness(1.08)}"
    ".quiet{background:transparent;color:var(--accent);border-color:var(--line)}.quiet:hover{background:var(--accent-soft);filter:none}"
    ".danger{background:transparent;color:var(--bad);border-color:var(--line)}.danger:hover{background:var(--bad-soft);border-color:var(--bad);filter:none}"
    ".small{padding:.3rem .75rem;font-size:.82rem;border-radius:7px}.big{padding:.7rem 1.4rem;font-size:1rem}"
    ".actions{display:flex;flex-wrap:wrap;gap:.6rem;align-items:center}form{display:inline}"
    ".tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(13rem,1fr));gap:.75rem;margin-top:1.4rem}"
    ".tile{display:block;padding:1rem 1.1rem;border:1px solid var(--line);border-radius:11px;color:var(--fg);text-decoration:none;transition:border-color .15s,background .15s}"
    ".tile:hover{border-color:var(--accent);background:var(--accent-soft)}"
    ".tile strong{display:flex;align-items:center;justify-content:space-between;gap:.5rem}.tile span{display:block;color:var(--muted);font-size:.86rem;margin-top:.15rem}"
    ".stats{display:grid;grid-template-columns:repeat(3,1fr);gap:.75rem;margin:1.25rem 0}"
    ".stat{background:var(--panel);border:1px solid var(--line);border-radius:12px;padding:.9rem 1.1rem}"
    ".stat b{display:block;font-size:1.7rem;font-weight:650;letter-spacing:-.02em;line-height:1.2}.stat span{color:var(--muted);font-size:.84rem}"
    ".stat.wait b{color:var(--wait)}.stat.ok b{color:var(--ok)}.stat.bad b{color:var(--bad)}"
    ".flush{padding:0;overflow-x:auto}"
    "table{border-collapse:collapse;width:100%}"
    "th{font-size:.72rem;text-transform:uppercase;letter-spacing:.06em;color:var(--muted);font-weight:600;text-align:left;padding:.7rem 1rem;border-bottom:1px solid var(--line)}"
    "td{padding:.8rem 1rem;border-bottom:1px solid var(--line);vertical-align:middle}tr:last-child td{border-bottom:0}"
    "th:first-child,td:first-child{padding-left:1.6rem}th:last-child,td:last-child{padding-right:1.6rem}"
    ".right{text-align:right;white-space:nowrap}.right form+form{margin-left:.4rem}"
    ".person{display:flex;align-items:center;gap:.8rem}.person small{display:block;color:var(--muted);font-size:.84rem}"
    ".avatar{flex:none;width:2.2rem;height:2.2rem;border-radius:50%;display:grid;place-items:center;font-weight:650;background:var(--accent-soft);color:var(--accent)}"
    ".pill{display:inline-block;padding:.12rem .6rem;border-radius:999px;font-size:.76rem;font-weight:600;white-space:nowrap}"
    ".pill.approved{background:var(--ok-soft);color:var(--ok)}.pill.pending{background:var(--wait-soft);color:var(--wait)}"
    ".pill.rejected{background:var(--bad-soft);color:var(--bad)}.pill.admin{background:var(--accent-soft);color:var(--accent);margin-left:.3rem}"
    ".count{display:inline-grid;place-items:center;min-width:1.4rem;height:1.4rem;padding:0 .4rem;border-radius:999px;background:var(--wait);color:var(--on-accent);font-size:.75rem;font-weight:700}"
    ".date{color:var(--muted);font-size:.86rem;white-space:nowrap}"
    "code,pre{font:13px/1.5 ui-monospace,SFMono-Regular,Menlo,monospace}"
    "code{background:var(--bg);border:1px solid var(--line);padding:.05rem .35rem;border-radius:5px}"
    "pre{background:var(--bg);border:1px solid var(--line);border-radius:9px;padding:.85rem 1rem;margin:0 0 1rem;overflow-x:auto;white-space:pre-wrap;word-break:break-all}"
    "input[type=text]{flex:1;min-width:14rem;font:inherit;padding:.55rem .8rem;border:1px solid var(--line);border-radius:9px;background:var(--bg);color:var(--fg)}"
    "input[type=text]:focus{outline:2px solid var(--accent);outline-offset:-1px;border-color:transparent}"
    ".row{display:flex;flex-wrap:wrap;gap:.6rem}"
    ".notice{padding:.8rem 1rem;border-radius:10px;border:1px solid;margin-bottom:1.1rem}"
    ".notice.bad{background:var(--bad-soft);border-color:var(--bad)}.notice.ok{background:var(--ok-soft);border-color:var(--ok)}"
    ".notice.wait{background:var(--wait-soft);border-color:var(--wait)}"
    ".empty{text-align:center;color:var(--muted);padding:2.5rem 1rem}"
    "select,input[type=number],textarea{font:inherit;padding:.4rem .6rem;border:1px solid var(--line);border-radius:8px;background:var(--bg);color:var(--fg)}"
    "input[type=number]{width:5.5rem}textarea{width:100%;min-height:16rem;font:13px/1.5 ui-monospace,SFMono-Regular,Menlo,monospace}"
    ".grid{display:grid;grid-template-columns:auto repeat(4,auto);gap:.5rem .9rem;align-items:center;margin:0 0 1rem}"
    ".grid .h{font-size:.72rem;text-transform:uppercase;letter-spacing:.06em;color:var(--muted);font-weight:600}"
    ".dispatch{color:var(--muted);font-size:.86rem;margin-top:.2rem}"
    "details{margin-top:1rem}summary{cursor:pointer;color:var(--accent);font-weight:560}"
    ".fine{font-size:.85rem;color:var(--muted);margin-top:1.4rem;padding-top:1rem;border-top:1px solid var(--line)}"
    "@media (max-width:560px){.top{padding:.7rem 1rem}.who{display:none}.stats{grid-template-columns:1fr}"
    ".wrap{margin-top:1.5rem}.card{padding:1.2rem}th:first-child,td:first-child{padding-left:1.2rem}}"]))

(def ^:private mark "<span class=\"mark\" aria-hidden=\"true\"><i></i><i></i><i></i></span>")

(defn- html
  "A page: the bar along the top (with who's signed in, and a way out),
  then `body`. `width` is :narrow, :wide or nil."
  [{:keys [status title account session width] :or {status 200}} & body]
  {:status  status
   :headers {"Content-Type" "text/html; charset=utf-8"
             "Cache-Control" "no-store"
             "Content-Security-Policy" "default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https://accounts.google.com; frame-ancestors 'none'"}
   :body    (str "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                 "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                 "<title>" (esc title) "</title><style>" css "</style></head><body>"
                 "<header class=\"top\"><a class=\"brand\" href=\"/auth\">" mark "gensymbiosis</a>"
                 "<span class=\"spacer\"></span>"
                 (when account
                   (str "<span class=\"who\">" (esc (:email account)) "</span>"
                        "<form method=\"post\" action=\"/auth/sign-out\">" (csrf-field session)
                        "<button class=\"quiet small\" type=\"submit\">Sign out</button></form>"))
                 "</header><main class=\"wrap" (some->> width name (str " ")) "\">"
                 (apply str body)
                 "</main></body></html>")})

(defn- day
  "The date part of an instant, as text."
  [t]
  (let [s (str t)] (subs s 0 (min 10 (count s)))))

(defn- first-name [a]
  (or (some-> (:name a) str/trim (str/split #"\s+") first not-empty) (:email a)))

(defn- status-page [accts request]
  (let [session (with-csrf (:session request))
        a       (account-of accts request)
        error   (get-in request [:query-params "error"])
        waiting (when (:admin? a) (count (filter #(= :pending (:status %)) (accounts/all accts))))
        opts    {:title "gensymbiosis: sign in" :account a :session session :width :narrow}
        body    (cond
                  (nil? a)
                  ["<div class=\"card\">"
                   (when error (str "<div class=\"notice bad\"><strong>Sign-in didn't work:</strong> " (esc error) "</div>"))
                   "<h1>Sign in to play</h1>"
                   "<p class=\"lede\">An artificial-life game of robots, viruses and genomes, for a few people at a time."
                   " Sign in with your Google account. The first time, you'll wait until you're let in.</p>"
                   "<p><a class=\"button big\" href=\"/auth/sign-in\">Sign in with Google</a></p>"
                   "<p class=\"fine\">This server never sees your password. It keeps your name, your email"
                   " and Google's id for your account, so it knows you next time.</p></div>"]

                  (= :approved (:status a))
                  ["<div class=\"card\"><h1>Welcome back, " (esc (first-name a)) "</h1>"
                   "<p class=\"lede\">Signed in as " (esc (:email a)) ".</p>"
                   "<p><a class=\"button big\" href=\"/ui/\">Play</a></p>"
                   "<div class=\"tiles\">"
                   "<a class=\"tile\" href=\"/auth/tokens\"><strong>Connect an AI agent</strong>"
                   "<span>Access tokens for Claude and other MCP clients</span></a>"
                   (when (:admin? a)
                     (str "<a class=\"tile\" href=\"/auth/admin\"><strong>Let people in"
                          (when (pos? waiting) (str " <span class=\"count\">" waiting "</span>"))
                          "</strong><span>"
                          (case waiting 0 "Nobody waiting" 1 "One person waiting" (str waiting " people waiting"))
                          "</span></a>"
                          "<a class=\"tile\" href=\"/auth/agents\"><strong>Server agents</strong>"
                          "<span>The Overseer: settings, spending, notebook</span></a>"
                          "<a class=\"tile\" href=\"/auth/profiles\"><strong>Profiles</strong>"
                          "<span>Record where the server spends its time (JFR)</span></a>"))
                   "</div></div>"]

                  (= :rejected (:status a))
                  ["<div class=\"card\"><h1>Not let in</h1>"
                   "<p class=\"lede\">Signed in as " (esc (:email a)) ", but this account isn't one that's been let in.</p></div>"]

                  :else
                  ["<div class=\"card\"><div class=\"notice wait\">Waiting to be let in</div>"
                   "<h1>Thanks, " (esc (first-name a)) "</h1>"
                   "<p class=\"lede\">You're signed in as " (esc (:email a))
                   ", and you're on the list to be let in. Come back to this page once you've heard.</p></div>"])]
    (assoc (apply html opts (remove nil? body)) :session session)))

(def ^:private status-order {:pending 0 :approved 1 :rejected 2})

(defn- admin-page [accts request]
  (let [session (with-csrf (:session request))
        all     (accounts/all accts)
        n       (frequencies (map :status all))
        rows    (for [{:keys [sub email name status created admin?]}
                      (sort-by (comp status-order :status) all)]
                  (str "<tr><td><div class=\"person\"><span class=\"avatar\" aria-hidden=\"true\">"
                       (esc (str/upper-case (subs (str (or (not-empty name) email "?")) 0 1))) "</span>"
                       "<div>" (if (str/blank? name) (esc email) (str (esc name) "<small>" (esc email) "</small>")) "</div></div></td>"
                       "<td><span class=\"pill " (clojure.core/name status) "\">" (esc (clojure.core/name status)) "</span>"
                       (when admin? "<span class=\"pill admin\">admin</span>") "</td>"
                       "<td class=\"date\">" (esc (day created)) "</td><td class=\"right\">"
                       (when-not admin?
                         (apply str
                                (for [[s label] [[:approved "Approve"] [:rejected "Reject"]]
                                      :when (not= s status)]
                                  (str "<form method=\"post\" action=\"/auth/admin/decide\">" (csrf-field session)
                                       "<input type=\"hidden\" name=\"sub\" value=\"" (esc sub) "\">"
                                       "<input type=\"hidden\" name=\"status\" value=\"" (clojure.core/name s) "\">"
                                       "<button class=\"small" (when (= s :rejected) " danger") "\" type=\"submit\">"
                                       label "</button></form>"))))
                       "</td></tr>"))]
    (assoc (html {:title "gensymbiosis: let people in" :account (account-of accts request) :session session :width :wide}
                 "<a class=\"crumb\" href=\"/auth\">&larr; Back</a><h1>Accounts</h1>"
                 "<p class=\"lede\">Everyone who has signed in. Waiting accounts come first.</p>"
                 "<div class=\"stats\">"
                 "<div class=\"stat wait\"><b>" (n :pending 0) "</b><span>Waiting</span></div>"
                 "<div class=\"stat ok\"><b>" (n :approved 0) "</b><span>Let in</span></div>"
                 "<div class=\"stat bad\"><b>" (n :rejected 0) "</b><span>Turned away</span></div></div>"
                 (if (seq rows)
                   (str "<div class=\"card flush\"><table><tr><th>Who</th><th>Status</th><th>Since</th><th></th></tr>"
                        (apply str rows) "</table></div>")
                   "<div class=\"card empty\">Nobody has signed in yet.</div>"))
           :session session)))

;; ---------------------------------------------------------------------------
;; The server's own agents (gensymbiosis.agents)

(defn- money [x] (format "$%.2f" (double (or x 0))))
(defn- money4 [x] (format "$%.4f" (double (or x 0))))

(defn- when-text [ms]
  (if ms (agents/clock ms) "never"))

(defn- model-select [field chosen]
  (str "<select name=\"" field "\">"
       (apply str (for [[k {:keys [label]}] agents/models]
                    (str "<option value=\"" (esc k) "\"" (when (= k chosen) " selected") ">" (esc label) "</option>")))
       "</select>"))

(defn- num-field [field v lo hi step]
  (str "<input type=\"number\" name=\"" field "\" value=\"" (esc v) "\" min=\"" lo "\" max=\"" hi "\" step=\"" step "\">"))

(defn- agent-card [ag session id {:keys [name]}]
  (let [now   (System/currentTimeMillis)
        st    (agents/settings ag id)
        last  (agents/last-times ag id)
        kind-row (fn [k label extra]
                   (let [v (get st k)]
                     (str "<span>" label "</span>"
                          "<label><input type=\"checkbox\" name=\"" (clojure.core/name k) ".on\"" (when (:on? v) " checked") "> on</label>"
                          (model-select (str (clojure.core/name k) ".model") (:model v))
                          "<label>" (num-field (str (clojure.core/name k) ".turns") (:turns v) 1 20 1) " turns</label>"
                          extra)))
        rows  (for [{:keys [at kind model turns usd tools dispatch stopped notebook?]} (take 12 (agents/check-ins ag id))]
                (str "<tr><td class=\"date\">" (esc (when-text at)) "</td><td>" (esc (clojure.core/name kind)) "<small class=\"dispatch\"> "
                     (esc (get-in agents/models [model :label] model)) "</small></td>"
                     "<td>" turns " turns, " (count tools) " tools" (when-not notebook? " <span class=\"pill pending\">no notes</span>")
                     (when stopped (str "<div class=\"dispatch\">" (esc stopped) "</div>"))
                     (when dispatch (str "<div class=\"dispatch\">" (esc dispatch) "</div>")) "</td>"
                     "<td class=\"right\">" (money4 usd) "</td></tr>"))
        decrees (reverse (get-in @(:state ag) [:decrees id]))]
    (str "<div class=\"card\"><h2>" (esc name) "</h2>"
         "<div class=\"stats\">"
         "<div class=\"stat " (if (:enabled? st) "ok" "bad") "\"><b>" (if (:enabled? st) "On" "Off") "</b><span>"
         (if (agents/running? ag id) "Checking in now" (str "Last check-in: " (esc (when-text (:any last))))) "</span></div>"
         "<div class=\"stat\"><b>" (money (agents/spent-today ag id now)) "</b><span>Today, of " (money (:daily-cap st)) "</span></div>"
         "<div class=\"stat\"><b>" (money (agents/spent-month ag id now)) "</b><span>This month</span></div></div>"
         "<form method=\"post\" action=\"/auth/agents/settings\">" (csrf-field session)
         "<input type=\"hidden\" name=\"id\" value=\"" (esc id) "\">"
         "<p><label><input type=\"checkbox\" name=\"enabled\"" (when (:enabled? st) " checked") "> Enabled</label>"
         " &nbsp; <label>Daily cap " (num-field "daily-cap" (:daily-cap st) 0 20 0.05) " dollars</label></p>"
         "<div class=\"grid\"><span class=\"h\">Check-in</span><span class=\"h\"></span><span class=\"h\">Model</span>"
         "<span class=\"h\">Length</span><span class=\"h\">When</span>"
         (kind-row :daily "Daily" (str "<label>after " (num-field "daily.at-hour" (get-in st [:daily :at-hour]) 0 23 1) ":00 Pacific</label>"))
         (kind-row :hourly "Broad" (str "<label>every " (num-field "hourly.every-min" (get-in st [:hourly :every-min]) 5 1440 5) " min</label>"))
         (kind-row :quick "Quick" (str "<label>every " (num-field "quick.every-min" (get-in st [:quick :every-min]) 5 1440 5) " min while someone plays</label>"))
         "</div><div class=\"actions\"><button type=\"submit\">Save</button></div></form>"
         "<div class=\"actions\" style=\"margin-top:.8rem\"><form method=\"post\" action=\"/auth/agents/run\">" (csrf-field session)
         "<input type=\"hidden\" name=\"id\" value=\"" (esc id) "\">"
         "<button class=\"quiet small\" type=\"submit\">Check in now</button></form></div>"
         (if (seq rows)
           (str "<h2 style=\"margin-top:1.4rem\">Check-ins</h2><div class=\"flush\"><table>" (apply str rows) "</table></div>")
           "<p class=\"dispatch\">No check-ins yet.</p>")
         (when (seq decrees)
           (str "<details><summary>Decrees (" (count decrees) ")</summary><ul>"
                (apply str (for [{:keys [at text]} (take 15 decrees)]
                             (str "<li><span class=\"date\">" (esc (when-text at)) "</span> " (esc text) "</li>")))
                "</ul></details>"))
         "<details><summary>Notebook (private)</summary><pre>" (esc (let [n (agents/notebook ag id)] (if (str/blank? n) "(empty)" n)))
         "</pre></details>"
         "<details><summary>Prompt" (if (agents/own-prompt? ag id) " (this server's own)" " (the default)") "</summary>"
         "<form method=\"post\" action=\"/auth/agents/prompt\" style=\"display:block\">" (csrf-field session)
         "<input type=\"hidden\" name=\"id\" value=\"" (esc id) "\">"
         "<textarea name=\"text\" aria-label=\"Prompt\">" (esc (agents/prompt ag id)) "</textarea>"
         "<div class=\"actions\" style=\"margin-top:.6rem\"><button type=\"submit\">Save prompt</button>"
         "<button class=\"quiet\" type=\"submit\" name=\"reset\" value=\"1\">Back to the default</button></div></form>"
         "</details></div>")))

(defn- agents-page [accts ag request & [note]]
  (let [session (with-csrf (:session request))
        now     (System/currentTimeMillis)
        g       (agents/global ag)]
    (assoc (html {:title "gensymbiosis: server agents" :account (account-of accts request) :session session :width :wide}
                 "<a class=\"crumb\" href=\"/auth\">&larr; Back</a><h1>Server agents</h1>"
                 "<p class=\"lede\">Language models on Amazon Bedrock that check in on the game now and then."
                 " Players never see what they cost.</p>"
                 (when note (str "<div class=\"notice " (if (:ok? note) "ok" "bad") "\">" (esc (:text note)) "</div>"))
                 (when-not (:on? ag)
                   "<div class=\"notice wait\">Agents are off on this server (GENSYMBIOSIS_AGENTS isn't true): nothing calls a model, whatever is set here.</div>")
                 "<div class=\"card\"><h2>All agents</h2>"
                 "<form class=\"row\" method=\"post\" action=\"/auth/agents/global\">" (csrf-field session)
                 "<span>" (money (agents/spent-month ag now)) " spent this month, of a cap of</span> "
                 (num-field "monthly-cap" (:monthly-cap g) 0 200 1) " <span>dollars</span>"
                 "<button class=\"small\" type=\"submit\">Save</button></form></div>"
                 (apply str (for [[id a] (:agents ag)] (agent-card ag session id a))))
           :session session)))

(defn- agents-form->settings
  "The settings form as changes to an agent's settings."
  [params]
  (let [num (fn [k] (some-> (get params k) str/trim not-empty parse-double))
        kind (fn [k extra]
               (let [n (clojure.core/name k)]
                 (cond-> {:on? (some? (get params (str n ".on")))
                          :model (get params (str n ".model"))}
                   (num (str n ".turns")) (assoc :turns (long (num (str n ".turns"))))
                   (and extra (num (str n "." extra))) (assoc (keyword extra) (long (num (str n "." extra)))))))]
    (cond-> {:enabled? (some? (get params "enabled"))
             :daily (kind :daily "at-hour") :hourly (kind :hourly "every-min") :quick (kind :quick "every-min")}
      (num "daily-cap") (assoc :daily-cap (num "daily-cap")))))

;; ---------------------------------------------------------------------------
;; Access tokens, for agents

(defn- mcp-url [auth-config]
  (str (str/replace (str (:base-url auth-config)) #"/+$" "") "/mcp"))

(defn- tokens-page
  "Your tokens, a form to make one, and, just after making one, the token
  itself (`made`) with how to give it to an agent."
  [accts auth-config request made]
  (let [session (with-csrf (:session request))
        a       (account-of accts request)
        url     (mcp-url auth-config)
        rows    (for [{:keys [id label created]} (accounts/tokens accts (:sub a))]
                  (str "<tr><td>" (esc label) "</td><td class=\"date\">" (esc (day created)) "</td>"
                       "<td class=\"right\"><form method=\"post\" action=\"/auth/tokens/revoke\">" (csrf-field session)
                       "<input type=\"hidden\" name=\"id\" value=\"" (esc id) "\">"
                       "<button class=\"small danger\" type=\"submit\">Revoke</button></form></td></tr>"))]
    (assoc (html {:title "gensymbiosis: connect an AI agent" :account a :session session}
                 "<a class=\"crumb\" href=\"/auth\">&larr; Back</a><h1>Connect an AI agent</h1>"
                 "<p class=\"lede\">An agent (Claude, or any MCP client) can use this game as you: look at the worlds,"
                 " read genomes and run experiments on copies, the things you can do here. It can't"
                 " change the live worlds. Give it an access token; you can revoke one at any time.</p>"
                 (when made
                   (str "<div class=\"card\"><div class=\"notice ok\"><strong>Your new token, \"" (esc (:label made))
                        "\".</strong> Copy it now: it won't be shown again. Anyone who has it can act for you"
                        " here, so keep it like a password.</div>"
                        "<pre>" (esc (:token made)) "</pre>"
                        "<h2>For Claude Code</h2><pre>claude mcp add --transport http gensymbiosis " (esc url)
                        " --header \"Authorization: Bearer " (esc (:token made)) "\"</pre>"
                        "<h2>For other MCP clients</h2>"
                        "<p>A Streamable HTTP server at <code>" (esc url) "</code> with the"
                        " header <code>Authorization: Bearer &lt;token&gt;</code>, for example:</p>"
                        "<pre>{\"mcpServers\": {\"gensymbiosis\": {\"type\": \"http\", \"url\": \"" (esc url)
                        "\",\n  \"headers\": {\"Authorization\": \"Bearer " (esc (:token made)) "\"}}}}</pre></div>"))
                 "<div class=\"card\"><h2>Make a token</h2><form class=\"row\" method=\"post\" action=\"/auth/tokens\">"
                 (csrf-field session)
                 "<input type=\"text\" name=\"label\" maxlength=\"60\" aria-label=\"Label\" placeholder=\"A label, e.g. Claude on my laptop\">"
                 "<button type=\"submit\">Make a token</button></form></div>"
                 (if (seq rows)
                   (str "<div class=\"card flush\"><table><tr><th>Your tokens</th><th>Made</th><th></th></tr>"
                        (apply str rows) "</table></div>")
                   "<div class=\"card empty\">None yet. Make one above.</div>"))
           :session session)))

(declare csrf-ok? redirect)

(defn- approved-only [accts f]
  (fn [request]
    (let [a (account-of accts request)]
      (if (= :approved (:status a))
        (f request a)
        (redirect "/auth")))))

(defn- make-token [accts auth-config]
  (approved-only accts
                 (fn [request a]
                   (if-not (csrf-ok? request)
                     {:status 403 :body {:error "bad or missing CSRF token"}}
                     (let [r (accounts/mint-token! accts (:sub a) (get-in request [:form-params "label"]))]
                       (if (:error r)
                         {:status 400 :body r}
                         (do (log/info (:email a) "made access token" (:id r))
                             (tokens-page accts auth-config request r))))))))

(defn- revoke-token [accts]
  (approved-only accts
                 (fn [request a]
                   (if-not (csrf-ok? request)
                     {:status 403 :body {:error "bad or missing CSRF token"}}
                     (let [id (get-in request [:form-params "id"])]
                       (when (accounts/revoke-token! accts (:sub a) id)
                         (log/info (:email a) "revoked access token" id))
                       (redirect "/auth/tokens"))))))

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

(defn- agents-action
  "An admin's POST to the agents page: check the admin and the CSRF
  token, do `f` (fn [request params] -> nil or {:ok? :text}), and show the
  page again."
  [accts ag f]
  (fn [request]
    (let [a (account-of accts request)]
      (cond
        (not (:admin? a))        {:status 403 :body {:error "admins only"}}
        (not (csrf-ok? request)) {:status 403 :body {:error "bad or missing CSRF token"}}
        :else (let [params (:form-params request)
                    id     (get params "id")]
                (if (and id (not ((:agents ag) id)))
                  {:status 404 :body {:error "no such agent"}}
                  (let [note (f request params)]
                    (log/info (:email a) "changed the agents:" (:uri request) id)
                    (if note
                      (agents-page accts ag request note)
                      (redirect "/auth/agents")))))))))

(defn- agents-routes [accts ag system]
  [["/agents" {:get {:handler (fn [request]
                                (if (:admin? (account-of accts request))
                                  (agents-page accts ag request)
                                  (redirect "/auth")))}}]
   ["/agents/settings" {:post {:handler (agents-action accts ag (fn [_ p] (agents/set-settings! ag (get p "id") (agents-form->settings p)) nil))}}]
   ["/agents/global" {:post {:handler (agents-action accts ag (fn [_ p] (agents/set-global! ag {:monthly-cap (some-> (get p "monthly-cap") parse-double)}) nil))}}]
   ["/agents/prompt" {:post {:handler (agents-action accts ag (fn [_ p] (agents/set-prompt! ag (get p "id") (when-not (get p "reset") (get p "text"))) nil))}}]
   ["/agents/run" {:post {:handler (agents-action accts ag (fn [_ p]
                                                             (if-let [why (agents/check-in-now! ag system (get p "id"))]
                                                               {:ok? false :text (str "Not now: " why ".")}
                                                               {:ok? true :text "Checking in. Reload in a minute to see how it went."})))}}]])

(defn- profiles-page [accts request & [note]]
  (let [session (with-csrf (:session request))
        rec     (profiling/recording)
        fs      (profiling/files)]
    (assoc (html {:title "gensymbiosis: profiles" :account (account-of accts request) :session session :width :wide}
                 "<a class=\"crumb\" href=\"/auth\">&larr; Back</a><h1>Profiles</h1>"
                 "<p class=\"lede\">Recordings of where the server spends its time, with the JVM's Flight Recorder."
                 " A recording samples every thread's stack every 10-20 ms, plus garbage collection, allocation and locks,"
                 " for a percent or two of CPU while it runs. Read one with <code>jfr view hot-methods FILE</code>"
                 " or JDK Mission Control.</p>"
                 (when note (str "<div class=\"notice " (if (:ok? note) "ok" "bad") "\">" (esc (:text note)) "</div>"))
                 "<div class=\"card\">"
                 (if rec
                   (str "<h2>Recording</h2><p>" (esc (:name rec)) ": started " (esc (when-text (:started rec)))
                        ", ends " (esc (when-text (:ends rec))) ".</p>"
                        "<form method=\"post\" action=\"/auth/profiles/stop\">" (csrf-field session)
                        "<button type=\"submit\">Stop now and keep it</button></form>")
                   (str "<h2>Record</h2>"
                        "<form class=\"row\" method=\"post\" action=\"/auth/profiles/start\">" (csrf-field session)
                        "<label>Minutes <input type=\"number\" name=\"minutes\" min=\"1\" max=\"" profiling/max-minutes "\" value=\"30\"></label> "
                        "<button type=\"submit\">Start recording</button></form>"))
                 "</div>"
                 "<div class=\"card\"><h2>Recordings</h2>"
                 (if (empty? fs)
                   "<p>None yet.</p>"
                   (str "<table><tr><th>File</th><th>Size</th><th>Written</th></tr>"
                        (apply str (for [{:keys [name bytes modified]} fs]
                                     (str "<tr><td><a href=\"/auth/profiles/file/" (esc name) "\">" (esc name) "</a></td>"
                                          "<td>" (profiling/size-label bytes) "</td><td>" (esc (when-text modified)) "</td></tr>")))
                        "</table>"))
                 "<p class=\"lede\">The last " profiling/keep-files " are kept.</p></div>")
           :session session)))

(defn- profiles-action [accts f]
  (fn [request]
    (let [a (account-of accts request)]
      (cond
        (not (:admin? a))        {:status 403 :body {:error "admins only"}}
        (not (csrf-ok? request)) {:status 403 :body {:error "bad or missing CSRF token"}}
        :else (do (log/info (:email a) "profiles:" (:uri request))
                  (profiles-page accts request (f (:form-params request))))))))

(defn- profiles-routes [accts]
  [["/profiles" {:get {:handler (fn [request]
                                  (if (:admin? (account-of accts request))
                                    (profiles-page accts request)
                                    (redirect "/auth")))}}]
   ["/profiles/start" {:post {:handler (profiles-action accts (fn [p]
                                                                (if-let [why (profiling/start! (some-> (get p "minutes") parse-long))]
                                                                  {:ok? false :text (str "Not now: " why ".")}
                                                                  {:ok? true :text "Recording. The file appears below when it ends."})))}}]
   ["/profiles/stop" {:post {:handler (profiles-action accts (fn [_]
                                                               (if-let [why (profiling/stop!)]
                                                                 {:ok? false :text (str "Not now: " why ".")}
                                                                 {:ok? true :text "Stopped. The file is below."})))}}]
   ["/profiles/file/:name" {:get {:handler (fn [request]
                                             (let [f (profiling/file (get-in request [:path-params :name]))]
                                               (cond
                                                 (not (:admin? (account-of accts request))) {:status 403 :body {:error "admins only"}}
                                                 (nil? f) {:status 404 :body {:error "no such recording"}}
                                                 :else {:status  200
                                                        :headers {"Content-Type" "application/octet-stream"
                                                                  "Content-Disposition" (str "attachment; filename=\"" (.getName ^java.io.File f) "\"")
                                                                  "Cache-Control" "no-store"}
                                                        :body    f})))}}]])

(defn routes [{:keys [config accounts] ag :agents :as system}]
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
        ["/admin/decide" {:post {:handler (decide accounts)}}]
        ["/tokens" {:get  {:handler (approved-only accounts (fn [request _] (tokens-page accounts auth-config request nil)))}
                    :post {:handler (make-token accounts auth-config)}}]
        ["/tokens/revoke" {:post {:handler (revoke-token accounts)}}]
        (when ag (agents-routes accounts ag system))
        (profiles-routes accounts)]])))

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

(defn- bearer [request]
  (some->> (get-in request [:headers "authorization"]) (re-matches #"(?i)Bearer\s+(\S+)") second))

(defn token-account
  "The approved account whose access token the request carries (with
  :token-id), or nil."
  [accts request]
  (let [a (some->> (bearer request) (accounts/token-account accts))]
    (when (= :approved (:status a)) a)))

(def token-gets
  "What an access token may GET, besides the exports under /api/export/:
  looking, never changing."
  #{"/openapi.json" "/api/mode" "/api/life" "/api/environments" "/api/watch"
    "/api/lab/organisms" "/api/lab/organism"})

(def token-posts
  "What an access token may POST: /mcp, and the lab's experiments, which
  run on copies of a world and leave it alone."
  #{"/mcp" "/api/lab/sandbox" "/api/lab/forecast" "/api/lab/sweep" "/api/lab/tournament"})

(defn token-path?
  "May an access token be used for this request? Only for agents and
  scripts that look and experiment: see token-gets and token-posts."
  [{:keys [request-method uri]}]
  (case request-method
    (:get :head) (boolean (or (token-gets uri) (str/starts-with? uri "/api/export/")))
    :post        (contains? token-posts uri)
    false))

(defn wrap-gate
  "Let a request through only with an approved account (and put that
  account on the request as ::account), or to an open path. On the routes
  token-path? allows, an access token of an approved account will do
  instead of the session, within `limiter`'s limits for that account."
  ([handler accts] (wrap-gate handler accts (limits/rate-limiter)))
  ([handler accts limiter]
   (fn [request]
     (let [t (when (token-path? request) (token-account accts request))
           a (or t (account-of accts request))]
       (cond
         t                            (limits/limited limiter (:sub t) #(handler (assoc request ::account t)))
         (open-path? (:uri request))  (handler (cond-> request a (assoc ::account a)))
         (= :approved (:status a))    (handler (assoc request ::account a))
         (page-load? request)         (redirect "/auth")
         (token-path? request)
         {:status 401 :headers {"Content-Type" "application/json" "WWW-Authenticate" "Bearer"}
          :body "{\"error\":\"sign in, or send an access token (make one at /auth: Connect an AI agent)\"}"}
         :else {:status 401 :headers {"Content-Type" "application/json"}
                :body "{\"error\":\"sign in first, at /auth\"}"})))))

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

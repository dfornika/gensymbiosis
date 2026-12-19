(ns gensymbiosis.http.auth-test
  "Signing in with Google (faked), waiting to be let in, and letting in."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.config :as config]
            [gensymbiosis.google :as google]
            [gensymbiosis.system :as system]
            [muuntaja.core :as m])
  (:import [java.io InputStream]
           [java.net URLDecoder URLEncoder]
           [java.time Instant]
           [java.util Base64]))

(def client-id "test-client.apps.googleusercontent.com")

(defn- jwt
  "An unsigned JWT with these claims: enough, since the server takes the
  ID token straight from Google's token endpoint and checks only claims."
  [claims]
  (let [enc #(.encodeToString (.withoutPadding (Base64/getUrlEncoder)) (.getBytes ^String % "UTF-8"))]
    (str (enc "{\"alg\":\"none\"}") "." (enc (slurp (m/encode "application/json" claims))) ".")))

(defn- claims [who nonce & {:as more}]
  (merge {:iss "https://accounts.google.com" :aud client-id
          :exp (+ 600 (.getEpochSecond (Instant/now)))
          :nonce nonce :sub (str "sub-" who) :email (str who "@example.org")
          :email_verified true :name (str/capitalize who)}
         more))

(defn auth-config
  "Sign-in settings for tests. `who` is an atom holding [name extra-claims]
  for the next sign-in; the fake Google exchange reads it and the nonce."
  [who & {:as more}]
  (merge {:google?        true
          :base-url       "https://game.example.org"
          :client-id      client-id
          :client-secret  "secret"
          :session-secret "0123456789abcdef0123456789abcdef"
          :admins         "boss@example.org"
          :allow          "friend@example.org"
          :exchange       (fn [_ code]
                            (let [[n extra] @who]
                              (if (= code "good-code")
                                (google/claims (jwt (apply claims n (::nonce extra) (mapcat identity (dissoc extra ::nonce)))))
                                {:error "bad code"})))}
         more))

(defn- test-system [cfg]
  (system/init (merge {:http {:host "127.0.0.1" :port 0} :store {}
                       :evolve {:enabled? false :guard? true :timeout-ms 1000}}
                      cfg)))

;; A tiny browser: one cookie jar per client.

(defn- browser [] (atom {}))

(defn- go
  ([sys b method uri] (go sys b method uri nil))
  ([sys b method uri form]
   (let [[path query] (str/split uri #"\?" 2)
         cookie (str/join "; " (for [[k v] @b] (str k "=" v)))
         resp   (@(:handler sys)
                 (cond-> {:request-method method :uri path :query-string query
                          :scheme :https :server-name "game.example.org" :server-port 443
                          :headers (cond-> {"accept" "application/json"}
                                     (seq @b) (assoc "cookie" cookie))}
                   form (-> (assoc :body (io/input-stream
                                          (.getBytes (str/join "&" (for [[k v] form]
                                                                     (str (name k) "=" (URLEncoder/encode (str v) "UTF-8"))))
                                                     "UTF-8")))
                            (assoc-in [:headers "content-type"] "application/x-www-form-urlencoded"))))]
     (doseq [c (let [h (get-in resp [:headers "Set-Cookie"])] (if (string? h) [h] h))
             :let [[kv & attrs] (str/split c #";\s*")
                   [k v] (str/split kv #"=" 2)]]
       (if (some #(re-find #"(?i)^max-age=0$|^expires=Thu, 01 Jan 1970" %) attrs)
         (swap! b dissoc k)
         (swap! b assoc k v)))
     (update resp :body #(cond (instance? InputStream %) (slurp %) :else %)))))

(defn- location [resp] (get-in resp [:headers "Location"]))

(defn- json [resp] (m/decode "application/json" (:body resp)))

(defn- sign-in!
  "Go through the whole sign-in as `who`. Returns the callback's response."
  [sys b who-atom who & {:as extra}]
  (let [r     (go sys b :get "/auth/sign-in")
        url   (location r)
        q     (into {} (for [p (str/split (second (str/split url #"\?" 2)) #"&")
                             :let [[k v] (str/split p #"=" 2)]]
                         [k (URLDecoder/decode v "UTF-8")]))]
    (reset! who-atom [who (merge {::nonce (get q "nonce")} extra)])
    (go sys b :get (str "/auth/callback?code=good-code&state=" (URLEncoder/encode (get q "state") "UTF-8")))))

(defn- csrf [sys b] (get-in (json (go sys b :get "/api/mode")) [:user :csrf]))

(defn- admin-csrf [sys b]
  (second (re-find #"name=\"csrf\" value=\"([^\"]+)\"" (:body (go sys b :get "/auth/admin")))))

(deftest everything-but-health-and-auth-needs-an-approved-account
  (let [who (atom nil)
        sys (test-system {:public? true :auth (auth-config who)})
        b   (browser)]
    (try
      (is (= 200 (:status (go sys b :get "/health"))))
      (is (= 302 (:status (go sys b :get "/ui/"))))
      (is (= "/auth" (location (go sys b :get "/ui/"))))
      (is (= 401 (:status (go sys b :get "/api/life"))))
      (is (= 401 (:status (go sys b :get "/api/mode"))))
      (let [page (go sys b :get "/auth")]
        (is (= 200 (:status page)))
        (is (str/includes? (:body page) "Sign in with Google")))
      (testing "off to Google with a state and a nonce"
        (let [url (location (go sys b :get "/auth/sign-in"))]
          (is (str/starts-with? url "https://accounts.google.com/o/oauth2/v2/auth?"))
          (is (str/includes? url (str "redirect_uri=" (URLEncoder/encode "https://game.example.org/auth/callback" "UTF-8"))))
          (is (str/includes? url "scope=openid+email+profile"))))
      (finally (system/stop sys)))))

(deftest a-stranger-waits-until-an-admin-lets-them-in
  (let [who  (atom nil)
        file (str (java.io.File/createTempFile "accounts" ".edn"))
        _    (io/delete-file file)
        cfg  {:public? true :auth (auth-config who :accounts-file file)}
        sys  (test-system cfg)
        anna (browser)
        boss (browser)]
    (try
      (testing "a stranger's first sign-in makes a pending account"
        (is (= "/auth" (location (sign-in! sys anna who "anna"))))
        (is (str/includes? (:body (go sys anna :get "/auth")) "on the list to be let in"))
        (is (= 401 (:status (go sys anna :get "/api/life"))))
        (is (= "/auth" (location (go sys anna :get "/ui/")))))
      (testing "an admin is let in at once, and sees them"
        (is (= "/ui/" (location (sign-in! sys boss who "boss"))))
        (is (= 200 (:status (go sys boss :get "/api/life"))))
        (is (true? (get-in (json (go sys boss :get "/api/mode")) [:user :admin])))
        (is (str/includes? (:body (go sys boss :get "/auth/admin")) "anna@example.org")))
      (testing "only an admin, with the form's CSRF token, can let them in"
        (is (= "/auth" (location (go sys anna :get "/auth/admin"))))
        (is (= 403 (:status (go sys anna :post "/auth/admin/decide" {:sub "sub-anna" :status "approved"
                                                                      :csrf (admin-csrf sys anna)}))))
        (is (= 403 (:status (go sys boss :post "/auth/admin/decide" {:sub "sub-anna" :status "approved"}))))
        (is (= 403 (:status (go sys boss :post "/auth/admin/decide" {:sub "sub-anna" :status "approved"
                                                                      :csrf "not-it"}))))
        (is (= 302 (:status (go sys boss :post "/auth/admin/decide" {:sub "sub-anna" :status "approved"
                                                                      :csrf (admin-csrf sys boss)})))))
      (testing "once let in, they can play, at once"
        (is (= 200 (:status (go sys anna :get "/api/life"))))
        (is (= {:email "anna@example.org" :name "Anna" :admin false}
               (dissoc (:user (json (go sys anna :get "/api/mode"))) :csrf))))
      (testing "and a rejection counts at once too"
        (go sys boss :post "/auth/admin/decide" {:sub "sub-anna" :status "rejected" :csrf (admin-csrf sys boss)})
        (is (= 401 (:status (go sys anna :get "/api/life"))))
        (is (str/includes? (:body (go sys anna :get "/auth")) "isn't one that's been let in")))
      (testing "accounts survive a restart"
        (system/stop sys)
        (let [sys2 (test-system cfg)]
          (try
            (is (= :rejected (:status (accounts/account (:accounts sys2) "sub-anna"))))
            (is (= 401 (:status (go sys2 anna :get "/api/life"))) "her cookie still works, her account doesn't")
            (is (= 200 (:status (go sys2 boss :get "/api/life"))) "sessions outlive a restart")
            (finally (system/stop sys2)))))
      (testing "signing out"
        (let [sys3 (test-system cfg)]
          (try
            (is (= 302 (:status (go sys3 boss :post "/auth/sign-out" {:csrf (csrf sys3 boss)}))))
            (is (= 401 (:status (go sys3 boss :get "/api/life"))))
            (finally (system/stop sys3)))))
      (finally (system/stop sys) (io/delete-file file true)))))

(deftest the-allow-list-lets-people-straight-in
  (let [who (atom nil)
        sys (test-system {:public? true :auth (auth-config who)})
        b   (browser)]
    (try
      (is (= "/ui/" (location (sign-in! sys b who "friend"))))
      (is (= 200 (:status (go sys b :get "/api/life"))))
      (finally (system/stop sys)))))

(defn- page-csrf [body] (second (re-find #"name=\"csrf\" value=\"([^\"]+)\"" body)))

(deftest people-make-tokens-for-their-agents
  (let [who (atom nil)
        sys (test-system {:public? true :auth (auth-config who)})
        b   (browser)
        s   (browser)]
    (try
      (testing "not for someone still waiting"
        (sign-in! sys s who "stranger")
        (is (= "/auth" (location (go sys s :get "/auth/tokens")))))
      (sign-in! sys b who "friend")
      (is (str/includes? (:body (go sys b :get "/auth")) "/auth/tokens"))
      (let [page (go sys b :get "/auth/tokens")]
        (is (= 200 (:status page)))
        (is (str/includes? (:body page) "None yet"))
        (testing "a form without its CSRF token is refused"
          (is (= 403 (:status (go sys b :post "/auth/tokens" {:label "Claude"}))))
          (is (= 403 (:status (go sys b :post "/auth/tokens" {:label "Claude" :csrf "wrong"})))))
        (let [made  (go sys b :post "/auth/tokens" {:label "Claude <laptop>" :csrf (page-csrf (:body page))})
              token (re-find #"gsb_[A-Za-z0-9_-]+" (:body made))]
          (is (= 200 (:status made)))
          (is (= "no-store" (get-in made [:headers "Cache-Control"])))
          (is (some? token) "shown once, on the page that made it")
          (is (str/includes? (:body made) "claude mcp add --transport http gensymbiosis https://game.example.org/mcp"))
          (is (str/includes? (:body made) "Claude &lt;laptop&gt;") "labels are escaped")
          (let [listing (go sys b :get "/auth/tokens")
                id      (second (re-find #"name=\"id\" value=\"([^\"]+)\"" (:body listing)))]
            (is (not (str/includes? (:body listing) token)) "and never again")
            (is (some? id))
            (is (= 403 (:status (go sys b :post "/auth/tokens/revoke" {:id id}))))
            (is (= "/auth/tokens" (location (go sys b :post "/auth/tokens/revoke"
                                                {:id id :csrf (page-csrf (:body listing))}))))
            (is (str/includes? (:body (go sys b :get "/auth/tokens")) "None yet")))))
      (finally (system/stop sys)))))

(deftest sign-ins-that-dont-check-out
  (let [who (atom nil)
        sys (test-system {:public? true :auth (auth-config who)})]
    (try
      (testing "a callback this browser didn't start"
        (let [b (browser)
              r (go sys b :get "/auth/callback?code=good-code&state=made-up")]
          (is (str/starts-with? (location r) "/auth?error="))
          (is (= 401 (:status (go sys b :get "/api/life"))))))
      (testing "the wrong nonce, an unverified email, someone else's client, an expired token"
        (doseq [extra [{::nonce "not-ours"}
                       {:email_verified false}
                       {:aud "someone-else"}
                       {:exp 1}
                       {:iss "https://evil.example"}]]
          (let [b (browser)
                r (if (::nonce extra)
                    (let [url (location (go sys b :get "/auth/sign-in"))
                          state (second (re-find #"state=([^&]+)" url))]
                      (reset! who ["eve" extra])
                      (go sys b :get (str "/auth/callback?code=good-code&state=" state)))
                    (sign-in! sys b who "eve" extra))]
            (is (str/starts-with? (str (location r)) "/auth?error=") (pr-str extra))
            (is (= 401 (:status (go sys b :get "/api/life")))))))
      (testing "Google said no"
        (let [b (browser)
              url (location (go sys b :get "/auth/sign-in"))
              state (second (re-find #"state=([^&]+)" url))]
          (is (str/starts-with? (location (go sys b :get (str "/auth/callback?error=access_denied&state=" state)))
                                "/auth?error="))))
      (finally (system/stop sys)))))

(deftest public-mode-wont-start-without-its-settings
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"GOOGLE_CLIENT_ID"
                        (config/validate! {:public? true :auth {:base-url "https://x.org"
                                                                :client-secret "s"
                                                                :session-secret (apply str (repeat 32 "x"))}})))
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"SESSION_SECRET"
                        (config/validate! {:public? true :auth {:base-url "https://x.org" :client-id "c"
                                                                :client-secret "s" :session-secret "short"}})))
  (is (map? (config/validate! {:public? false}))) "local mode needs none of it")

(deftest the-base-url-may-open-websockets
  (is (= "http://10.0.0.5:8080,https://game.example.org"
         (get-in (config/with-base-origin {:http {:allowed-origins "http://10.0.0.5:8080"}
                                           :auth {:base-url "https://game.example.org/"}})
                 [:http :allowed-origins]))))

(deftest google-claims-are-checked
  (let [ok (claims "zed" "n1")
        chk #(google/check % {:client-id client-id :nonce "n1" :now (.getEpochSecond (Instant/now))})]
    (is (= {:ok {:sub "sub-zed" :email "zed@example.org" :name "Zed"}} (chk ok)))
    (is (:error (chk (assoc ok :nonce "n2"))))
    (is (:error (chk (dissoc ok :email))))
    (is (:error (chk (assoc ok :email_verified "true"))) "only a real true")
    (is (= ok (google/claims (jwt ok))))))

(deftest admins-run-the-server-agents
  (let [who  (atom nil)
        file (str (java.io.File/createTempFile "accounts" ".edn"))
        _    (io/delete-file file)
        sys  (test-system {:public? true :auth (auth-config who :accounts-file file)})
        anna (browser)
        boss (browser)
        page #(:body (go sys boss :get "/auth/agents"))
        form-csrf #(second (re-find #"name=\"csrf\" value=\"([^\"]+)\"" (page)))]
    (try
      (sign-in! sys boss who "boss")
      (sign-in! sys anna who "anna")
      (testing "an admin finds them from the start page"
        (is (str/includes? (:body (go sys boss :get "/auth")) "/auth/agents"))
        (is (str/includes? (page) "The Overseer"))
        (is (str/includes? (page) "GENSYMBIOSIS_AGENTS isn") "it says agents are off on this server"))
      (testing "nobody else does"
        (is (= "/auth" (location (go sys anna :get "/auth/agents"))))
        (is (= 403 (:status (go sys anna :post "/auth/agents/settings" {:id "overseer" :enabled "on"}))))
        (is (= 403 (:status (go sys boss :post "/auth/agents/settings" {:id "overseer" :enabled "on"})))
            "not without the form's CSRF token"))
      (testing "the settings form turns it on and picks its models"
        (is (= 302 (:status (go sys boss :post "/auth/agents/settings"
                                {:id "overseer" :enabled "on" :daily-cap "0.5" :csrf (form-csrf)
                                 :daily.on "on" :daily.model "haiku-5.5" :daily.turns "6" :daily.at-hour "9"
                                 :hourly.on "on" :hourly.model "nova-lite" :hourly.turns "4" :hourly.every-min "120"
                                 :quick.model "haiku-5.5" :quick.turns "3" :quick.every-min "20"}))))
        (let [s (gensymbiosis.agents/settings (:agents sys) "overseer")]
          (is (true? (:enabled? s)))
          (is (= 0.5 (:daily-cap s)))
          (is (= {:on? true :model "nova-lite" :turns 4 :every-min 120} (:hourly s)))
          (is (false? (get-in s [:quick :on?])))
          (is (= 9 (get-in s [:daily :at-hour])))))
      (testing "the prompt can be the server's own, and go back to the default"
        (go sys boss :post "/auth/agents/prompt" {:id "overseer" :text "Be brief." :csrf (form-csrf)})
        (is (str/includes? (page) "Be brief."))
        (is (str/includes? (page) "this server's own"))
        (go sys boss :post "/auth/agents/prompt" {:id "overseer" :reset "1" :text "x" :csrf (form-csrf)})
        (is (str/includes? (page) "You are the Overseer")))
      (testing "checking in now says why not, with agents off"
        (is (str/includes? (:body (go sys boss :post "/auth/agents/run" {:id "overseer" :csrf (form-csrf)}))
                           "agents are off on this server")))
      (testing "no such agent"
        (is (= 404 (:status (go sys boss :post "/auth/agents/run" {:id "nobody" :csrf (form-csrf)})))))
      (finally (system/stop sys) (io/delete-file file true)))))

(deftest admins-record-profiles-of-the-server
  (let [who  (atom nil)
        file (str (java.io.File/createTempFile "accounts" ".edn"))
        _    (io/delete-file file)
        sys  (test-system {:public? true :auth (auth-config who :accounts-file file)})
        anna (browser)
        boss (browser)
        page #(:body (go sys boss :get "/auth/profiles"))
        form-csrf #(second (re-find #"name=\"csrf\" value=\"([^\"]+)\"" (page)))]
    (try
      (sign-in! sys boss who "boss")
      (sign-in! sys anna who "anna")
      (testing "an admin finds it from the start page; nobody else does"
        (is (str/includes? (:body (go sys boss :get "/auth")) "/auth/profiles"))
        (is (= "/auth" (location (go sys anna :get "/auth/profiles"))))
        (is (= 403 (:status (go sys anna :post "/auth/profiles/start" {:minutes "1"}))))
        (is (= 403 (:status (go sys boss :post "/auth/profiles/start" {:minutes "1"})))
            "not without the form's CSRF token"))
      (testing "a recording starts, can't start twice, and stops into a file"
        (is (str/includes? (:body (go sys boss :post "/auth/profiles/start" {:minutes "1" :csrf (form-csrf)})) "Recording."))
        (is (str/includes? (page) "Stop now and keep it"))
        (is (str/includes? (:body (go sys boss :post "/auth/profiles/start" {:minutes "1" :csrf (form-csrf)}))
                           "a recording is running already"))
        (Thread/sleep 1500)
        (let [name (:name (gensymbiosis.profiling/recording))]
          (is (str/includes? (:body (go sys boss :post "/auth/profiles/stop" {:csrf (form-csrf)})) "Stopped."))
          (is (str/includes? (page) name))
          (testing "and the admin can download it: a JFR file"
            (let [r (go sys boss :get (str "/auth/profiles/file/" name))
                  bs (with-open [in (io/input-stream (:body r))] (.readNBytes in 4))]
              (is (= 200 (:status r)))
              (is (= "FLR" (String. bs 0 3 "US-ASCII")))))
          (is (= 403 (:status (go sys anna :get (str "/auth/profiles/file/" name)))))
          (is (= 404 (:status (go sys boss :get "/auth/profiles/file/..%2Faccounts.edn"))))))
      (finally (gensymbiosis.profiling/stop!) (system/stop sys) (io/delete-file file true)))))

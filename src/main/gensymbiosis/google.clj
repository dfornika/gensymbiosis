(ns gensymbiosis.google
  "Signing in with Google: OpenID Connect, the authorization code flow.

  The page sends the browser to Google with a random state and nonce kept
  in its session. Google sends it back to /auth/callback with a code, and
  the server trades the code for an ID token straight from Google's token
  endpoint, over TLS. Because the token comes from Google directly and not
  through the browser, the OpenID Connect spec (Core 1.0, 3.1.3.7) lets
  that TLS connection stand in for checking the token's signature. The
  claims are still checked: who issued it, who it's for, that it hasn't
  expired, that the nonce is ours and that Google has verified the email.

  No password ever reaches this server."
  (:require [clojure.string :as str]
            [jsonista.core :as json])
  (:import [java.net URI URLEncoder]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.nio.charset StandardCharsets]
           [java.security SecureRandom]
           [java.time Duration]
           [java.util Base64]))

(def authorization-endpoint "https://accounts.google.com/o/oauth2/v2/auth")
(def token-endpoint "https://oauth2.googleapis.com/token")
(def issuers #{"https://accounts.google.com" "accounts.google.com"})

(defn random-token
  "32 random bytes, URL-safe base64: for states, nonces and CSRF tokens."
  []
  (let [b (byte-array 32)]
    (.nextBytes (SecureRandom.) b)
    (.encodeToString (.withoutPadding (Base64/getUrlEncoder)) b)))

(defn- form [m]
  (str/join "&" (for [[k v] m]
                  (str (URLEncoder/encode (name k) StandardCharsets/UTF_8) "="
                       (URLEncoder/encode (str v) StandardCharsets/UTF_8)))))

(defn redirect-uri
  "Where Google sends people back: the server's public address plus
  /auth/callback. Register exactly this in the Google Cloud console."
  [base-url]
  (str (str/replace base-url #"/+$" "") "/auth/callback"))

(defn authorization-url
  "The Google page to send someone to, to sign in."
  [{:keys [client-id base-url]} state nonce]
  (str authorization-endpoint "?"
       (form {:response_type "code"
              :client_id     client-id
              :redirect_uri  (redirect-uri base-url)
              :scope         "openid email profile"
              :state         state
              :nonce         nonce
              :prompt        "select_account"})))

(defn claims
  "The claims in an ID token (a JWT), unchecked."
  [id-token]
  (let [[_ payload] (str/split (str id-token) #"\.")]
    (when payload
      (json/read-value (String. (.decode (Base64/getUrlDecoder) ^String payload) StandardCharsets/UTF_8)
                       json/keyword-keys-object-mapper))))

(defn check
  "Check the claims from an ID token: {:ok {:sub :email :name}} or
  {:error why}. `now` is in seconds since the epoch."
  [c {:keys [client-id nonce now]}]
  (cond
    (not (map? c))                         {:error "no ID token"}
    (not (issuers (:iss c)))               {:error "not issued by Google"}
    (not= client-id (:aud c))              {:error "not issued for this app"}
    (not (and (number? (:exp c)) (< now (:exp c)))) {:error "expired"}
    (or (nil? nonce) (not= nonce (:nonce c))) {:error "the sign-in doesn't match this browser's"}
    (str/blank? (:sub c))                  {:error "no subject"}
    (str/blank? (:email c))                {:error "no email"}
    (not (true? (:email_verified c)))      {:error "Google hasn't verified this email"}
    :else {:ok {:sub (:sub c) :email (:email c) :name (or (:name c) (:email c))}}))

(defonce ^:private client
  (delay (-> (HttpClient/newBuilder) (.connectTimeout (Duration/ofSeconds 10)) .build)))

(defn exchange!
  "Trade an authorization code for Google's tokens. Returns the claims of
  the ID token, or {:error why}."
  [{:keys [client-id client-secret base-url]} code]
  (try
    (let [req  (-> (HttpRequest/newBuilder (URI. token-endpoint))
                   (.timeout (Duration/ofSeconds 15))
                   (.header "Content-Type" "application/x-www-form-urlencoded")
                   (.header "Accept" "application/json")
                   (.POST (HttpRequest$BodyPublishers/ofString
                           (form {:grant_type    "authorization_code"
                                  :code          code
                                  :client_id     client-id
                                  :client_secret client-secret
                                  :redirect_uri  (redirect-uri base-url)})))
                   .build)
          resp (.send ^HttpClient @client req (HttpResponse$BodyHandlers/ofString))
          body (json/read-value (.body resp) json/keyword-keys-object-mapper)]
      (if (= 200 (.statusCode resp))
        (or (claims (:id_token body)) {:error "no ID token in Google's answer"})
        {:error (str "Google said " (.statusCode resp) ": " (or (:error_description body) (:error body)))}))
    (catch Exception e
      {:error (str "couldn't reach Google: " (ex-message e))})))

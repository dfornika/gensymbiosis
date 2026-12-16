(ns gensymbiosis.ui.api
  "Talking to the gensymbiosis server. Everything is same-origin.")

(defn request
  "fetch `path`. Returns a promise of {:status n :body data}, with JSON
  object keys as keywords. `body` is Clojure data sent as JSON."
  ([method path] (request method path {}))
  ([method path {:keys [body token]}]
   (let [headers (cond-> {"Accept" "application/json"}
                   (some? body) (assoc "Content-Type" "application/json")
                   (seq token)  (assoc "Authorization" (str "Bearer " token)))
         opts    (cond-> {:method method :headers headers}
                   (some? body) (assoc :body (js/JSON.stringify (clj->js body))))]
     (-> (js/fetch path (clj->js opts))
         (.then (fn [resp]
                  (-> (.text resp)
                      (.then (fn [text]
                               {:status (.-status resp)
                                :body (when (seq text)
                                        (try (js->clj (js/JSON.parse text) :keywordize-keys true)
                                             (catch :default _ text)))})))))))))

(defn defs [] (request "GET" "/api/defs"))

(defn check-token
  "Does the server take `token` for changes? Resolves to 200 (yes), 401
  (no), 403 (changes are off on this server) or another status."
  [token]
  (request "GET" "/api/token" {:token token}))

(defn log [] (request "GET" "/api/log"))

(defn changes
  "Long poll: resolves when there are events after the first `after`, or
  after `wait` seconds."
  [after wait]
  (request "GET" (str "/api/changes?after=" after "&wait=" wait)))

(defn define! [token def-name source examples]
  (request "PUT" (str "/api/defs/" def-name)
           {:token token
            :body (cond-> {:source source} (some? examples) (assoc :examples examples))}))

(defn rollback! [token def-name]
  (request "POST" (str "/api/defs/" def-name "/rollback") {:token token}))

(defn call!
  "POST /x/{name} with `body` when given, else GET with `query-string`."
  [def-name body query-string]
  (if (some? body)
    (request "POST" (str "/x/" def-name) {:body body})
    (request "GET" (str "/x/" def-name (when (seq query-string) (str "?" query-string))))))

(defn starters [] (request "GET" "/api/starters"))

(defn load-starter! [token starter-name]
  (request "POST" (str "/api/starters/" starter-name "/load") {:token token}))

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

(defn check-token
  "Does the server take `token` for changes? Resolves to a response whose
  body is {:accepted bool :changes bool}."
  [token]
  (request "GET" "/api/token" {:token token}))

(defn changes
  "Long poll: resolves when there are events after the first `after`, or
  after `wait` seconds."
  [after wait]
  (request "GET" (str "/api/changes?after=" after "&wait=" wait)))

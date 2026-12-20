(ns gensymbiosis.http.cells-api
  "Watching the cells dishes agents play on the server
  (gensymbiosis.cells.tools): which are being played, and where one's
  cells are now, with its log of moves and words. Reads only; behind the
  sign-in gate like the rest of the API. Looking at a dish counts you as
  watching it for a few seconds, which slows its runs to real time."
  (:require [gensymbiosis.cells.tools :as tools]
            [gensymbiosis.http.auth-api :as auth-api]))

(defn- viewer
  "Who is looking: the signed-in account, or (with sign-in off) the
  address the request came from."
  [request]
  (or (get-in request [::auth-api/account :sub]) (:remote-addr request) "someone"))

(defn routes [_]
  [["/api/cells/dishes"
    {:get {:summary "The cells dishes agents are playing on the server, most recently active first"
           :handler (fn [_] {:status 200 :body {:dishes (tools/dishes-list)}})}}]
   ["/api/cells/dishes/:id"
    {:get {:summary (str "One dish: its clock, goal, counts and the log of the agent's moves and words, with the "
                         "frames (where its cells, food and scents were) after number `after`, or the latest frame")
           :parameters {:path [:map [:id :string]]
                        :query [:map [:after {:optional true} :int]]}
           :handler (fn [request]
                      (if-let [v (tools/dish-view (get-in request [:parameters :path :id]) (viewer request)
                                                  (get-in request [:parameters :query :after]))]
                        {:status 200 :headers {"Cache-Control" "no-store"} :body v}
                        {:status 404 :body {:error "no such dish (it may have been idle for an hour)"}}))}}]])

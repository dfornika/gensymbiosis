(ns gensymbiosis.http.storm-api
  "The Storm page's link to the agent steering its storm
  (gensymbiosis.cells.storm-link). Behind the sign-in gate like the rest of
  the API; everyone's link is to their own agent only."
  (:require [clojure.string :as str]
            [gensymbiosis.cells.storm-link :as link]
            [gensymbiosis.http.auth-api :as auth-api]))

(defn- player [request] (link/player-key (::auth-api/account request)))

(def ^:private word [:string {:max 20}])
(def ^:private whole-numbers [:sequential {:max 1000} :int])

(def snapshot
  "What storm/snapshot sends."
  [:map
   [:phase [:enum "ready" "playing" "between" "over"]]
   ;; only from pages new enough to have stages
   [:stage {:optional true} [:maybe :int]] [:seconds {:optional true} number?] [:paused :boolean] [:won :boolean]
   [:time number?] [:hull number?] [:bolts number?] [:score number?] [:touching number?]
   [:downed :int] [:burst :int] [:best_chain :int]
   [:ship [:map [:x number?] [:y number?] [:vx number?] [:vy number?] [:heading number?]]]
   [:hunters [:sequential {:max 20} [:map [:id :int] [:x number?] [:y number?] [:cells :int] [:mood word] [:order word]]]]
   [:weather [:map [:kind word] [:from word]]]
   [:forecast [:maybe [:map [:kind word] [:from word] [:in number?]]]]
   [:lure [:maybe [:map [:x number?] [:y number?]]]]
   [:echo [:maybe [:map [:cells :int] [:from_ship number?] [:caught :boolean]]]]
   [:xs whole-numbers] [:ys whole-numbers] [:types whole-numbers] [:charged whole-numbers]])

(defn routes [_]
  [["/api/storm/link"
    {:post {:summary "The Storm page's game as it stands, for the agent steering it -> its orders and the log"
            :parameters {:body [:map
                                [:page [:string {:min 1 :max 64}]]
                                [:seen {:optional true} :int]
                                [:done {:optional true}
                                 [:sequential {:max 50} [:map [:seq :int] [:error {:optional true} [:string {:max 200}]]]]]
                                [:snap snapshot]]}
            :handler (fn [request]
                       {:status 200 :headers {"Cache-Control" "no-store"}
                        :body (link/link! (player request) (get-in request [:parameters :body]))})}}]
   ["/api/storm/say"
    {:post {:summary "Say something to the agent steering your storm"
            :parameters {:body [:map [:text [:string {:min 1 :max link/max-say}]]]}
            :handler (fn [request]
                       (let [text (str/trim (get-in request [:parameters :body :text]))]
                         (if (str/blank? text)
                           {:status 400 :body {:error "say something"}}
                           {:status 200 :body (link/pilot-says! (player request) text)})))}}]])

(ns gensymbiosis.http.watch-api
  "The monitoring centre over HTTP: what surveillance sees, and the
  levers. Reads are open; changes need the token. See
  gensymbiosis.surveillance."
  (:require [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.surveillance :as surveillance]))

(defn- answer [r] {:status (if (and (map? r) (:error r)) 400 200) :body r})

(defn- keywordize-action [a]
  (cond-> a (:do a) (update :do keyword)))

(defn routes [{:keys [config environments]}]
  (when environments
    (let [es   environments
          gate (evolve-api/wrap-writes (:evolve config))]
      [["/api/watch"
        {:get {:summary "What surveillance sees: the scheme, the budget, estimates per environment (and the truth, unless fog is on), gates, locks, the controller and its log"
               :handler (fn [_] {:status 200 :body (surveillance/report es)})}
         :post {:summary "Change the sampling scheme, fog, patches, budget income, awareness, the pain signal, audits, coordination, rationing or the controller's mode and knobs (token)"
                :middleware [gate]
                :parameters {:body [:map
                                    [:scheme {:optional true} [:map-of :keyword number?]]
                                    [:fog {:optional true} :boolean]
                                    [:patch {:optional true} [:enum "blocking" "leaky"]]
                                    [:income {:optional true} number?]
                                    [:mode {:optional true} :string]
                                    [:knobs {:optional true} [:map-of :keyword number?]]
                                    [:ultrastable {:optional true} [:map-of :keyword number?]]
                                    [:awareness {:optional true} [:map
                                                                  [:on {:optional true} :boolean]
                                                                  [:threshold {:optional true} number?]
                                                                  [:k {:optional true} number?]
                                                                  [:fatigue {:optional true} number?]
                                                                  [:source {:optional true} [:enum "estimate" "truth"]]]]
                                    [:audit {:optional true} [:map
                                                              [:on {:optional true} :boolean]
                                                              [:every {:optional true} number?]
                                                              [:cost {:optional true} number?]]]
                                    [:coordination {:optional true} [:map
                                                                     [:on {:optional true} :boolean]
                                                                     [:hold {:optional true} number?]]]
                                    [:ration {:optional true} [:map
                                                               [:on {:optional true} :boolean]
                                                               [:floor {:optional true} number?]]]
                                    [:algedonic {:optional true} [:map
                                                                  [:on {:optional true} :boolean]
                                                                  [:jump {:optional true} number?]
                                                                  [:span {:optional true} number?]
                                                                  [:factor {:optional true} number?]
                                                                  [:rounds {:optional true} number?]
                                                                  [:escalate {:optional true} :boolean]]]]}
                :handler (fn [req]
                           (let [{:keys [scheme fog income mode knobs ultrastable patch awareness algedonic audit coordination ration]} (-> req :parameters :body)
                                 r (or (when scheme (let [r (surveillance/set-scheme! es scheme)] (when (:error r) r)))
                                       (when (or mode knobs ultrastable)
                                         (let [r (surveillance/set-controller! es {:mode mode :knobs knobs :ultrastable ultrastable})]
                                           (when (:error r) r))))]
                             (if r
                               (answer r)
                               (do (when (some? fog) (surveillance/set-fog! es fog))
                                   (when patch (surveillance/set-patch! es patch))
                                   (when income (surveillance/set-budget! es {:income income}))
                                   (when audit (surveillance/set-audit! es audit))
                                   (when coordination (surveillance/set-coordination! es coordination))
                                   (when ration (surveillance/set-ration! es ration))
                                   (when awareness (surveillance/set-awareness! es awareness))
                                   (when algedonic (surveillance/set-algedonic! es algedonic))
                                   (answer (surveillance/report es))))))}}]
       ["/api/watch/intervene"
        {:post {:summary "Take an action: signature, close-gate, open-gate, throttle, lockdown or deep-scan (token)"
                :middleware [gate]
                :parameters {:body [:map [:do :string]]}
                :handler (fn [req] (answer (surveillance/intervene! es (keywordize-action (:body-params req)))))}}]
       ["/api/watch/controller"
        {:get {:summary "The controller's source"
               :handler (fn [_] {:status 200 :body {:source (surveillance/controller-source es)}})}
         :put {:summary "Rewrite the controller (token): Clojure defining (control observation knobs)"
               :public? false
               :middleware [gate]
               :parameters {:body [:map [:source :string]]}
               :handler (fn [req] (answer (surveillance/define-controller! es (-> req :parameters :body :source))))}}]
       ["/api/watch/reset"
        {:post {:summary "Back to the default scheme, budget and controller; reopen gates, lift locks (token)"
                :middleware [gate]
                :handler (fn [_] (answer (surveillance/reset-watch! es)))}}]])))

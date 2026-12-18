(ns gensymbiosis.http.lab-api
  "The repair bench's view of the worlds: pull organisms out, try a
  genome in a sandbox, put one back. The analysis itself (annotation,
  sketches, alignment, search) runs on the page, in
  gensymbiosis.life.lab."
  (:require [gensymbiosis.environments :as envs]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.world :as world]))

(defn- world-for [{:keys [environments] w :world} env]
  (or (when environments (envs/world-of environments (when (seq env) env)))
      (when (or (nil? env) (= "home" env)) w)))

(defn- kind-of [k] (case (some-> k name) "host" :host "virus" :virus nil))

(defn routes [{:keys [config] :as system}]
  (let [gate (evolve-api/wrap-writes (:evolve config))
        no-world {:status 404 :body {:error "no such environment"}}]
    [["/api/lab/organisms"
      {:get {:summary "A random sample of organisms from an environment (env, kind, n up to 200), with its macros, genetic code and fit-bits, as EDN text in :edn"
             :parameters {:query [:map [:env {:optional true} :string] [:kind {:optional true} :string]
                                  [:n {:optional true} :int]]}
             :handler (fn [req]
                        (let [{:keys [env kind n]} (-> req :parameters :query)]
                          (if-let [w (world-for system env)]
                            {:status 200
                             :body {:edn (pr-str {:organisms (world/organisms w :kind (kind-of kind)
                                                                              :n (max 1 (min 200 (or n 40))))
                                                  :macros (world/macros (world/state w))
                                                  :code (world/code (world/state w))
                                                  :fit-bits (:fit-bits (world/params w) 1)})}}
                            no-world)))}}]
     ["/api/lab/organism"
      {:get {:summary "One organism by id, alive or lately dead, with its ancestors, as EDN text in :edn"
             :parameters {:query [:map [:id :string] [:env {:optional true} :string]]}
             :handler (fn [req]
                        (let [{:keys [env id]} (-> req :parameters :query)]
                          (if-let [w (world-for system env)]
                            (if-let [o (world/organism w id)]
                              {:status 200 :body {:edn (pr-str o)}}
                              {:status 404 :body {:error (str "no organism " id)}})
                            no-world)))}}]
     ["/api/lab/sandbox"
      {:post {:summary "Try a genome in a sandbox: a host alone, or a virus among a copy of the hosts"
              :parameters {:body [:map [:genome :string] [:kind :string] [:env {:optional true} :string]
                                  [:ticks {:optional true} :int]]}
              :handler (fn [req]
                         (let [{:keys [genome kind env ticks]} (-> req :parameters :body)]
                           (if-let [w (world-for system env)]
                             (let [r (world/sandbox (world/state w) (kind-of kind) genome ticks)]
                               {:status (if (:error r) 400 200)
                                :body (update r :proteins #(mapv pr-str %))})
                             no-world)))}}]
     ["/api/lab/tournament"
      {:post {:summary "Duel viruses in pairs among a copy of an environment's robots, and see who beats whom: the classics and the worm, and any entrants you bring (name -> genome or virus id)"
              :parameters {:body [:map [:env {:optional true} :string]
                                  [:runs {:optional true} :int] [:ticks {:optional true} :int]
                                  [:entrants {:optional true} [:map-of :any :string]]
                                  [:classics {:optional true} :boolean]]}
              :handler (fn [req]
                         (let [{:keys [env runs ticks entrants classics]} (-> req :parameters :body)]
                           (if-let [w (world-for system env)]
                             (let [s (world/state w)
                                   {es :entrants error :error} (world/tournament-entrants s entrants classics)]
                               (if error
                                 {:status 400 :body {:error error}}
                                 (let [r (world/tournament s es :runs runs :ticks ticks)]
                                   {:status 200 :body (assoc r :standings (world/standings r))})))
                             no-world)))}}]
     ["/api/lab/forecast"
      {:post {:summary "Run a few copies of an environment forward, each with its own luck, and see how far apart their futures end up"
              :parameters {:body [:map [:env {:optional true} :string] [:runs {:optional true} :int]
                                  [:ticks {:optional true} :int]]}
              :handler (fn [req]
                         (let [{:keys [env runs ticks]} (-> req :parameters :body)]
                           (if-let [w (world-for system env)]
                             {:status 200 :body (world/forecast (world/state w) :runs runs :ticks ticks)}
                             no-world)))}}]
     ["/api/lab/sweep"
      {:post {:summary "Try one setting at several values, a few futures each, and see where the world tips"
              :parameters {:body [:map [:env {:optional true} :string] [:param :string]
                                  [:values {:optional true} [:vector number?]]
                                  [:runs {:optional true} :int] [:ticks {:optional true} :int]]}
              :handler (fn [req]
                         (let [{:keys [env param values runs ticks]} (-> req :parameters :body)]
                           (if-let [w (world-for system env)]
                             (let [r (world/sweep (world/state w) param :values values :runs runs :ticks ticks)]
                               {:status (if (:error r) 400 200) :body r})
                             no-world)))}}]
     ["/api/lab/release"
      {:post {:summary "Put an organism made on the bench into an environment (token)"
              :middleware [gate]
              :parameters {:body [:map [:genome :string] [:kind :string] [:env {:optional true} :string]]}
              :handler (fn [req]
                         (let [{:keys [genome kind env]} (-> req :parameters :body)]
                           (if-let [w (world-for system env)]
                             (let [k (kind-of kind)
                                   r (if k (world/release! w k genome) {:error "kind is host or virus"})]
                               {:status (if (:error r) 400 200) :body r})
                             no-world)))}}]]))

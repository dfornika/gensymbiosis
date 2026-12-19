(ns gensymbiosis.system
  "Starting and stopping the parts of the app, kept as a plain map.

  The live Ring handler sits in an atom that the server reads on every
  request, so the handler can be rebuilt (new routes, new middleware) without
  restarting Jetty."
  (:require [clojure.string :as str]
            [clojure.tools.logging :as log]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.agents :as agents]
            [gensymbiosis.agents.overseer :as overseer]
            [gensymbiosis.sides :as sides]
            [gensymbiosis.sight :as sight]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.config :as config]
            [gensymbiosis.http.auth-api :as auth-api]
            [gensymbiosis.nrepl :as nrepl]
            [gensymbiosis.db :as db]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.surveillance :as surveillance]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.journal :as journal]
            [gensymbiosis.page :as page]
            [gensymbiosis.playground :as playground]
            [gensymbiosis.world :as world]
            [gensymbiosis.http.router :as router]
            [gensymbiosis.store :as store]
            [gensymbiosis.telemetry :as telemetry]
            [gensymbiosis.vitals :as vitals]
            [ring.adapter.jetty :as jetty]))

(defn rebuild-handler!
  "Rebuild the Ring handler from the system and the current extra middleware."
  [{:keys [handler middleware] :as system}]
  (reset! handler (router/app system @middleware))
  system)

(def census-points
  "How much of the world's history goes to pages with each census."
  120)

(defn census-message
  "What pages get every tick: how the world is doing now, and lately."
  [s]
  {:kind    :census
   ;; The step has just recorded this state's census at the end of its
   ;; history; no need to count it all again.
   :census  (or (peek (:history s)) (world/census-of s))
   :history (mapv (juxt :S :I :R :viruses) (take-last census-points (:history s)))})

(defn attach-world!
  "Wire world `w` to the pages (on? true): a census every tick while
  anyone is watching. With on? false, unwire it. (Every world's
  battlefield goes to the pages whatever the canvas shows: see
  `attach-battles!`.)"
  [pg w on?]
  (world/on-tick! w (when on? (fn [s] (when (page/watched? pg) (page/emit! pg (census-message s))))))
  w)

(defn- battle-sender
  "What world `w` of environment `id` does after every battle step: where
  every robot is, and the shots, sparks and wrecks, each time the events
  are cleared (gensymbiosis.battle), tagged with the environment. Each
  page picks the environment it's looking at (gensymbiosis.http.page-api)."
  [pg sd w id]
  (let [known (atom {})
        fog   (atom {})
        sides (sides/choices places/ids)]
    (fn [s]
      ;; Now and then: does this world's side have players? Their gates
      ;; then use up power (gensymbiosis.battle).
      (when (and sd (zero? (mod (:frame s) 50)))
        (world/claim! w (pos? (get (sides/counts sd) (:faction s "home") 0))))
      (when (and (zero? (mod (:frame s) world/events-every)) (page/watched? pg))
        (let [[robots k] (battle/looks-to-send s @known)
              fog        (swap! fog sight/observe s sides)]
          (reset! known k)
          (page/emit! pg (assoc (battle/snapshot s robots)
                                :kind :battle :env id
                                ;; Each side's fog of war, for the pages to
                                ;; pick from (gensymbiosis.sight).
                                :views (into {} (for [side sides] [side (sight/view fog side (:frame s))])))))))))

(defn attach-battles!
  "Every environment's battlefield goes to the pages; `attached` remembers
  which worlds already send theirs ({id world}), so this can run every
  round and catch new environments."
  [es pg sd attached]
  (doseq [id (environments/ids es)
          :let [w (environments/world-of es id)]
          :when (and w (not (identical? w (get @attached id))))]
    (world/on-move! w (battle-sender pg sd w id))
    (swap! attached assoc id w)))

(defn apply-production!
  "Set every planet's :production (robots a minute for its own side) to
  `rate`, from the config, when it's set: a number or a string of one."
  [es rate]
  (when-let [n (cond (number? rate) rate
                     (string? rate) (parse-double (str/trim rate)))]
    (if (neg? n)
      (log/warn "GENSYMBIOSIS_PRODUCTION should be 0 or more, not" rate)
      (doseq [id (environments/ids es)
              :when (not= id environments/home)]
        (world/set-params! (environments/world-of es id) {:production n}))))
  es)

(defn connect-environments!
  "Wire the environments to the pages: whichever environment the canvas
  shows gets the census, and every open page gets a view of all of them
  each second."
  [es pg sd]
  (environments/on-canvas! es (fn [w on?] (attach-world! pg w on?)))
  (let [attached (atom {})]
    (attach-battles! es pg sd attached)
    (environments/on-round! es #(do (surveillance/round! es)
                                    (attach-battles! es pg sd attached))))
  (environments/on-view! es (fn [v]
                              (when (page/watched? pg)
                                (page/emit! pg {:kind :environments :view (surveillance/through-fog es v)}))))
  es)

(defn- open-journal
  "With a database configured: replay its journal into the genome and the
  habitat, then keep recording. Returns the journal handle, or nil."
  [db-config genome hab pg w es]
  (when-let [db (db/connect db-config)]
    (let [{:keys [events versions broken world? program? life? environments?]}
          (journal/replay! db genome hab pg w es)]
      (log/info "XTDB journal replayed:" events "events," versions "versions"
                (if world? "and the habitat's world" "(no saved world)")
                (if program? "and the page's program" "(no saved page program)")
                (if life? "and the hosts and viruses" "(no saved hosts and viruses)")
                (if environments? "and the environments" "(no saved environments)"))
      (when (seq broken)
        (log/warn "These versions no longer compile and can't be called:" broken)))
    (journal/start! db genome hab pg w es)))

(defn init
  "Everything except the HTTP server. Handy for tests."
  [config]
  (let [config (config/with-base-origin (config/validate! (config/harden config)))
        genome (evolve/create (:evolve config))
        hab    (habitat/start! (habitat/create genome))
        pg     (page/create)
        w      (world/create)
        accts  (when (config/auth? config) (accounts/create (:auth config)))
        sd     (sides/create accts)
        es     (doto (environments/create w)
                 (environments/define! environments/home environments/home-source)
                 (connect-environments! pg sd))
        jnl    (open-journal (:db config) genome hab pg w es)]
    (if (:restored? @(:state es))
      (surveillance/restore! es (:watch-saved @(:state es)))
      (environments/install-starters! es))
    (apply-production! es (get-in config [:battle :production]))
    (-> {:config     config
         :store      (store/create (:store config))
         :genome     genome
         :habitat    hab
         :page       pg
         :world      w
         :environments es
         :journal    jnl
         :accounts   accts
         :sides      sd
         :session-store (when (config/auth? config) (auth-api/session-store (get-in config [:auth :session-secret])))
         :agents     (agents/create (:agents config) {overseer/id overseer/spec})
         :middleware (atom [])
         :handler    (atom nil)}
        playground/install!
        rebuild-handler!
        (doto (-> :world world/start!))
        (doto (-> :environments environments/start!))
        (as-> sys (do (agents/start! (:agents sys) sys #(page/watched? pg)) sys)))))

(defn loopback? [host]
  (contains? #{"127.0.0.1" "localhost" "::1"} host))

(defn start [config]
  (let [config (config/harden config)
        _      (telemetry/start! config)
        {:keys [handler] :as system} (init config)
        {:keys [host port]} (:http config)
        server (jetty/run-jetty (fn [request] (@handler request))
                                {:host host :port port :join? false})]
    (log/info "gensymbiosis listening on" (str host ":" port)
              (if (config/public? config) "| PUBLIC" "| local")
              (if (config/auth? config) "| Google sign-in" "| no sign-in")
              "| evolution" (if (get-in config [:evolve :enabled?]) "ENABLED" "disabled")
              "| storage" (if (:journal system) "XTDB" "memory only"))
    (when-not (or (loopback? host) (config/public? config))
      (log/warn "Listening on" host "so other machines that can reach this one can reach the server."
                "Reads are open to them; writes and /mcp still need the token."))
    (telemetry/watch! #(into {} (map (juxt :id :census)) (environments/describe (:environments system))))
    (telemetry/watch-vitals! #(deref vitals/latest))
    (cond-> (assoc system :server server)
      (nrepl/port-of config) (assoc :nrepl (nrepl/start! (nrepl/port-of config))))))

(defn stop [{:keys [server habitat journal] :as system}]
  (when server
    (.stop ^org.eclipse.jetty.server.Server server))
  (some-> (:nrepl system) nrepl/stop!)
  (some-> (:agents system) agents/stop!)
  (playground/stop-all!)
  (some-> (:environments system) environments/stop!)
  (some-> (:world system) world/stop!)
  (some-> journal journal/stop!)
  (some-> habitat habitat/stop!)
  (telemetry/stop!)
  (dissoc system :server :nrepl))

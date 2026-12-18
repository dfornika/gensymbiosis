(ns gensymbiosis.http.page-api
  "The canvas page's line to the server: a WebSocket for code going both
  ways, plus a few plain HTTP endpoints for scripts and tests.

  GET /api/page/ws is a WebSocket. Messages are JSON objects; Clojure code
  and data inside them travel as EDN text.
  The server sends:
    {\"type\": \"program\", \"epoch\", \"version\", \"cells\": EDN, \"author\", \"at\"}
        the shared program, on connect and whenever it changes
    {\"type\": \"eval\", \"code\": \"...\"}      evaluate this in your program
    {\"type\": \"log\", \"text\": \"...\"}       show this in the console
    {\"type\": \"reset\"}                    back to known good, fresh world, no timers
    {\"type\": \"result\", \"id\", \"value\": EDN, \"out\"} or {..., \"error\"}
        the answer to an eval sent by this page
    {\"type\": \"auth\", \"ok\": true|false}   {\"type\": \"error\", \"message\"}
    {\"type\": \"census\", \"census\": EDN, \"history\": EDN}   [[S I R viruses] ...]
        how the world of hosts and viruses is doing, every tick
  and accepts, from anyone (rate-limited):
    {\"type\": \"view\", \"env\": \"marsh\"}
        look at that environment's battlefield (null: whatever the canvas
        shows); battle messages, carry and card are about it
    {\"type\": \"carry\", \"id\": \"h12\", \"x\": 0.4, \"y\": 0.6, \"drop\": bool}
        a robot of the world this page looks at held (or put down) there
    {\"type\": \"card\", \"id\": \"h12\"}
        asks for that robot's gene card (gensymbiosis.world/gene-card); the
        answer is {\"type\": \"card\", \"id\": \"h12\", \"card\": EDN, nil if it's gone}
    {\"type\": \"hello\", \"player\": \"id\"}
        who this page is, on a server without sign-in (signed in, the
        account is the player)
    {\"type\": \"side\", \"pick\": \"marsh\"}
        play for that world's faction (gensymbiosis.sides); every page is
        told {\"type\": \"side\", \"side\", \"can\", \"sides\": [{\"id\", \"players\"}], \"suggest\"}
        on connect and whenever anyone changes side
    {\"type\": \"order\", \"ids\": [\"h12\"], \"mode\": \"guard\", \"x\": 0.4, \"y\": 0.6}
        robots of your side, in the world this page looks at, hold, guard,
        swarm or hunt (gensymbiosis.battle/modes), or are let go (\"free\");
        x and y, the spot, are optional. Answered {\"type\": \"ordered\", \"n\"}
        With \"mode\": \"raid\" and \"to\": \"dunes\" instead, they go through
        your gate to that planet and hunt there (gensymbiosis.battle/raid)
    {\"type\": \"build\", \"kind\": \"turret\", \"x\": 0.4, \"y\": 0.6}
        a turret or a wall on your side's own world, paid with your robots'
        energy there (gensymbiosis.battle/build). Answered
        {\"type\": \"built\", \"ok\", \"kind\"} or {\"type\": \"built\", \"ok\": false, \"why\", \"error\"}
        With \"kind\": \"gate\" and \"to\": \"dunes\", your end of a new gate to
        that rival planet; its far end opens on that planet's edge
        (gensymbiosis.battle/build-gate)
    {\"type\": \"spin\", \"energy\": 1.5}  the flywheel: offer energy to your
        side's store, which building draws on
        (gensymbiosis.battle/spin; energy 0 only asks). Answered {\"type\":
        \"spun\", \"took\", \"given\", \"left\", \"cool-s\", \"battery\", \"cap\"}, with
        \"why\" and \"error\" when nothing went in
    {\"type\": \"unbuild\", \"id\": \"b3\"}  take one of your side's builds down
    {\"type\": \"power\", \"to\": \"marsh\"}  fill your world's gate to the marsh with
        power, paid from your side's store (gensymbiosis.battle/power-gate);
        answered like build
  and, with the token first:
    {\"type\": \"auth\", \"token\": \"...\"}
    {\"type\": \"eval\", \"id\": n, \"code\": \"...\"}   Clojure for the server to eval
    {\"type\": \"program\", \"cells\": EDN}       share a new program with every page
    {\"type\": \"report\", \"data\": EDN}         data for the server's reflex
    {\"type\": \"reset\"}                         stop the server's loops, known-good program
  The server eval is real `eval` (gensymbiosis.playground): with the token,
  anything goes."
  (:require [clojure.core.async :as a]
            [clojure.edn :as edn]
            [clojure.tools.logging :as log]
            [gensymbiosis.http.evolve-api :as evolve-api]
            [gensymbiosis.http.mcp-api :as mcp-api]
            [gensymbiosis.page :as page]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.playground :as playground]
            [gensymbiosis.environments :as envs]
            [gensymbiosis.sides :as sides]
            [gensymbiosis.sight :as sight]
            [gensymbiosis.battle :as battle]
            [gensymbiosis.contest :as contest]
            [gensymbiosis.surveillance :as surveillance]
            [gensymbiosis.world :as world]
            [muuntaja.core :as m]
            [ring.websocket :as ws]))

(def ping-ms 20000)

(def max-messages-per-second
  "Per socket. A page in a loop with itself shouldn't be able to drown the
  server; messages beyond this get one error a second and are dropped."
  40)

(defn- encode [x] (slurp (m/encode "application/json" x)))

(defn- send-json! [socket x]
  (when (ws/open? socket)
    (ws/send socket (encode x)
             (fn [])
             (fn [e] (log/debug e "page websocket: send failed")))))

(defn- decode [message]
  (try
    (let [x (m/decode "application/json"
                      (java.io.ByteArrayInputStream. (.getBytes (str message) "UTF-8")))]
      (if (map? x) x {:type ::bad}))
    (catch Exception _ {:type ::bad})))

(defn read-edn
  "EDN text -> {:value v} or {:error msg}."
  [s]
  (if-not (string? s)
    {:error "expected EDN text"}
    (try {:value (edn/read-string s)}
         (catch Exception e {:error (str "not EDN: " (ex-message e))}))))

(defn program-message [p]
  (-> (select-keys p [:epoch :version :author :at])
      (assoc :type "program" :cells (pr-str (:cells p)))))


(defn- outgoing [{:keys [kind] :as msg}]
  (case kind
    :program (program-message (:program msg))
    :eval    {:type "eval" :code (:code msg)}
    :log     {:type "log" :text (:text msg)}
    :reset   {:type "reset"}
    ;; EDN, not JSON objects: keys like "S" and "I" can look, to compiled
    ;; ClojureScript, like the hidden fields it marks its own types with.
    :census  {:type "census" :census (pr-str (:census msg)) :history (pr-str (:history msg))}
    :environments {:type "environments" :view (pr-str (:view msg))}
    ;; The robots as numbers (gensymbiosis.battle/snapshot), five times a
    ;; second: plain arrays, the rest as EDN.
    :battle  {:type "battle" :env (:env msg) :frame (:frame msg) :robots (:robots msg)
              :shots (:shots msg) :sparks (:sparks msg) :wrecks (:wrecks msg)
              :looks (pr-str (:looks msg)) :gates (pr-str (:gates msg))
              :fog (:fog msg) :cols sight/cols :rows sight/rows
              :builds (:builds msg) :energy (:energy msg) :battery (:battery msg) :pilots (:pilots msg)
              :gate-state (pr-str (:gate-state msg))}
    nil))

(defn- over-rate? [rate]
  (let [now (quot (System/currentTimeMillis) 1000)
        {:keys [n]} (swap! rate (fn [{:keys [second] :as r}]
                                  (if (= second now) (update r :n inc) {:second now :n 1})))]
    (> n max-messages-per-second)))

(defn side-message
  "Which side `player` is on, and how many players each side has."
  [sd es player]
  (let [offer (sides/choices (some-> es envs/ids))
        n     (sides/counts sd)]
    {:type    "side"
     :side    (when player (sides/side-of sd player))
     :can     (boolean player)
     :sides   (mapv (fn [id] {:id id :players (get n id 0)}) offer)
     :suggest (sides/suggest sd offer)}))

(def ^:private build-refusals
  "What a page says when a build is refused (gensymbiosis.battle/build)."
  {"world"  "You can only build on your own world."
   "full"   "There's no room for more of those here."
   "place"  "You can't build there."
   "gate"   "Too close to a gate."
   "taken"  "Something's already built there."
   "energy" "Your robots here don't have enough energy for that yet."})

(def ^:private gate-refusals
  "What a page says when filling a gate is refused (gensymbiosis.battle/power-gate)."
  {"world"  "You can only charge the gates on your own world."
   "gate"   "There's no gate there."
   "full"   "That gate is already fully charged."
   "energy" "Your robots here don't have enough energy for that yet."})

(def ^:private move-gate-refusals
  "What a page says when moving a gate is refused (gensymbiosis.battle/move-gate)."
  {"gate"   "That isn't one of your gates."
   "home"   "Your gate to the station stays where it is."
   "place"  "Too close to the edge."
   "taken"  "Something's already built there."
   "energy" "Your robots here don't have enough energy to move it."})

(def ^:private new-gate-refusals
  "What a page says when a new gate is refused (gensymbiosis.battle/build-gate)."
  {"world"  "You can only build a gate on your own planet."
   "to"     "A gate goes to a rival planet."
   "linked" "You already have a gate to that planet."
   "place"  "Too close to the edge."
   "gate"   "Too close to another gate."
   "taken"  "Something's already built there."
   "energy" "Your robots here don't have enough energy for that yet."})

(def ^:private spin-refusals
  "What a page says when the battery takes nothing (gensymbiosis.battle/spin)."
  {"world" "Your side has no world for a battery."
   "cool"  "Your flywheel is cooling down."
   "full"  "Your side's battery is full."})

(defn- deck-holder
  "The side that holds the Command Deck now, or nil."
  [es]
  (some-> es (envs/world-of envs/home) world/state contest/holder))

(defn ws-listener
  "A Ring WebSocket listener for one page. `sub` is the signed-in
  account's, if any."
  [pg es sd sub {:keys [enabled? token]}]
  (let [authed?  (atom false)
        player   (atom (when sd (sides/who sd {:sub sub})))
        tell-side! (fn [socket] (when sd (send-json! socket (side-message sd es @player))))
        ;; A player on a side sees rival planets through that side's fog
        ;; of war; a page on no side sees everything.
        through-fog (fn [msg]
                      (let [side (when (and sd (= :battle (:kind msg)) @player)
                                   (sides/side-of sd @player))
                            v    (get (:views msg) side)]
                        ;; No fog on your own planet, none on the
                        ;; station, which is everyone's, and none
                        ;; anywhere for the side that holds the Command
                        ;; Deck (gensymbiosis.contest).
                        (if (and v (not= side (:env msg)) (not (sides/station? (:env msg)))
                                 (not= side (deck-holder es)))
                          (sight/for-side msg (battle/faction-index side) v)
                          msg)))
        watching (atom nil)
        rate     (atom {:second 0 :n 0})
        warned   (atom 0)
        ;; The environment whose battlefield this page looks at; nil
        ;; follows the canvas.
        view     (atom nil)
        looking  (fn [] (or @view (some-> es envs/canvas)))]
    {:on-open
     (fn [socket]
       (let [ch (page/watch! pg)]
         (reset! watching ch)
         (send-json! socket (program-message (page/program pg)))
         (when es (send-json! socket (outgoing {:kind :environments :view (surveillance/through-fog es (envs/view es))})))
         (when sd
           (tell-side! socket)
           (sides/watch! sd socket #(tell-side! socket)))
         (a/go-loop []
           (let [[msg port] (a/alts! [ch (a/timeout ping-ms)])]
             (if (= port ch)
               (when msg
                 (when (or (not= :battle (:kind msg)) (nil? (:env msg)) (= (:env msg) (looking)))
                   (some->> (outgoing (through-fog msg)) (send-json! socket)))
                 (recur))
               (do (when (ws/open? socket)
                     (try (ws/ping socket) (catch Exception _)))
                   (recur)))))))

     :on-message
     (fn [socket message]
       (let [{:keys [type] :as msg} (decode message)
             refuse (fn [why] (send-json! socket {:type "error" :message why}))
             limited (fn [f]
                       (if (over-rate? rate)
                         (let [now (System/currentTimeMillis)]
                           (when (> (- now @warned) 1000)
                             (reset! warned now)
                             (refuse (str "more than " max-messages-per-second
                                          " messages a second; dropping some"))))
                         (f)))
             answer (fn [r] (when (:error r) (refuse (:error r))))
             gated  (fn [f]
                      (cond
                        (not @authed?)
                        (refuse "send {\"type\": \"auth\", \"token\": ...} first")

                        (over-rate? rate)
                        (let [now (System/currentTimeMillis)]
                          (when (> (- now @warned) 1000)
                            (reset! warned now)
                            (refuse (str "more than " max-messages-per-second
                                         " messages a second; dropping some"))))

                        :else (f)))]
         (case type
           "auth"
           (let [ok (boolean (and enabled? (seq token) (string? (:token msg))
                                  (evolve-api/constant-time= (:token msg) token)))]
             (reset! authed? ok)
             (send-json! socket (cond-> {:type "auth" :ok ok}
                                  (not enabled?) (assoc :error "evolution is disabled on this server")
                                  (and enabled? (not ok)) (assoc :error "wrong token"))))

           "eval"
           (gated (fn []
                    (if (string? (:code msg))
                      ;; Off the socket's thread: an eval can take seconds.
                      (future
                        (send-json! socket (merge {:type "result" :id (:id msg)}
                                                  (playground/eval-string (:code msg)))))
                      (refuse "eval needs code, a string"))))

           "program"
           (gated (fn []
                    (let [{:keys [value error]} (read-edn (:cells msg))
                          r (if error {:error error} (page/set-program! pg value "a page"))]
                      (when (:error r) (refuse (str "program not shared: " (:error r)))))))

           "report"
           (gated (fn []
                    (let [{:keys [value error]} (read-edn (:data msg))]
                      (if error (refuse error) (page/report! pg value)))))

           "reset"
           (gated (fn [] (playground/reset-page!)))

           "carry"
           (limited (fn []
                      (when-let [w (and es (envs/world-of es (looking)))]
                        (world/carry! w (:id msg) (:x msg) (:y msg) (true? (:drop msg))))))

           "view"
           (limited (fn []
                      (let [id (:env msg)]
                        (cond
                          (not es) (refuse "no environments on this server")
                          (nil? id) (do (reset! view nil)
                                        (send-json! socket {:type "view" :env nil}))
                          (not (and (string? id) (envs/world-of es id)))
                          (refuse (str "no environment " (pr-str id)))
                          :else (do (reset! view id)
                                    (send-json! socket {:type "view" :env id}))))))

           "card"
           (limited (fn []
                      (let [w (and es (envs/world-of es (looking)))
                            c (when (and w (string? (:id msg))) (world/card w (:id msg)))]
                        (send-json! socket {:type "card" :id (:id msg) :card (pr-str c)}))))

           "hello"
           (limited (fn []
                      (when (and sd (nil? @player))
                        (when-let [p (sides/who sd {:guest (:player msg)})]
                          (reset! player p)
                          (tell-side! socket)))))

           "side"
           (limited (fn []
                      (if-not sd
                        (refuse "no sides on this server")
                        (let [r (sides/pick! sd @player (:pick msg) (sides/choices (some-> es envs/ids)))]
                          (when (:error r) (refuse (:error r)))))))

           "order"
           (limited (fn []
                      (let [side (when (and sd @player) (sides/side-of sd @player))
                            w    (and es (envs/world-of es (looking)))
                            mode (when (string? (:mode msg)) (keyword (:mode msg)))
                            {:keys [x y]} msg]
                        (cond
                          (nil? side) (refuse "pick a side first")
                          (nil? w) (refuse "no world to order robots in")
                          (not (sequential? (:ids msg))) (refuse "ids should be a list of robot ids")
                          (= mode :raid)
                          (if-not (string? (:to msg))
                            (refuse "to should be the planet to raid")
                            (let [{:keys [n why]} (world/raid! w (:ids msg) side (:to msg))]
                              (send-json! socket (cond-> {:type "ordered" :n n}
                                                   why (assoc :why why :error "You have no open gate to that planet here.")))))
                          (not (or (= mode :free) (battle/modes mode))) (refuse (str "no mode " (pr-str (:mode msg))))
                          (and (some? x) (not (and (number? x) (number? y) (<= 0 x 1) (<= 0 y 1))))
                          (refuse "x and y should be numbers from 0 to 1")
                          :else
                          (send-json! socket {:type "ordered"
                                              :n (world/order! w (:ids msg) side (when-not (= mode :free) mode)
                                                               (when (number? x) [(double x) (double y)]))})))))

           "build"
           (limited (fn []
                      (let [side (when (and sd @player) (sides/side-of sd @player))
                            w    (and es (envs/world-of es (looking)))
                            kind (when (string? (:kind msg)) (keyword (:kind msg)))
                            {:keys [x y]} msg]
                        (cond
                          (nil? side) (refuse "pick a side first")
                          (nil? w) (refuse "no world to build in")
                          (not (battle/build-kinds kind)) (refuse (str "can't build " (pr-str (:kind msg))))
                          (not (and (number? x) (number? y) (<= 0 x 1) (<= 0 y 1)))
                          (refuse "x and y should be numbers from 0 to 1")
                          (= kind :gate)
                          (let [to  (:to msg)
                                why (cond (not (and (string? to) (envs/world-of es to))) "to"
                                          :else (world/build-gate! w side to (double x) (double y)))
                                why (or why (:error (envs/link! es side to (:rate battle/player-gate))))]
                            (send-json! socket (if why
                                                 {:type "built" :ok false :why why :error (new-gate-refusals why why)}
                                                 {:type "built" :ok true :kind "gate" :to to})))
                          :else
                          (if-let [why (world/build! w side kind (double x) (double y))]
                            (send-json! socket {:type "built" :ok false :why why
                                                :error (build-refusals why why)})
                            (send-json! socket {:type "built" :ok true :kind (name kind)}))))))

           "power"
           (limited (fn []
                      (let [side (when (and sd @player) (sides/side-of sd @player))
                            w    (and es (envs/world-of es (looking)))]
                        (cond
                          (nil? side) (refuse "pick a side first")
                          (nil? w) (refuse "no world here")
                          (not (string? (:to msg))) (refuse "to should be the world the gate leads to")
                          :else
                          (if-let [why (world/power-gate! w side (:to msg))]
                            (send-json! socket {:type "built" :ok false :why why
                                                :error (gate-refusals why why)})
                            (send-json! socket {:type "built" :ok true :kind "power"}))))))

           "move-gate"
           (limited (fn []
                      (let [side (when (and sd @player) (sides/side-of sd @player))
                            w    (and es (envs/world-of es (looking)))
                            {:keys [id x y]} msg]
                        (cond
                          (nil? side) (refuse "pick a side first")
                          (nil? w) (refuse "no world here")
                          (not (string? id)) (refuse "id should be the gate end's id")
                          (not (and (number? x) (number? y) (<= 0 x 1) (<= 0 y 1)))
                          (refuse "x and y should be numbers from 0 to 1")
                          :else
                          (if-let [why (world/move-gate! w (envs/world-of es side) side id (double x) (double y))]
                            (send-json! socket {:type "built" :ok false :why why :kind "move"
                                                :error (move-gate-refusals why why)})
                            (send-json! socket {:type "built" :ok true :kind "move"}))))))

           "spin"
           (limited (fn []
                      (let [side (when (and sd @player) (sides/side-of sd @player))
                            w    (and es side (envs/world-of es side))
                            amount (:energy msg 0)]
                        (cond
                          (nil? side) (refuse "pick a side first")
                          (nil? w) (refuse "your side has no world for a battery")
                          (not (and (number? amount) (<= 0 amount 100))) (refuse "energy should be a number from 0 to 100")
                          :else
                          (let [{:keys [why took given left cool-ms battery]} (world/spin! w side (hash @player) amount)]
                            (send-json! socket (cond-> {:type "spun" :took (/ (Math/round (* 10.0 took)) 10.0)
                                                        :given (some-> given Math/round) :left (some-> left Math/round)
                                                        :cool-s (some-> cool-ms (/ 1000.0) Math/ceil long)
                                                        :battery (Math/round (double battery))
                                                        :cap (long (:cap battle/flywheel))}
                                                 why (assoc :why why :error (spin-refusals why why)))))))))

           "unbuild"
           (limited (fn []
                      (let [side (when (and sd @player) (sides/side-of sd @player))
                            w    (and es (envs/world-of es (looking)))]
                        (when (and side w)
                          (world/unbuild! w side (:id msg))))))

           "canvas"
           (gated (fn []
                    (if-not es
                      (refuse "no environments on this server")
                      (answer (envs/set-canvas! es (:env msg))))))

           (refuse "expected a JSON object with type auth, eval, program, report, reset, carry, view, card, hello, side, order, build, unbuild, power, spin or canvas"))))

     :on-close
     (fn [socket _ _]
       (some->> @watching (page/unwatch! pg))
       (some-> sd (sides/unwatch! socket)))

     :on-error
     (fn [_ e]
       (log/debug e "page websocket error"))}))

(defn routes [{:keys [config page environments] w :world sd :sides}]
  (let [gate (evolve-api/wrap-writes (:evolve config))
        allowed-origins (mcp-api/parse-origins (get-in config [:http :allowed-origins]))]
    [["/api/page"
      {:get {:summary "The canvas page's shared program (cells as EDN text)"
             :handler (fn [_] {:status 200 :body (dissoc (program-message (page/program page)) :type)})}
       :put {:summary "Share a new program with every page: {\"cells\": EDN text}"
             :public? false
             :middleware [gate]
             :parameters {:body [:map [:cells :string]]}
             :handler (fn [request]
                        (let [{:keys [value error]} (read-edn (-> request :parameters :body :cells))
                              r (if error
                                  {:error error}
                                  (page/set-program! page value (evolve-api/author request)))]
                          (if (:error r)
                            {:status 400 :body r}
                            {:status 200 :body (dissoc (program-message r) :type)})))}}]
     ["/api/page/reset"
      {:post {:summary "Stop the server's loops and put the known-good program back"
              :public? false
              :middleware [gate]
              :handler (fn [_]
                         (playground/reset-page!)
                         {:status 200 :body {:cells (pr-str cells/known-good)}})}}]
     ["/api/life"
      {:get {:summary "The world of hosts and viruses: its census, parameters and a few organisms (EDN text)"
             :handler (fn [_]
                        (if w
                          {:status 200
                           :body {:census    (world/census w)
                                  :params    (world/params w)
                                  :organisms (pr-str (world/organisms w :n 12))}}
                          {:status 404 :body {:error "no world"}}))}}]
     ["/api/environments"
      {:get {:summary "Every environment, home first: about, params, census, links out; and which one the canvas shows"
             :handler (fn [_]
                        (if environments
                          {:status 200 :body {:environments (envs/describe environments)
                                              :canvas       (envs/canvas environments)}}
                          {:status 404 :body {:error "no environments"}}))}}]
     ["/api/eval"
      {:post {:summary "Evaluate Clojure on the server (real eval: token only): {\"code\": \"...\"}"
              :public? false
              :middleware [gate]
              :parameters {:body [:map [:code :string]]}
              :handler (fn [request]
                         (let [r (playground/eval-string (-> request :parameters :body :code))]
                           {:status (if (:error r) 400 200) :body r}))}}]
     ["/api/page/ws"
      {:no-doc true
       :middleware [[mcp-api/wrap-local-origin allowed-origins]]
       :get {:handler (fn [request]
                        (if (ws/upgrade-request? request)
                          {::ws/listener (ws-listener page environments sd
                                                      (get-in request [:session :sub])
                                                      (:evolve config))}
                          {:status 400 :body {:error "expected a WebSocket upgrade"}}))}}]]))

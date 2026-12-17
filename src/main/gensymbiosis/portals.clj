(ns gensymbiosis.portals
  "Portals: a mote falls in on the canvas, travels to the server as EDN, goes
  through the portal's function, and comes out of the portal's far side in
  every open page, changed.

  A portal is data:
    {:id \"p3\" :kind \"prism\" :source \"(fn [{:keys [mote past]}] ...)\"
     :x 0.25 :y 0.3      where it swallows motes (fractions of the canvas)
     :ox 0.75 :oy 0.7    where they come out
     :to \"p4\"}          optional: send what comes out into another portal
  Its function is plain Clojure, checked by the same guard as the genome's
  definitions (pure functions on data only), so anyone may throw motes in
  but only the token can change what a portal does. It gets
  {:mote m :past p :portal id} and returns a mote, a vector of motes (a
  split), or nil (swallowed). `past` is a mote that went through some
  portal a while ago, from memory and, with XTDB, from before a restart.

  A mote is a map such as {:r 1.2 :hue 40 :vx 0.1 :vy -0.05
  :notes [\"C4\" \"E4\"] :form (fn [t] {...}) :gen 3 :trail [\"p1\"]}. The
  page decides what the keys look and sound like; :form is code the page
  compiles to animate the mote.

  The server also plays on its own: while `auto?` is on, every few seconds
  it sends a mote from its memory (or a fresh one) through a random portal.

  A mote that carries an :organism (a host or a virus) is different: the
  portal is a door to the server's world (gensymbiosis.world), and the
  organism goes there rather than through the portal's function."
  (:refer-clojure :exclude [rand rand-int rand-nth shuffle])
  (:require [clojure.core.async :as a]
            [clojure.tools.logging :as log]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.life.rng :refer [rand rand-int rand-nth shuffle]]
            [gensymbiosis.page :as page])
  (:import [java.time Instant]
           [java.util.concurrent TimeUnit TimeoutException]))

;; ---------------------------------------------------------------------------
;; Kinds: the portals you can add, as source

(def kinds
  [{:kind "prism"
    :about "turns a mote's colour a sixth of the way round the wheel"
    :source "(fn [{:keys [mote]}]
  (update mote :hue #(mod (+ (or % 190) 60) 360)))"}

   {:kind "transpose"
    :about "moves a mote's melody one step up the scale (and gives it one if it has none)"
    :source "(fn [{:keys [mote]}]
  (let [scale [\"C4\" \"D4\" \"E4\" \"G4\" \"A4\" \"C5\" \"D5\" \"E5\" \"G5\" \"A5\" \"C6\"]
        step  (fn [n]
                (let [i (or (first (keep-indexed #(when (= %2 n) %1) scale)) 0)]
                  (nth scale (mod (inc i) (count scale)))))]
    (update mote :notes #(mapv step (or (not-empty %) [\"C4\" \"E4\" \"G4\"])))))"}

   {:kind "reverse"
    :about "plays a mote's melody backwards and sends it back the way it came"
    :source "(fn [{:keys [mote]}]
  (-> mote
      (update :notes (comp vec reverse))
      (update :vx (fnil - 0))
      (update :vy (fnil - 0))))"}

   {:kind "split"
    :about "splits a mote into two smaller ones, a little apart in colour"
    :source "(fn [{:keys [mote]}]
  (let [r (or (:r mote) 1)]
    (if (< r 0.4)
      mote
      [(-> mote (assoc :r (* r 0.7)) (update :hue #(mod (+ (or % 190) 25) 360)))
       (-> mote (assoc :r (* r 0.7)) (update :hue #(mod (- (or % 190) 25) 360)))])))"}

   {:kind "grow"
    :about "makes a mote bigger, up to a point, then swallows it"
    :source "(fn [{:keys [mote]}]
  (let [r (* 1.4 (or (:r mote) 1))]
    (when (< r 5)
      (assoc mote :r r))))"}

   {:kind "breed"
    :about "gives a mote a little program, or mutates the one it has: the page runs it to animate the mote"
    :source "(fn [{:keys [mote]}]
  (let [form  (or (:form mote)
                  '(fn [t] {:r (+ 1 (* 0.5 (sin (* 2 t)))) :hue (* 40 t)}))
        flip  {'sin 'cos 'cos 'sin '+ '- '- '+}
        mut   (fn mut [x]
                (cond
                  (number? x) (if (< (rand) 0.3) (* x (+ 0.6 (rand 0.8))) x)
                  (symbol? x) (if (< (rand) 0.15) (get flip x x) x)
                  (map? x)    (into {} (map (fn [[k v]] [k (mut v)]) x))
                  (vector? x) (mapv mut x)
                  (seq? x)    (apply list (map mut x))
                  :else x))]
    (assoc mote :form (mut form) :gen (inc (or (:gen mote) 0)))))"}

   {:kind "past"
    :about "sends out a mote that went through a portal a while ago, maybe before the server restarted"
    :source "(fn [{:keys [mote past]}]
  (or past mote))"}])

(def kinds-by-name (into {} (map (juxt :kind identity)) kinds))

(def known-good
  "The portals a fresh (or reset) page starts with."
  [{:id "p1" :kind "prism" :x 0.22 :y 0.3 :ox 0.78 :oy 0.72}
   {:id "p2" :kind "transpose" :x 0.78 :y 0.3 :ox 0.22 :oy 0.72}])

;; ---------------------------------------------------------------------------
;; State

(def max-portals 16)
(def max-hops 6)
(def max-motes-in 32)
(def max-motes-out 64)
(def max-form-chars 2000)
(def hop-ms
  "How long each portal takes, so a long chain feels like a journey."
  350)
(def call-timeout-ms 1000)
(def history-size 500)
(def past-min-ms
  "How old a mote has to be to come back through `past`."
  30000)
(def auto-ms 3000)

(defn- now-ms [] (System/currentTimeMillis))

(defn- compile-portal [{:keys [source]}]
  (evolve/compile-source source {:guard? true}))

(defn- with-source [{:keys [kind source] :as p}]
  (cond-> p
    (and (nil? source) kind) (assoc :source (get-in kinds-by-name [kind :source]))))

(defn create
  "Portals that speak to pages through `pg` (a gensymbiosis.page)."
  [pg]
  {:page    pg
   :state   (atom {:portals (sorted-map) :next 1 :auto? true :history []})
   :fns     (atom {})
   :stop    (a/chan)
   :journal (atom nil)
   :intake  (atom nil)})

(defn- public [p] (select-keys p [:id :kind :source :x :y :ox :oy :to]))

(defn portals
  "Every portal, in id order."
  [{:keys [state]}]
  (mapv public (vals (:portals @state))))

(defn auto? [{:keys [state]}] (:auto? @state))

(defn- announce! [{:keys [page] :as ps}]
  (page/emit! page {:kind :portals :portals (portals ps) :auto? (auto? ps)}))

(defn- clamp01 [x d] (if (number? x) (max 0.0 (min 1.0 (double x))) d))

(defn- tidy
  "A portal as stored: positions on the canvas, a link only to a real portal."
  [p existing]
  (-> (public p)
      (update :x clamp01 0.5) (update :y clamp01 0.5)
      (update :ox clamp01 0.5) (update :oy clamp01 0.5)
      (update :to #(when (and (string? %) (contains? existing %) (not= % (:id p))) %))))

(defn- put-all!
  "Replace every portal. Returns {:portals [...]} or {:error ... :id ...}
  for the first one whose source doesn't compile."
  [{:keys [state fns] :as ps} new-portals]
  (let [new-portals (map with-source new-portals)
        compiled    (for [p new-portals] [p (compile-portal p)])]
    (if-let [[p {:keys [error problems]}] (first (filter (comp :error second) compiled))]
      {:error (str (or (:id p) "portal") ": " error (when (seq problems) (str " " problems))) :id (:id p)}
      (let [ids (set (map :id new-portals))]
        (reset! fns (into {} (for [[p {f :fn}] compiled] [(:id p) f])))
        (swap! state (fn [s]
                       (assoc s
                              :portals (into (sorted-map) (for [p new-portals] [(:id p) (tidy p ids)]))
                              :next (max (:next s)
                                         (inc (reduce max 0 (keep #(some-> (re-matches #"p(\d+)" (str (:id %))) second parse-long)
                                                                  new-portals)))))))
        (announce! ps)
        {:portals (portals ps)}))))

(defn add!
  "Add a portal of `kind` (a name from `kinds`), or with its own :source.
  Without a place, it lands somewhere random."
  [{:keys [state] :as ps} {:keys [kind source] :as p}]
  (cond
    (>= (count (:portals @state)) max-portals)
    {:error (str "at most " max-portals " portals")}

    (and (nil? source) (not (kinds-by-name kind)))
    {:error (str "no kind called " (pr-str kind) "; try one of " (mapv :kind kinds))}

    :else
    (let [id (str "p" (:next @state))
          r  #(+ 0.12 (rand 0.76))
          p  (merge {:x (r) :y (r) :ox (r) :oy (r)} p {:id id :kind (or kind "custom")})
          res (put-all! ps (conj (vec (vals (:portals @state))) p))]
      (if (:error res) res (assoc res :id id)))))

(defn remove!
  "Remove a portal; links into it are dropped."
  [{:keys [state] :as ps} id]
  (if-not (contains? (:portals @state) id)
    {:error (str "no portal " id)}
    (put-all! ps (for [[pid p] (:portals @state) :when (not= pid id)]
                   (cond-> p (= id (:to p)) (dissoc :to))))))

(defn update!
  "Change a portal: move it (:x :y :ox :oy), link it (:to, nil to unlink),
  or give it new :source."
  [{:keys [state] :as ps} id changes]
  (if-let [p (get-in @state [:portals id])]
    (let [changes (select-keys changes [:x :y :ox :oy :to :source])
          p (cond-> (merge p changes)
              (contains? changes :source) (assoc :kind "custom"))]
      (put-all! ps (vals (assoc (:portals @state) id p))))
    {:error (str "no portal " id)}))

(defn set-auto! [{:keys [state] :as ps} on?]
  (swap! state assoc :auto? (boolean on?))
  (announce! ps)
  (boolean on?))

(defn reset-portals!
  "Back to the known-good portals."
  [ps]
  (put-all! ps known-good))

(defn restore!
  "Put back portals saved earlier (from the journal)."
  [{:keys [state] :as ps} saved auto?]
  (when (some? auto?) (swap! state assoc :auto? (boolean auto?)))
  (put-all! ps saved))

;; ---------------------------------------------------------------------------
;; Passing through

(defn- tidy-mote [m portal-id]
  (when (map? m)
    (let [m (select-keys m [:r :hue :vx :vy :notes :form :gen :trail])
          m (cond-> m
              (number? (:r m))     (update :r #(max 0.2 (min 6.0 (double %))))
              (number? (:hue m))   (update :hue #(mod (double %) 360.0))
              (not (sequential? (:notes m))) (dissoc :notes)
              (> (count (pr-str (:form m))) max-form-chars) (dissoc :form))]
      (as-> m m
        (if-let [ns (some->> (:notes m) (filter string?) (take 16) vec not-empty)]
          (assoc m :notes ns)
          (dissoc m :notes))
        (if portal-id
          (assoc m :trail (vec (take-last 6 (conj (vec (filter string? (:trail m))) portal-id))))
          (cond-> m (not (sequential? (:trail m))) (dissoc :trail)))))))

(defn- remember! [{:keys [state journal]} portal-id motes]
  (let [entries (for [m motes] {:at (now-ms) :portal portal-id :mote m})]
    (swap! state update :history #(vec (take-last history-size (into % entries))))
    (when-let [j @journal] (j entries))))

(defn- pick-past [{:keys [state]}]
  (let [cutoff (- (now-ms) past-min-ms)
        old    (filter #(< (:at %) cutoff) (:history @state))]
    (when (seq old) (:mote (rand-nth (vec old))))))

(defn- call-portal
  "Run portal `id`'s function on one mote. Returns a vector of motes."
  [ps id f mote]
  (let [fut (future (f {:mote mote :past (pick-past ps) :portal id}))]
    (try
      (let [out (.get ^java.util.concurrent.Future fut call-timeout-ms TimeUnit/MILLISECONDS)]
        (->> (cond (map? out) [out] (sequential? out) out :else [])
             (keep #(tidy-mote % id))
             (take max-motes-out)
             vec))
      (catch TimeoutException _
        (future-cancel fut)
        (page/log! (:page ps) (str "portal " id " took too long; the mote was lost"))
        [])
      (catch Exception e
        (page/log! (:page ps) (str "portal " id " threw: " (ex-message (or (ex-cause e) e))))
        []))))

(defn run-chain
  "Send `motes` into portal `id` and on through any portals it links to.
  Returns {:exit id :hops n :motes [...]}, or nil if there's no such portal."
  [{:keys [state fns] :as ps} id motes]
  (let [s @state]
    (when (contains? (:portals s) id)
      (loop [id id, motes (vec (take max-motes-in (keep #(tidy-mote % nil) motes))), seen #{}, hops 1]
        (let [f   (get @fns id)
              out (if f (vec (take max-motes-out (mapcat #(call-portal ps id f %) motes))) motes)
              nxt (get-in s [:portals id :to])]
          (remember! ps id motes)
          (if (and nxt (not (seen nxt)) (< hops max-hops) (seq out) (contains? (:portals s) nxt))
            (recur nxt out (conj seen id) (inc hops))
            {:exit id :hops hops :motes out}))))))

(defn through!
  "Motes fell into portal `id` on some page. They come out of the far end
  of the chain, in every open page, after a moment. Runs off the caller's
  thread. Returns true if there was such a portal."
  [{:keys [state page intake] :as ps} id motes]
  (if-not (contains? (:portals @state) id)
    false
    (let [{orgs true motes false} (group-by #(boolean (and (map? %) (map? (:organism %)))) motes)]
      ;; Organisms don't go through the portal's function: the portal is a
      ;; door into the server's world (see on-intake!).
      (when-let [f (and (seq orgs) @intake)]
        (a/thread
          (try (f id (mapv :organism orgs))
               (catch Throwable t (log/warn t "organisms couldn't come through")))))
      (when (seq motes)
        (a/thread
          (try
            (when-let [{:keys [exit hops motes]} (run-chain ps id motes)]
              (a/<!! (a/timeout (* hops hop-ms)))
              (when (seq motes)
                (page/emit! page {:kind :emerge :portal exit :motes motes})))
            (catch Throwable t (log/warn t "portal chain failed")))))
      true)))

(defn- fresh-mote []
  {:r (+ 0.6 (rand 0.8)) :hue (rand-int 360)
   :notes [(rand-nth ["C5" "D5" "E5" "G5" "A5"])]})

(defn start!
  "The server's own play: while auto? is on, every few seconds a mote from
  memory (or a new one) goes through a random portal."
  [{:keys [state stop] :as ps}]
  (a/go-loop []
    (let [[_ ch] (a/alts! [stop (a/timeout auto-ms)])]
      (when-not (= ch stop)
        (let [s @state]
          (when (and (:auto? s) (seq (:portals s)))
            (let [id   (rand-nth (vec (keys (:portals s))))
                  mote (or (some-> (pick-past ps) (assoc :vx nil :vy nil)) (fresh-mote))]
              (through! ps id [mote]))))
        (recur))))
  ps)

(defn stop! [{:keys [stop]}] (a/close! stop))

(defn on-passages!
  "Call (f entries) with every batch of motes that goes through a portal
  (the journal uses this to keep them)."
  [{:keys [journal]} f]
  (reset! journal f))

(defn on-intake!
  "Call (f portal-id organisms) with the organisms that fall into a portal:
  motes that carry an :organism. The world takes them in."
  [{:keys [intake]} f]
  (reset! intake f))

(defn restore-history!
  "Put back motes from earlier runs, oldest first."
  [{:keys [state]} entries]
  (swap! state update :history #(vec (take-last history-size (into (vec entries) %)))))

(defn now-str [] (str (Instant/now)))

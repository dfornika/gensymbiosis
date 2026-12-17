(ns gensymbiosis.sides
  "Which side each player is on. A player commands one faction, the one
  whose home planet they picked, and several players can share a side.
  Nobody can pick the station: it's everyone's.

  With sign-in on, a player is their account (gensymbiosis.accounts), and
  their side is kept with it, so it lasts. With sign-in off (a server on
  your own machine), a page says who it is with an id it made up and
  keeps in its browser; those sides live in memory only.

  The sides on offer are the worlds that have a place of their own in
  gensymbiosis.life.places and are running here: not the station, and not
  the rebels, who have no world and no players."
  (:require [gensymbiosis.accounts :as accounts]
            [gensymbiosis.life.places :as places]))

(defn create
  "Sides for these accounts (nil with sign-in off)."
  [accts]
  {:accounts accts
   :guests   (atom {})
   :watchers (atom {})})

(defn station?
  "Is `faction` the station's? It belongs to nobody."
  [faction]
  (= :station (get-in places/by-id [faction :backdrop])))

(defn pickable?
  "Can a player pick `faction`: a planet with a floor of its own."
  [faction]
  (boolean (and (get-in places/by-id [faction :backdrop]) (not (station? faction)))))

(defn choices
  "The sides on offer, in places order: worlds in `world-ids` that are a
  planet with a floor of its own (not the station)."
  [world-ids]
  (let [have (set world-ids)]
    (filterv #(and (have %) (pickable? %)) places/ids)))

(defn who
  "Who a page is: {:sub ...} for a signed-in account, {:guest ...} for a
  page on a server without sign-in that gave a sensible id, else nil."
  [sides {:keys [sub guest]}]
  (cond
    (and (:accounts sides) sub) {:sub sub}
    (and (nil? (:accounts sides)) (string? guest) (re-matches #"[A-Za-z0-9_-]{6,40}" guest))
    {:guest guest}))

(defn side-of
  "The faction `player` picked, or nil. A pick of the station, from before
  it was taken off the list, counts as none, so they pick again."
  [sides {:keys [sub guest]}]
  (let [f (cond
            sub   (some-> (:accounts sides) (accounts/account sub) :side)
            guest (get @(:guests sides) guest))]
    (when (and f (not (station? f))) f)))

(defn- tell-all! [sides]
  (doseq [[_ f] @(:watchers sides)] (f)))

(defn pick!
  "Put `player` on side `faction`, one of `on-offer`. -> {:side faction}
  or {:error why}."
  [sides {:keys [sub guest] :as player} faction on-offer]
  (cond
    (nil? player) {:error "sign in to pick a side"}
    (not (some #{faction} on-offer)) {:error (str "no side " (pr-str faction))}
    :else (do (if sub
                (accounts/set-side! (:accounts sides) sub faction)
                (swap! (:guests sides) assoc guest faction))
              (tell-all! sides)
              {:side faction})))

(defn counts
  "How many players are on each side: {faction n}."
  [sides]
  (frequencies
   (remove station?
   (concat (keep :side (some-> (:accounts sides) accounts/all
                               (->> (filter #(= :approved (:status %))))))
           (vals @(:guests sides))))))

(defn suggest
  "The side with the fewest players, the first in places order on a tie."
  [sides on-offer]
  (let [n (counts sides)]
    (first (sort-by #(get n % 0) on-offer))))

(defn watch!
  "Call `f` (no arguments) whenever anyone changes side, until `unwatch!`
  with the same `k`."
  [sides k f]
  (swap! (:watchers sides) assoc k f))

(defn unwatch! [sides k]
  (swap! (:watchers sides) dissoc k))

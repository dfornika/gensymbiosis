(ns gensymbiosis.contest
  "What the sides fight over, with every number in `config`.

  - Each planet has a Replicator in its middle, where its side's robots
    come from. Another side's robots can shoot it down; then the planet
    makes no robots for its side until it rebuilds itself, a few minutes
    later (gensymbiosis.battle).
  - The Command Deck, the room in the middle of the station, is king of
    the hill. A side takes it by being the only one there, with a few
    robots, for long enough; it then holds it until another side does the
    same. Strong stay strong: holding needs nobody there.
  - The side that holds it sees every world without fog, hears when an
    outbreak starts anywhere, and its robots shake off a share of the
    viruses that would get into them.
  - Crowds spread viruses: an infected robot with many others close by
    passes its virus on, the more so the bigger the crowd and twice over
    on the Command Deck (gensymbiosis.world). The holder's resistance
    only softens this."
  (:refer-clojure :exclude [rand])
  (:require [gensymbiosis.life.rng :refer [rand]]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]))

(def config
  "Every number of the contest, in one place.
    :replicator  hp: its health; radius: its size, in heights; down-s:
                 seconds without production once it's shot down.
    :deck        room: the station room that's the Command Deck; take-s:
                 seconds a side must hold it alone to take it; least: the
                 fewest robots that count as holding it.
    :holder      resistance: the chance the holder's robots shake off a
                 virus that would get in.
    :crowd       radius: how close counts as crowded, in heights; free:
                 neighbours that add nothing; per: the chance each tick
                 (half a second) an infected robot passes its virus on,
                 for each neighbour past `free`; most: the most that
                 chance gets; deck: how much more it spreads on the
                 Command Deck.
    :raid        meal: the least energy a raider comes out of a gate with
                 (it marched there instead of eating); spread: how far,
                 in heights, robots coming through a gate scatter from it."
  {:replicator {:hp 1500.0 :radius 0.045 :down-s 180}
   :deck       {:room :command :take-s 45 :least 3}
   :holder     {:resistance 0.25}
   :crowd      {:radius 0.05 :free 3 :per 0.004 :most 0.06 :deck 2.0}
   :raid       {:meal 20.0 :spread 0.04}})

;; ---------------------------------------------------------------------------
;; The Command Deck

(defn contender?
  "Can `faction` take the Command Deck: a planet's side, not the station's
  or the rebels'."
  [faction]
  (let [b (get-in places/by-id [(str faction) :backdrop])]
    (boolean (and b (not= :station b)))))

(defn on-deck?
  "Is world position [x y] of the station on the Command Deck?"
  [[x y]]
  (= (get-in config [:deck :room]) (:id (station/room-at x y))))

(defn who-is-on-deck
  "How many robots of each faction stand on the Command Deck of `s` (the
  station's state): {faction n}."
  [s]
  (frequencies (keep (fn [h] (when (and (:pos h) (on-deck? (:pos h))) (:faction h))) (vals (:hosts s)))))

(defn deck-second
  "The Command Deck one second on. `deck` is {:holder :claim :progress
  :took}: the side that holds it, the side trying to take it, how many
  seconds it has been there alone, and the time `now` (seconds) it was
  last taken. `on` is who stands there ({faction n})."
  [deck on now]
  (let [{:keys [take-s least]} (:deck config)
        [[f n] & more] (seq on)
        alone (when (and f (empty? more) (contender? f) (>= n least)) f)
        {:keys [holder claim progress]} deck
        progress (or progress 0)]
    (cond
      ;; Nobody alone there (empty or contested): a claim fades.
      (or (nil? alone) (= alone holder))
      (let [p (max 0 (dec progress))]
        (if (zero? p) (dissoc deck :claim :progress) (assoc deck :progress p)))

      (not= alone claim)
      (assoc deck :claim alone :progress 1)

      (>= (inc progress) take-s)
      (-> deck (assoc :holder alone :took now) (dissoc :claim :progress))

      :else (assoc deck :progress (inc progress)))))

(defn holder
  "The side that holds the Command Deck, as world `s` knows it: the
  station keeps the deck, other worlds hear of it (gensymbiosis.environments)."
  [s]
  (or (get-in s [:deck :holder]) (:deck-holder s)))

(defn resists?
  "Does `host` shake off a virus, its side holding the Command Deck?"
  [s host]
  (and (some? (:faction host)) (= (:faction host) (holder s))
       (< (rand) (get-in config [:holder :resistance]))))

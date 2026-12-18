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
    :board       zone: the time zone whose midnight starts a new day for
                 the leaderboard of time held on the Command Deck.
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
                 in heights, robots coming through a gate scatter from it.
    :store       cap: the most a side's store of energy holds (what it builds
                 with, charges and moves its gates with); rate: the most
                 its home planet's robots put into it a second, from what
                 they'd have spent dividing when the side can't grow any
                 bigger there (the flywheel adds on top).
    :rebel-gene  a hidden gene that can turn any robot rebel
                 (gensymbiosis.world). arise: the chance a newborn gets it
                 anew; pickup: the chance a virion copied out of a carrier
                 takes it along; takes: the chance an infection with such a
                 virus writes it into the robot for good; stress: how
                 stressed (0-1, from going hungry) a carrier must be before
                 it may wake; stress-chance: the chance each tick (half a
                 second) that a stressed carrier wakes; rally: the chance
                 each carrier close by wakes with it (an uprising); radius: how close,
                 in heights, awake rebels must be to recruit; recruit: the
                 chance each tick, for each awake rebel that close, that a
                 carrier joins them; most: the most awake rebels a world
                 holds before no more wake (or divide) there."
  {:replicator {:hp 1500.0 :radius 0.045 :down-s 180}
   :deck       {:room :command :take-s 45 :least 3}
   :board      {:zone "America/Vancouver"}
   :holder     {:resistance 0.25}
   :crowd      {:radius 0.05 :free 3 :per 0.004 :most 0.06 :deck 2.0}
   :raid       {:meal 20.0 :spread 0.04}
   :store      {:cap 250.0 :rate 0.4}
   :rebel-gene {:arise 0.01 :pickup 0.3 :takes 0.5 :stress 0.6 :stress-chance 0.003
                :rally 0.5 :radius 0.06 :recruit 0.03 :most 12}})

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

(defn day-of
  "The leaderboard's day at `now` (epoch seconds), as \"2026-12-18\", in
  the board's time zone."
  [now]
  (str (.toLocalDate (.atZone (java.time.Instant/ofEpochSecond (long now))
                              (java.time.ZoneId/of (get-in config [:board :zone]))))))

(defn hold-second
  "The leaderboard on `deck` one second on, at `now` (epoch seconds): the
  side holding it gets a second more in :held {faction seconds}, and a
  new :day starts everyone again at nothing (so does a new server)."
  [deck now]
  (let [day  (day-of now)
        deck (if (= day (:day deck)) deck (assoc deck :day day :held {}))]
    (if-let [h (:holder deck)]
      (update-in deck [:held h] (fnil inc 0))
      deck)))

(defn board
  "Time held on the Command Deck today, most first: [[faction seconds]]."
  [held]
  (sort-by (fn [[f n]] [(- n) f]) (filter (comp pos? val) held)))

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

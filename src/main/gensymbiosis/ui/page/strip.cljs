(ns gensymbiosis.ui.page.strip
  "The row of world buttons along the bottom of the canvas page
  (gensymbiosis.ui.page/world-switch): which order they go in, and your
  side's store of energy on your own world's button."
  (:require [gensymbiosis.life.places :as places]
            [gensymbiosis.life.station :as station]))

(defn strip-order
  "The worlds `ids` in the order the bottom row shows them: the station in
  the middle, each planet on the side its gate opens on in the station
  (gensymbiosis.life.station/gate-side), top first, and anything else at
  the end."
  [ids]
  (let [station? #(= :station (get-in places/by-id [% :backdrop]))
        have  (set ids)
        home  (filter #(and (have %) (station? %)) places/ids)
        side  (fn [s] (filter #(and (have %) (not (station? %)) (= s (station/gate-side (places/by-id %)))) places/ids))
        known (set (concat (side :left) home (side :right)))]
    (vec (concat (side :left) home (side :right) (sort (remove known ids))))))

(defn store
  "Your side's store of energy, what it builds and keeps its gates going
  with (gensymbiosis.battle/spendable): kept on your own world, so read
  from your world's entry in `envs` (the environments view's :envs).
  Nil when you haven't picked a side."
  [envs mine]
  (when mine
    (or (some #(when (= mine (:id %)) (:battery %)) envs) 0)))

(defn store-text
  "Your store as the bottom row shows it: \"180/250\" with the cap, or
  just \"180\" without one."
  [level cap]
  (str (js/Math.round level) (when cap (str "/" (js/Math.round cap)))))

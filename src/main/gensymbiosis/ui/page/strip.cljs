(ns gensymbiosis.ui.page.strip
  "The row of world buttons along the bottom of the canvas page
  (gensymbiosis.ui.page/world-switch): which order they go in, and your
  side's energy on each."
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

(defn spendable
  "What side `mine` could spend on building on world `env` (an entry of
  the environments view): its robots' energy there, and its battery on
  its own world (gensymbiosis.battle/spendable)."
  [env mine]
  (when mine
    (+ (get-in env [:sides mine :energy] 0)
       (if (= mine (:id env)) (:battery env 0) 0))))

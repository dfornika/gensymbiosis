(ns gensymbiosis.life.places
  "The station, the planets and the factions, in one place: each has a
  short id that the server, the API and saved worlds use, and that never
  changes, and a name that players see, which can.

  To rename a place, change its :name here. Nothing else needs to move:
  the pages, the profile cards and the Environments panel all read names
  from `name-of`.

  The rest of each entry is how the place looks and fits together:
    :colour    its faction's colour on the canvas
    :backdrop  its floor (gensymbiosis.life.sprites/backdrop); places
               not listed here are open space
    :gate      which gate spot leads to it from other worlds: on the
               station, the planets' are its four corner rooms")

(def planet-size
  "How big a planet's battlefield is, each way, in the units robots pace
  and see in (the station has its own size, gensymbiosis.life.station/size).
  The server's distances and the canvas both scale by it."
  1.4)

(def places
  "In faction order: a robot's faction travels to the pages as its place
  in this vector (gensymbiosis.battle/faction-index), so add new ones at
  the end."
  [{:id "home"      :name "Home"      :colour 0x4fd6ff :backdrop :station :gate 2}
   {:id "marsh"     :name "Marsh"     :colour 0x8cff5a :backdrop :ocean   :gate 0}
   {:id "highlands" :name "Highlands" :colour 0xc9a7ff :backdrop :ice     :gate 1}
   {:id "rebels"    :name "Rebels"    :colour 0xff7a2f                    :gate 5}
   {:id "dunes"     :name "Dunes"     :colour 0xffd84a :backdrop :dunes   :gate 3}
   ;; A placeholder name, until there's a better one.
   {:id "canyon"    :name "Canyon"    :colour 0xff6fd8 :backdrop :canyon  :gate 4}])

(def ids (mapv :id places))

(def by-id (into {} (map (juxt :id identity)) places))

(def other-colours
  "Colours for factions not in `places`."
  [0xff6fd8 0xf2f2f2 0xff4a4a])

(defn name-of
  "The name players see for place (or faction) `id`: its :name, or the id
  with a capital if it has none."
  [id]
  (let [id (str id)]
    (or (get-in by-id [id :name])
        (if (seq id) (str (.toUpperCase (subs id 0 1)) (subs id 1)) id))))

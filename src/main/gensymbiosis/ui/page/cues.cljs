(ns gensymbiosis.ui.page.cues
  "Sounds for what happens in the world the canvas shows: a falling chord
  at nightfall, a rising one at dawn, a little run of high notes when the
  world learns a word in its dreams, and a low note when many robots fall
  ill at once. Pure: it only says which notes; sound/play! plays them.")

(defn- shown [view]
  (let [id (:canvas view)]
    (some #(when (= id (:id %)) %) (:envs view))))

(defn cues
  "Notes for the change from the `old` environments view to the `new` one,
  for the environment the canvas shows. Nothing when the canvas has moved
  to another environment, so switching doesn't sound like an event."
  [old new]
  (let [a (shown old) b (shown new)]
    (when (and a b (= (:id a) (:id b)))
      (let [ia (get-in a [:census :I] 0) ib (get-in b [:census :I] 0)
            hosts (max 1 (get-in b [:census :hosts] 1))]
        (vec (concat
              (when (and (:night b) (not (:night a))) ["E4" "C4" "A3"])
              (when (and (:night a) (not (:night b))) ["A3" "C4" "E4" "A4"])
              (when (and (:learnt (:dream b))
                         (not= (:night (:dream a)) (:night (:dream b))))
                ["C5" "E5" "G5" "C6"])
              (when (>= (- ib ia) (max 3 (* 0.1 hosts))) ["C2"])))))))

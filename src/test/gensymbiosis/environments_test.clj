(ns gensymbiosis.environments-test
  "Several worlds side by side, each defined by a namespace, with links."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.environments :as envs]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- fresh []
  (doto (envs/create (world/create))
    (envs/define! envs/home envs/home-source)))

(deftest defining-environments
  (let [es (fresh)]
    (testing "a new environment from the text of its namespace"
      (let [r (envs/define! es "reef" "(def about \"Warm\") (def params {:contact 0.2}) (defn food [t] (range 5 9))")
            w (envs/world-of es "reef")]
        (is (= "reef" (:id r)))
        (is (true? (:created r)))
        (is (true? (:food r)))
        (is (= 0.2 (:contact (world/params w))))
        (is (= 0.5 (:metabolism (world/params w))) "other numbers stay the defaults")
        (is (= [5 6 7 8] (world/food-palette (world/state w))))
        (is (pos? (:hosts (world/census w))) "it starts with the seed organisms")
        (is (= "gensymbiosis.env.reef" (:namespace (envs/describe-one es "reef"))))))
    (testing "rewriting it while it runs keeps its organisms"
      (let [w  (envs/world-of es "reef")
            _  (dotimes [_ 5] (world/tick! w))
            r  (envs/define! es "reef" "(def params {:contact 0.01})")]
        (is (false? (:created r)))
        (is (identical? w (envs/world-of es "reef")))
        (is (= 5 (:tick (world/census w))))
        (is (= 0.01 (:contact (world/params w))))
        (is (nil? (world/food-palette (world/state w))) "no food function: the default")))
    (testing "bad definitions change nothing"
      (doseq [[src why] [["(def params {:nonsense 1})" #"unknown params"]
                         ["(def params {:contact -1})" #"non-negative"]
                         ["(defn food [t] [:a :b])" #"whole numbers"]
                         ["(defn food [t] (Thread/sleep 5000) [1])" #"whole numbers"]
                         ["(def about 3)" #"about"]
                         ["(unbalanced" #"EOF|Exception"]
                         ["(throw (ex-info \"no\" {}))" #"no"]]]
        (let [r (envs/define! es "reef" src)]
          (is (re-find why (str (:error r))) src)))
      (is (= 0.01 (:contact (world/params (envs/world-of es "reef")))))
      (is (= "(def params {:contact 0.01})" (:source (envs/describe-one es "reef")))))
    (testing "ids, and how many"
      (is (:error (envs/define! es "Not OK" "")))
      (dotimes [i 10] (envs/define! es (str "e" i) ""))
      (is (= envs/max-environments (count (envs/ids es))))
      (is (re-find #"already" (:error (envs/define! es "one-more" "")))))
    (testing "home can be rewritten but not removed"
      (is (:error (envs/remove! es envs/home)))
      (is (= {:contact 0.07} (:params (envs/define! es envs/home "(def params {:contact 0.07})")))))
    (testing "removing one"
      (envs/link! es envs/home "reef" 1)
      (is (true? (envs/remove! es "reef")))
      (is (nil? (envs/world-of es "reef")))
      (is (empty? (envs/links es)) "and its links"))))

(deftest migration
  (let [es (fresh)]
    (envs/define! es "marsh" (get envs/starters "marsh"))
    (is (:error (envs/link! es envs/home "nowhere" 0.5)))
    (is (:error (envs/link! es envs/home "marsh" 2)))
    (envs/link! es envs/home "marsh" 1.0)
    (let [before (count (:hosts (world/state (envs/world-of es "marsh"))))
          moves  (vec (mapcat (fn [_] (envs/migrate-once! es)) (range 20)))
          marsh  (world/state (envs/world-of es "marsh"))
          arrived (filter #(= "from home" (:via %)) (concat (vals (:hosts marsh)) (vals (:viruses marsh))))]
      (is (seq moves) "organisms move along a link")
      (is (every? #(= [envs/home "marsh"] (subvec % 0 2)) moves))
      (is (= (count moves) (count arrived)))
      (is (= (count moves) (:moved (first (envs/links es)))))
      (is (>= (+ (count (:hosts marsh)) (count (:viruses marsh))) before))
      (is (every? #(nil? (get-in (world/state (envs/world-of es envs/home)) [:hosts %]))
                  (map #(nth % 2) moves))
          "and leave where they came from"))
    (testing "a link of 0 is no link"
      (envs/link! es envs/home "marsh" 0)
      (is (empty? (envs/links es)))
      (is (empty? (envs/migrate-once! es))))))

(deftest starters-and-saving
  (let [es (envs/install-starters! (fresh))]
    (is (= #{"home" "marsh" "highlands" "dunes" "canyon"} (set (envs/ids es))))
    (is (= 8 (count (envs/links es))) "each planet starts with its one gate, to the station")
    (is (= "home" (:id (first (envs/describe es)))))
    (testing "the highlands' food drifts with the seasons"
      (let [w (envs/world-of es "highlands")]
        (is (= (range 0 16) (world/food-palette (assoc (world/state w) :tick 0))))
        (is (= (range 4 20) (world/food-palette (assoc (world/state w) :tick 100))))))
    (testing "they run, and stop"
      (envs/start! es)
      (try
        (is (world/running? (envs/world-of es "marsh")))
        (finally (envs/stop! es)))
      (is (not (world/running? (envs/world-of es "marsh")))))
    (testing "saved and put back"
      (dotimes [_ 10] (world/tick! (envs/world-of es "marsh")))
      (envs/define! es "reef" "(def params {:contact 0.3})")
      (let [saved (read-string (pr-str (envs/saveable es)))
            es2   (fresh)]
        (is (empty? (envs/restore! es2 saved)))
        (is (= (set (envs/ids es)) (set (envs/ids es2))))
        (is (= (envs/links es) (map #(assoc % :moved 0) (envs/links es2))))
        (is (= 10 (:tick (world/census (envs/world-of es2 "marsh")))))
        (is (= 0.3 (:contact (world/params (envs/world-of es2 "reef")))))
        (is (some? (world/food-palette (world/state (envs/world-of es2 "marsh")))) "food comes back from the source")
        (is (:restored? @(:state es2)))))
    (testing "home keeps numbers changed since its definition"
      (let [saved (read-string (pr-str (envs/saveable es)))
            es2   (fresh)]
        (world/set-params! (envs/world-of es2 "home") {:contact 0.123})
        (envs/restore! es2 saved)
        (is (= 0.123 (:contact (world/params (envs/world-of es2 "home")))))))
    (testing "reset goes back to the starters"
      (envs/reset-environments! es)
      (is (= #{"home" "marsh" "highlands" "dunes" "canyon"} (set (envs/ids es))))
      (is (zero? (:tick (world/census (envs/world-of es "marsh"))))))))

(deftest the-canvas-and-the-view
  (let [es       (envs/install-starters! (fresh))
        attached (atom #{})
        views    (atom [])]
    (envs/on-canvas! es (fn [w on?] (swap! attached (if on? conj disj) w)))
    (envs/on-view! es #(swap! views conj %))
    (is (= "home" (envs/canvas es)))
    (is (= #{(envs/world-of es "home")} @attached) "home is wired to the pages at the start")
    (testing "pointing the canvas at another environment rewires it"
      (is (= {:canvas "marsh"} (envs/set-canvas! es "marsh")))
      (is (= #{(envs/world-of es "marsh")} @attached))
      (is (= "marsh" (:canvas (last @views))) "and the pages hear about it")
      (is (:error (envs/set-canvas! es "atlantis")))
      (is (= "marsh" (envs/canvas es))))
    (testing "the view has every environment, with its history and strains"
      (dotimes [_ 5] (world/tick! (envs/world-of es "marsh")))
      (let [{:keys [canvas envs links]} (envs/view es)
            marsh (some #(when (= "marsh" (:id %)) %) envs)]
        (is (= "marsh" canvas))
        (is (= ["home" "canyon" "dunes" "highlands" "marsh"] (map :id envs)))
        (is (= 8 (count links)))
        (is (= 5 (count (:history marsh))))
        (is (every? #(= 4 (count %)) (:history marsh)))
        (is (nat-int? (:strains marsh)))
        (is (every? (comp string? :genome) (:top marsh)))
        (is (= (pr-str (envs/view es)) (pr-str (read-string (pr-str (envs/view es))))) "it survives EDN")))
    (testing "it's saved"
      (let [es2 (fresh)]
        (envs/restore! es2 (read-string (pr-str (envs/saveable es))))
        (is (= "marsh" (envs/canvas es2)))))
    (testing "removing the canvas environment, or a reset, puts it back on home"
      (envs/remove! es "marsh")
      (is (= "home" (envs/canvas es)))
      (is (= #{(envs/world-of es "home")} @attached))
      (envs/set-canvas! es "highlands")
      (envs/reset-environments! es)
      (is (= "home" (envs/canvas es)))
      (is (= #{(envs/world-of es "home")} @attached)))))

(deftest an-environment-can-read-macros-its-own-way
  (let [es (fresh)
        r  (envs/define! es "dunes" "(def macros {0 {:name 'reproduce :bytes [4 40 :_ 12]}})")
        w  (envs/world-of es "dunes")]
    (is (nil? (:error r)) (pr-str r))
    (is (= 'reproduce (get-in (world/state w) [:macros 0 :name])))
    (is (= '[(map (+ 8))] (dna/proteins [240 7] (:macros (world/state w)))) "byte 240 means something else here")
    (is (:error (envs/define! es "dunes" "(def macros {99 {:bytes [1]}})")))))

(deftest the-view-carries-receptors-and-coats
  (let [es (doto (envs/create (world/create)) (envs/define! envs/home envs/home-source) (envs/install-starters!))]
    (doseq [id (envs/ids es)] (dotimes [_ world/types-every] (world/tick! (envs/world-of es id))))
    (let [c (world/census (envs/world-of es "marsh"))
          v (some #(when (= "marsh" (:id %)) %) (:envs (envs/view es)))
          [rs cs] (last (:types v))]
      (is (<= (:hosts c) (reduce + (vals (:receptors c))))
          "every robot counts once per receptor site, or once under :none")
      (is (= (reduce + (vals (:receptors c))) (reduce + rs)))
      (is (= (reduce + (vals (:coats c))) (reduce + cs)))
      (is (= 17 (count rs) (count cs)) "16 sites and none")
      (is (= (get (:receptors c) :none 0) (nth rs 16)))
      (is (= 1 (count (:types v))) "a point every types-every ticks"))))

(deftest every-place-has-a-name-players-see
  (let [es (envs/install-starters! (fresh))]
    (doseq [id (envs/ids es)]
      (is (contains? places/by-id id) (str id " is in gensymbiosis.life.places"))
      (is (seq (places/name-of id))))
    (is (= "Unknown-place" (places/name-of "unknown-place")) "a place with no name gets its id, capitalised")))

(deftest the-galaxy-is-sampled-for-its-charts
  (let [es (envs/install-starters! (fresh))]
    (dotimes [_ 3] (envs/migrate-once! es))
    (dotimes [_ 3] (envs/sample-galaxy! es))
    (let [{:keys [galaxy envs]} (envs/view es)
          {:keys [worlds energy infected]} (peek (:points galaxy))]
      (is (= 3 (count (:points galaxy))))
      (is (= 10 (:every-s galaxy)) "a sample every ten seconds")
      (is (= (set (map :id envs)) (set (keys worlds)) (set (keys infected))))
      (is (every? #(<= 0.0 % 1.0) (vals infected)))
      (is (every? nat-int? (mapcat vals (vals worlds))))
      (is (every? number? (vals energy)))
      (testing "each world carries its sides and its gate ends"
        (doseq [{:keys [id sides gates]} envs]
          (is (= (get worlds id) (into {} (map (fn [[f v]] [f (:n v)])) sides)) id)
          (doseq [[gid side to charge health open] gates]
            (is (string? gid))
            (is (string? to))
            (is (<= 0 health 100))
            (is (boolean? open))
            (when (some? charge) (is (= side (if (= id "home") "home" id)) "a side charges only its own ends")))))
      (is (= (pr-str galaxy) (pr-str (read-string (pr-str galaxy)))) "it survives EDN"))
    (dotimes [_ (+ 5 envs/galaxy-points)] (envs/sample-galaxy! es))
    (is (= envs/galaxy-points (count (get-in (envs/view es) [:galaxy :points]))) "only the last fifteen minutes")))

(defn- id-num [id] (parse-long (subs id 1)))

(deftest worlds-never-hand-out-the-same-id
  (let [es (doto (fresh) envs/install-starters!)
        ws (into {} (for [id (envs/ids es)] [id (envs/world-of es id)]))]
    (testing "each world counts in steps of id-stride, from its own offset"
      (is (= (count ws) (count (distinct (map #(mod (:next (world/state %)) envs/id-stride) (vals ws))))))
      (is (every? #(= envs/id-stride (:id-stride (world/state %))) (vals ws))))
    (testing "a newcomer's id from another world doesn't move the counter"
      (let [w    (ws "marsh")
            before (:next (world/state w))
            id   (str "h" (+ before (* 10 envs/id-stride) 1))
            g    (:genome (first (vals (:hosts (world/state (ws "dunes"))))))]
        (world/arrive! w "from dunes" [{:id id :kind :host :genome g :faction "dunes"}])
        (is (some? (get-in (world/state w) [:hosts id])))
        (is (= before (:next (world/state w))))))
    (testing "with robots and viruses crossing, no two worlds give out the same id"
      (dotimes [_ 40]
        (doseq [w (vals ws)] (world/tick! w))
        (envs/migrate-once! es))
      (let [born (for [[env w] ws
                       [id {:keys [born]}] (:lineage (world/state w))
                       :when (and born (= (mod (id-num id) envs/id-stride)
                                          (mod (:next (world/state w)) envs/id-stride)))]
                   [id env])]
        (is (seq born))
        (is (= (count born) (count (distinct (map first born)))))))
    (testing "worlds that did share their ids part ways"
      (doseq [w (vals ws)] (swap! (:state w) assoc :next 3000000 :id-stride 1))
      (envs/separate-ids! es)
      (let [nexts (map #(:next (world/state %)) (vals ws))]
        (is (every? #(>= % 3000000) nexts))
        (is (= (count ws) (count (distinct (map #(mod % envs/id-stride) nexts)))))))))

(deftest a-lost-gate-takes-its-link-with-it
  (let [es (envs/create (world/create))]
    (envs/define! es envs/home envs/home-source)
    (envs/define! es "marsh" "(def params {})")
    (envs/define! es "dunes" "(def params {})")
    (envs/link! es "marsh" "dunes" 0.05)
    (envs/link! es "dunes" "marsh" 0.05)
    (envs/migrate-once! es)
    (swap! (:state (envs/world-of es "dunes")) update :gates-lost (fnil conj #{}) ["marsh" "dunes"])
    (envs/migrate-once! es)
    (is (= [["dunes" "marsh"]] (mapv (juxt :from :to) (envs/links es))) "only marsh's gate goes; dunes' own stays")
    (is (nil? (:gates-lost (world/state (envs/world-of es "dunes")))))
    (is (= #{"marsh"} (set (:gates-out (world/state (envs/world-of es "dunes"))))))
    (is (empty? (:gates-in (world/state (envs/world-of es "dunes")))))))

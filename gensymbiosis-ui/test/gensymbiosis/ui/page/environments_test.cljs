(ns gensymbiosis.ui.page.environments-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.ui.page.environments :as envs]))

(deftest the-map-layout
  (let [at (envs/layout ["home" "highlands" "marsh" "reef"])]
    (is (= 4 (count at)))
    (is (= 4 (count (set (vals at)))) "no two in the same place")
    (is (every? (fn [[_ [x y]]] (and (<= 0 x envs/width) (<= 0 y envs/height))) at) "all on the map")
    (is (< (first (at "home")) (first (at "marsh"))) "home on the left"))
  (is (= 1 (count (envs/layout ["home"])))))

(deftest colours-and-curves
  (is (= 130 (envs/infected-hue {:hosts 10 :I 0})))
  (is (= 0 (envs/infected-hue {:hosts 10 :I 10})))
  (is (= 130 (envs/infected-hue {:hosts 0 :I 0})))
  (is (re-matches #"M[-\d.]+,[-\d.]+ Q[-\d.]+,[-\d.]+ [-\d.]+,[-\d.]+"
                  (envs/edge-path [0 0] [100 0] 10 10))))

(deftest futures-get-a-verdict
  (is (re-find #"agree" (envs/verdict 0.01)))
  (is (re-find #"differ" (envs/verdict 0.05)))
  (is (re-find #"chaos" (envs/verdict 0.2))))

(deftest a-sweep-says-where-it-tips
  (is (= "Futures scatter most at contact 0.25, spread 17% (close to chaos)"
         (envs/sweep-summary {:param "contact" :wildest 0.25
                             :points [{:value 0.01 :spread 0.02} {:value 0.25 :spread 0.17}]})))
  (is (nil? (envs/sweep-summary {:param "contact" :points []}))))

(deftest a-night-in-the-dream-world-reads-as-a-sentence
  (is (= "Night 2: dreamt up 8 robots; the best scored 69 against the real robots' 40, and walked out as h120"
         (envs/fantasy-line {:night 2 :fantasies 8 :best 69 :bar 40 :walked-out "h120"})))
  (is (= "Night 3: dreamt up 8 robots; the best scored 35 against the real robots' 38, so it stayed a dream"
         (envs/fantasy-line {:night 3 :fantasies 8 :best 35 :bar 38}))))

(deftest paralogs-read-as-sentences
  (is (= "Night 3: copied dream661 as dream702, and 4 robots switched to the copy"
         (envs/paralog-line {:night 3 :copied "dream661" :as "dream702" :moved 4})))
  (is (= "Night 5: dream702 drifted, byte 1 now 1f (was 0a)"
         (envs/paralog-line {:night 5 :drifted "dream702" :at 1 :from 10 :to 31}))))

(defn- counts [m] (mapv #(get m % 0) (range 17)))

(deftest the-red-queen-says-who-fits
  (let [t (fn [rs cs] [(counts rs) (counts cs)])]
    (is (= "Most robots carry receptor 3 (75%); most free viruses wear coat 1 (75%), which fits. The commonest coat changed 0 times here."
           (envs/red-queen-line [(t {3 3 5 1} {1 3 7 1})] 1)) "3 and 1 are one bit apart")
    (is (= "Most robots carry receptor 3 (100%); most free viruses wear coat 12 (100%), which doesn't fit. The commonest coat changed 1 time here."
           (envs/red-queen-line (concat (repeat 3 (t {3 1} {1 1})) (repeat 3 (t {3 1} {12 1}))) 1)))
    (is (= "Most robots carry no receptors (100%); most free viruses wear no coats (100%), and those fit. The commonest coat changed 0 times here."
           (envs/red-queen-line [(t {16 4} {16 2})] 1)))
    (is (re-find #"changed 0 times" (envs/red-queen-line (for [c [1 7 1 7 1 7]] (t {3 1} {c 1})) 1))
        "a flicker isn't a change")
    (is (= "No robots; no free viruses. The commonest coat changed 0 times here."
           (envs/red-queen-line [(t {} {})] 1)))))

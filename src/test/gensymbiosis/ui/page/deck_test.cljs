(ns gensymbiosis.ui.page.deck-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.page.deck :as deck]))

(defn- view [holder & envs]
  {:deck (when holder {:holder holder}) :envs (vec envs)})

(defn- env [id ill hosts] {:id id :census {:I ill :hosts hosts}})

(deftest the-deck-changing-hands-is-news
  (is (= [{:text "Marsh took the Command Deck: no fog for you, and outbreak warnings" :tone :good}]
         (deck/news (view nil) (view "marsh") "marsh")))
  (is (= [{:text "Dunes took the Command Deck from you" :tone :news}]
         (deck/news (view "marsh") (view "dunes") "marsh")))
  (is (= [{:text "Dunes took the Command Deck" :tone :news}]
         (deck/news (view "marsh") (view "dunes") "highlands")))
  (is (empty? (deck/news nil (view "marsh") "marsh")) "not on the first view a page gets")
  (is (empty? (deck/news (view "marsh") (view "marsh") "dunes"))))

(deftest the-holder-hears-of-outbreaks
  (let [before (view "marsh" (env "dunes" 2 40) (env "canyon" 5 40))
        after  (view "marsh" (env "dunes" 9 40) (env "canyon" 6 40))]
    (is (= ["dunes"] (deck/outbreaks before after)) "seven more ill of forty is an outbreak; one more isn't")
    (is (= [{:text "Outbreak starting on Dunes" :tone :warn}] (deck/news before after "marsh")))
    (is (empty? (deck/news before after "dunes")) "only the side that holds the deck")))

(deftest the-leaderboard-reads-plainly
  (is (= "0:42" (deck/clock 42)))
  (is (= "12:04" (deck/clock 724)))
  (is (= "1:05:09" (deck/clock 3909)))
  (is (= [["marsh" 90] ["dunes" 30]] (deck/board {"dunes" 30 "marsh" 90 "canyon" 0}))
      "most first, nobody with nothing"))

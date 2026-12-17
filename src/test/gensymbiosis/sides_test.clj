(ns gensymbiosis.sides-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.accounts :as accounts]
            [gensymbiosis.sides :as sides]))

(def worlds ["home" "marsh" "highlands" "dunes" "rebels"])

(deftest the-sides-on-offer-are-planets
  (is (= ["marsh" "highlands" "dunes"] (sides/choices worlds)))
  (is (= ["marsh"] (sides/choices ["marsh" "home" "somewhere"])) "not the station")
  (is (sides/station? "home"))
  (is (not (sides/pickable? "home")))
  (is (not (sides/pickable? "rebels"))))

(deftest guests-pick-a-side-on-a-server-without-sign-in
  (let [sd    (sides/create nil)
        offer (sides/choices worlds)
        dan   (sides/who sd {:guest "page-abc123"})
        told  (atom 0)]
    (is (= {:guest "page-abc123"} dan))
    (is (nil? (sides/who sd {:guest "x"})) "too short to be a page's id")
    (is (nil? (sides/who sd {:sub "someone"})) "no accounts here")
    (is (= "marsh" (sides/suggest sd offer)) "nobody anywhere yet: the first")
    (sides/watch! sd :w #(swap! told inc))
    (is (= {:side "marsh"} (sides/pick! sd dan "marsh" offer)))
    (is (= "marsh" (sides/side-of sd dan)))
    (is (= 1 @told) "watchers hear about it")
    (testing "the suggestion goes to a side with nobody on it"
      (sides/pick! sd {:guest "page-def456"} "highlands" offer)
      (is (= "dunes" (sides/suggest sd offer))))
    (is (:error (sides/pick! sd dan "home" offer)) "nobody can pick the station")
    (is (:error (sides/pick! sd dan "rebels" offer)) "the rebels have no players")
    (is (:error (sides/pick! sd nil "home" offer)) "nobody can't pick")
    (is (= {"marsh" 1 "highlands" 1} (sides/counts sd)))
    (testing "a pick of the station from before counts as none"
      (swap! (:guests sd) assoc "page-old999" "home")
      (is (nil? (sides/side-of sd {:guest "page-old999"})))
      (is (= {"marsh" 1 "highlands" 1} (sides/counts sd))))))

(deftest signed-in-players-keep-their-side-with-their-account
  (let [file  (str (java.io.File/createTempFile "accounts" ".edn"))
        _     (spit file "{}")
        accts (accounts/create {:accounts-file file :admins "boss@example.org"})
        _     (accounts/sign-in! accts {:sub "s1" :email "boss@example.org" :name "Boss"})
        _     (accounts/sign-in! accts {:sub "s2" :email "new@example.org" :name "New"})
        sd    (sides/create accts)
        offer (sides/choices worlds)]
    (is (nil? (sides/who sd {:guest "page-abc123"})) "with sign-in, no guests")
    (sides/pick! sd (sides/who sd {:sub "s1"}) "dunes" offer)
    (sides/pick! sd (sides/who sd {:sub "s2"}) "dunes" offer)
    (is (= "dunes" (sides/side-of sd {:sub "s1"})))
    (is (= {"dunes" 1} (sides/counts sd)) "a pending account doesn't count")
    (is (= "dunes" (:side (accounts/account (accounts/create {:accounts-file file}) "s1")))
        "read back from the file")))

(ns gensymbiosis.ui.page.profile-test
  (:require [cljs.test :refer [deftest is]]
            [gensymbiosis.ui.page.profile :as profile]))

(deftest weapons-in-words
  (is (= ["Fights with 2 lasers and 1 claw." nil]
         (profile/weapon-line {:weapons {:lasers 2 :claws 1} :lost {}})))
  (is (= ["No weapons: it can only run." "A virus broke 1 laser."]
         (profile/weapon-line {:weapons {:lasers 0 :claws 0} :lost {:dish 1}}))))

(deftest every-role-has-a-look
  (doseq [r [:weapon :armour :moving :sensing :program :surface :immune :clock :body :metabolism]]
    (is (contains? profile/role-looks r))))

(ns gensymbiosis.cells.storm-link-test
  "An agent and a page playing Storm through the server
  (gensymbiosis.cells.storm-link, gensymbiosis.http.storm-api)."
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.cells.storm :as storm]
            [gensymbiosis.cells.storm-link :as link]
            [gensymbiosis.http.storm-api :as storm-api]
            [malli.core :as malli]))

(def cfg storm/cfg)

(defn- flown [g secs] (reduce (fn [g _] (storm/advance cfg g {})) g (range (Math/round (/ secs (:dt cfg))))))

(defn- account [] {:sub (str (random-uuid))})

(defn- page
  "A page as the browser plays it: a fn that links once, carrying out what
  it's asked, and returns the server's answer."
  [k !game id]
  (let [done (atom [])]
    (fn []
      (let [sent @done
            r    (link/link! k {:page id :seen 0 :done sent :snap (storm/snapshot cfg @!game false)})]
        (reset! done (vec (for [{:keys [seq order]} (:orders r)
                                :let [{:keys [game error]} (storm/command cfg @!game order)]]
                            (do (when game (reset! !game game))
                                (cond-> {:seq seq} error (assoc :error error))))))
        r))))

(defn- act
  "Call storm_act while the page goes on linking."
  [acct link args]
  (let [r (future (link/call {:account acct} "storm_act" args))]
    (while (not (realized? r)) (link) (Thread/sleep 20))
    (:data @r)))

(deftest orders-reach-the-game-and-come-back
  (let [acct  (account)
        !game (atom (flown (storm/start (storm/fresh cfg 3)) 5.5))
        link  (page (:sub acct) !game "a")]
    (is (false? (:page_open (:data (link/call {:account acct} "storm_look" {})))) "nobody's playing yet")
    (link)
    (let [r (act acct link {:say "Here it comes." :wait 0
                            :weather {:kind "squall" :from "w"} :lure {:x 0.1 :y 0.1}
                            :hunters [{:id 9 :how "retreat"}]})]
      (is (= [true true false] (map :ok (:done r))))
      (is (re-find #"no hunter 9" (:why (last (:done r)))))
      (is (= [:squall :w] ((juxt :kind :from) (:forecast @!game))))
      (is (some? (:lure @!game)))
      (is (true? (:page_open r))))
    (testing "the page gets the words and the open moves"
      (let [{:keys [log agent orders]} (link)]
        (is (= [["storm" "Here it comes."] ["move" "calls Squall from the west"] ["move" "gathers its cells"]]
               (map (juxt :kind :text) log)))
        (is (true? agent))
        (is (empty? orders) "each order is carried out once")))
    (testing "a word from the pilot ends the wait, and is news once"
      (let [t (System/currentTimeMillis)
            _ (link/pilot-says! (:sub acct) "Is that all?")
            r (act acct link {:wait 5})]
        (is (< (- (System/currentTimeMillis) t) 2000))
        (is (= ["Is that all?"] (keep :pilot_says (:news r))))
        (is (empty? (keep :pilot_says (:news (act acct link {:wait 0})))))))
    (testing "looking sends a picture"
      (is (string? (:image (link/call {:account acct} "storm_look" {}))))
      (is (nil? (:image (link/call {:account acct} "storm_look" {:picture false})))))
    (testing "someone else's agent sees none of it"
      (is (false? (:page_open (:data (link/call {:account (account)} "storm_look" {}))))))))

(deftest an-echo-is-ordered-quietly
  (let [acct  (account)
        !game (atom (flown (storm/start (storm/fresh cfg 3)) 10.5))
        link  (page (:sub acct) !game "a")]
    (link)
    (let [r (act acct link {:echo true :wait 1})]
      (is (= [{:order "echo" :ok true}] (:done r)))
      (is (= (:echo-slots cfg) (:cells (:echo r))))
      (is (malli/validate storm-api/snapshot (storm/snapshot cfg @!game false)))
      (is (empty? (filter #(= "move" (:kind %)) (:log (link)))) "the pilot isn't told"))))

(deftest the-page-being-flown-gets-the-orders
  (let [acct (account)
        a    (page (:sub acct) (atom (storm/fresh cfg 1)) "a")
        b    (page (:sub acct) (atom (storm/start (storm/fresh cfg 1))) "b")]
    (a) (b)
    (let [r (future (link/call {:account acct} "storm_act" {:lure {:x 0.1 :y 0.1} :wait 0}))]
      (Thread/sleep 100)
      (is (empty? (:orders (a))))
      (is (= 1 (count (:orders (b)))))
      (b)
      (is (= [true] (map :ok (:done (:data @r))))))))

(deftest what-happened-is-told
  (let [s {:phase "playing" :paused false :time 10 :hull 80 :downed 0 :score 5 :won false
           :weather {:kind "mist" :from "n"}}
        told #(map second (link/happenings %1 %2))]
    (is (empty? (told s s)))
    (is (= ["a run begins"] (told {:phase "ready"} s) (told s (assoc s :time 0))))
    (is (= ["the ship is lost, score 5"] (told s (assoc s :phase "over"))))
    (is (= ["a hunter was destroyed" "the hull is below 30" "Squall from the east arrived"]
           (told s (assoc s :downed 1 :hull 20 :weather {:kind "squall" :from "e"}))))))

(deftest bad-arguments-are-refused
  (doseq [args [{:say (apply str (repeat 300 "a"))} {:hunters "all"} {:wait "long"} {:lure 3}]]
    (is (:error? (link/call {:account (account)} "storm_act" args)) (pr-str args))))

(deftest a-real-snapshot-fits-the-api
  (is (malli/validate storm-api/snapshot (storm/snapshot cfg (flown (storm/start (storm/fresh cfg 3)) 60) false))))

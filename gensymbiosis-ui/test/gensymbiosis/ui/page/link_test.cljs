(ns gensymbiosis.ui.page.link-test
  "The program reaching out, and code coming in."
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.ui.page.console :as console]
            [gensymbiosis.ui.page.engine :as engine]))

(def size {:width 800 :height 600 :dt 0.016})

(defn- with-link
  "Run `f` with a fake server link; returns what was sent, as [[k arg] ...]."
  [f]
  (let [sent (atom [])
        old  @engine/!link]
    (reset! engine/!link {:eval   #(swap! sent conj [:eval %])
                          :report #(swap! sent conj [:report %])
                          :share  #(swap! sent conj [:share %])
                          :reset  #(swap! sent conj [:reset])})
    (try (f) (finally (reset! engine/!link old)))
    @sent))

(deftest the-known-good-program-is-shared-with-the-server
  (is (= ["about" "palette" "controls" "setup" "portals" "life" "step" "draw" "tap"] (mapv :id cells/known-good))))

(deftest pushed-code-runs-in-the-program
  (engine/reset-page!)
  (testing "it sees the program's own names and the page helpers"
    (is (= {:value 90} (engine/eval-pushed! "(count (motes (page/db)))")))
    (engine/eval-pushed! "(page/set-setting! :hue 330)")
    (is (= 330 (get-in @engine/!ui [:settings :hue]))))
  (testing "a hook it defines goes live at once"
    (engine/eval-pushed! "(defn draw [db f] [{:shape :rect :x 0 :y 0 :w 1 :h 1 :color 0 :alpha 1}])")
    (is (= 1 (count (:shapes (engine/frame! size)))))
    (is (= "server" (get-in @engine/!ui [:owners :draw]))))
  (testing "and lasts until the program loads again"
    (engine/apply-cell! "about" (cells/cell (:cells @engine/!ui) "about"))
    (is (= 190 (count (:shapes (engine/frame! size)))))))

(deftest a-broken-push-is-only-an-error
  (engine/reset-page!)
  (engine/frame! size)
  (is (:error (engine/eval-pushed! "(+ 1")))
  (console/clear!)
  (engine/eval-pushed! "(defn draw [db f] (throw (ex-info \"possessed\" {})))")
  (engine/frame! size)
  (is (re-find #"possessed" (:text (peek @console/!log))) "the error goes to the console, not a cell")
  (is (= 190 (count (:shapes (engine/frame! size)))) "and the draw that worked comes back"))

(deftest the-program-reaches-the-server-through-the-link
  (engine/reset-page!)
  (let [sent (with-link
               (fn []
                 (engine/eval-pushed! "(page/send! '(+ 1 2))")
                 (engine/eval-pushed! "(page/report! {:motes 90})")
                 (engine/eval-pushed! "(page/set-cell! \"extra\" \"(def x 1)\")")
                 (engine/reset-page!)))]
    (is (= [:eval "(+ 1 2)"] (nth sent 0)) "forms go as text")
    (is (= [:report {:motes 90}] (nth sent 1)))
    (is (= :share (first (nth sent 2))))
    (is (= "(def x 1)" (cells/cell (second (nth sent 2)) "extra")) "a new cell is shared")
    (is (= [:reset] (nth sent 3)))))

(deftest sends-are-rate-limited
  (engine/reset-page!)
  (let [sent (with-link #(engine/eval-pushed! "(dotimes [_ 100] (page/send! \"1\"))"))]
    (is (<= (count sent) engine/max-sends-per-second))))

(deftest adopting-the-servers-program
  (engine/reset-page!)
  (let [p     (cells/set-cell cells/known-good "draw" "(defn draw [db f] [])")
        world @(:conn @engine/!run)]
    (engine/adopt! p)
    (is (= p (:cells @engine/!ui)))
    (is (identical? world @(:conn @engine/!run)) "the world carries on")
    (is (empty? (:shapes (engine/frame! size))) "with the new draw")))

(deftest timers-stop-on-reset
  (engine/reset-page!)
  (engine/every! :tick 1 (fn []))
  (is (contains? @engine/!timers :tick))
  (engine/reset-page!)
  (is (empty? @engine/!timers)))

(deftest the-console-counts-repeats
  (console/clear!)
  (console/add! :log "a")
  (console/add! :log "a")
  (console/add! :log "b")
  (is (= [["a" 2] ["b" nil]] (map (juxt :text :times) @console/!log))))

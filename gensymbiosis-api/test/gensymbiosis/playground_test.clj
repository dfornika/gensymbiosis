(ns gensymbiosis.playground-test
  (:require [clojure.core.async :as a]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.page :as page]
            [gensymbiosis.page.cells :as cells]
            [gensymbiosis.playground :as pg]
            [gensymbiosis.portals :as portals]))

(def ^:dynamic *sys* nil)

(use-fixtures :each
  (fn [t]
    (let [g (evolve/create {})
          p (page/create)
          sys {:genome g :habitat (habitat/start! (habitat/create g)) :page p
               :portals (doto (portals/create p) portals/reset-portals!)}]
      (pg/install! sys)
      (try (binding [*sys* sys] (t))
           (finally (pg/stop-all!) (habitat/stop! (:habitat sys)))))))

(defn- take!!
  "The next message on `ch`, skipping portal announcements (the fixture's
  own can arrive late)."
  [ch]
  (loop []
    (let [m (first (a/alts!! [ch (a/timeout 2000)]))]
      (if (= :portals (:kind m)) (recur) m))))

(deftest eval-is-real-eval
  (is (= {:value "3" :out ""} (pg/eval-string "(+ 1 2)")))
  (is (= {:value "6" :out "hi\n"} (pg/eval-string "(println \"hi\") (* 2 3)")))
  (testing "defs stay for the next form"
    (pg/eval-string "(def answer 42)")
    (is (= "42" (:value (pg/eval-string "answer")))))
  (is (str/includes? (:error (pg/eval-string "(/ 1 0)")) "ArithmeticException"))
  (is (:error (pg/eval-string "(+ 1")) "a read error")
  (is (= "nil" (:value (pg/eval-string ""))) "nothing to do"))

(deftest results-are-pretty-printed
  (testing "a big map comes back one entry to a line, as (help) does"
    (let [v (:value (pg/eval-string "(help)"))]
      (is (str/starts-with? v "{"))
      (is (< 20 (count (str/split-lines v))))
      (is (= (read-string v) (pg/help)) "and still reads back as the same data")))
  (is (= "{:a 1}" (:value (pg/eval-string "{:a 1}"))) "small things stay on one line"))

(deftest eval-gives-up-waiting
  (with-redefs [pg/timeout-ms 200]
    (is (str/starts-with? (:error (pg/eval-string "(Thread/sleep 2000)")) "gave up waiting"))))

(deftest helpers-reach-the-system
  (is (some #{'every!} (keys (pg/help))))
  (is (every? string? (vals (pg/help))) "every helper has a doc line")
  (pg/eval-string "(define! \"double\" \"(fn [x] (* 2 x))\")")
  (is (= ["double"] (pg/defs)))
  (is (= {:result 8} (evolve/invoke (:genome *sys*) "double" 4)))
  (pg/eval-string "(set-world! {:n 1})")
  (is (= {:n 1} (:world (habitat/await-snapshot (:habitat *sys*) #(= {:n 1} (:world %)) 2000))))
  (is (= "{:n 1}" (:value (pg/eval-string "(world)")))))

(deftest code-goes-to-the-pages
  (let [w (page/watch! (:page *sys*))]
    (pg/eval-string "(page-eval! '(page/set-setting! :hue 330))")
    (is (= {:kind :eval :code "(page/set-setting! :hue 330)"} (take!! w)))
    (pg/eval-string "(set-cell! \"draw\" \"(defn draw [db f] [])\")")
    (let [{:keys [kind program]} (take!! w)]
      (is (= :program kind))
      (is (= "(defn draw [db f] [])" (cells/cell (:cells program) "draw")))
      (is (= "server code" (:author program))))
    (page/unwatch! (:page *sys*) w)))

(deftest loops-run-until-stopped
  (pg/eval-string "(def n (atom 0)) (every! :count 50 #(swap! n inc))")
  (Thread/sleep 300)
  (is (= #{:count} (set (keys (pg/loops)))))
  (pg/stop! :count)
  (let [seen @@(ns-resolve 'gensymbiosis.playground 'n)]
    (is (< 1 seen))
    (Thread/sleep 200)
    (is (<= @@(ns-resolve 'gensymbiosis.playground 'n) (inc seen)) "it stopped"))
  (testing "a loop that throws keeps going and says so"
    (pg/every! :oops 50 #(throw (ex-info "nope" {})))
    (Thread/sleep 200)
    (is (= ":oops threw: nope" (:error (:oops (pg/loops)))))))

(deftest a-feedback-loop
  ;; Server code installs a reflex; a page reports; the reflex answers with
  ;; code for the pages.
  (let [w (page/watch! (:page *sys*))]
    (pg/eval-string "(on-report! (fn [{:keys [motes]}] (page-eval! (list 'page/set-setting! :count (inc motes)))))")
    (page/report! (:page *sys*) {:motes 90})
    (is (= {:kind :eval :code "(page/set-setting! :count 91)"} (take!! w)))
    (page/unwatch! (:page *sys*) w)))

(deftest reset-puts-everything-back
  (pg/set-cell! "draw" "(defn draw [db f] [])")
  (pg/every! :spin 1000 (fn []))
  (pg/on-report! identity)
  (let [w (page/watch! (:page *sys*))]
    (pg/reset-page!)
    (let [msgs (take-while some? (repeatedly #(first (a/alts!! [w (a/timeout 300)]))))]
      (is (= [:program :reset] (map :kind (take-last 2 msgs))) "every page is told")
      (is (= cells/known-good (-> msgs butlast last :program :cells))))
    (page/unwatch! (:page *sys*) w))
  (is (= cells/known-good (pg/program)))
  (is (empty? (pg/loops)))
  (is (nil? (:reflex @(:state (:page *sys*))))))

(deftest nudge-changes-one-number
  (dotimes [_ 50]
    (let [src "(hsl 235 0.35 0.06) \"C4\" 0xff8800 :x2 (+ 7 a1)"
          out (pg/nudge src)
          nums #(re-seq #"(?<![\w\-:*/.#])(\d+\.\d+|\d+)(?![\w.])" %)]
      (is (= 4 (count (nums src))))
      (is (str/includes? out "\"C4\" 0xff8800 :x2"))
      (is (= 3 (count (filter true? (map = (map first (nums src)) (map first (nums out))))))
          (str "exactly one number changed: " out)))))

(deftest portals-from-the-playground
  (is (= ["p1" "p2"] (mapv :id (pg/portal-list))))
  (is (contains? (pg/portal-kinds) "breed"))
  (let [{:keys [id]} (pg/add-portal! "split")]
    (pg/connect! "p1" id)
    (is (= id (:to (first (pg/portal-list)))))
    (pg/remove-portal! id))
  (pg/auto! false)
  (is (false? (portals/auto? (:portals *sys*))))
  (testing "reset puts the portals back and the server's play on"
    (pg/add-portal! "grow")
    (pg/reset-page!)
    (is (= ["p1" "p2"] (mapv :id (pg/portal-list))))
    (is (portals/auto? (:portals *sys*)))))

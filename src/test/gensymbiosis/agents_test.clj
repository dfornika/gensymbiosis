(ns gensymbiosis.agents-test
  "The server's own agents, with a scripted model in place of Bedrock."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.agents :as agents]
            [gensymbiosis.agents.bedrock :as bedrock]
            [gensymbiosis.agents.overseer :as overseer]
            [gensymbiosis.surveillance :as surveillance]
            [gensymbiosis.system :as system])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- test-system []
  (system/init {:http {:host "127.0.0.1" :port 0} :store {}
                :evolve {:enabled? false :guard? true :timeout-ms 1000}}))

(defn- scripted
  "A model that gives these answers in turn, and keeps every request it got."
  [answers]
  (let [left (atom answers) seen (atom [])]
    [(fn [req]
       (swap! seen conj req)
       (let [a (first @left)] (swap! left rest) (or a {:content [{:text "..."}] :stop-reason :end_turn :usage {}})))
     seen]))

(defn- use-tool [id name input] {:tool-use {:id id :name name :input input}})

(def ^:private noon
  "Midday in Vancouver, 18 December 2026."
  (.toEpochMilli (java.time.Instant/parse "2026-12-18T20:00:00Z")))

(defn- temp-dir [] (str (Files/createTempDirectory "agents" (make-array FileAttribute 0))))

(deftest when-an-agent-checks-in
  (let [on  (agents/clean-settings {:enabled? true})
        min 60000]
    (testing "nothing while it's off"
      (is (nil? (agents/due (assoc on :enabled? false) {} noon true))))
    (testing "the daily check-in first, once a day, after its hour"
      (is (= :daily (agents/due on {} noon false)))
      (is (not= :daily (agents/due on {:daily (agents/today noon)} noon false)))
      (is (nil? (agents/due (assoc-in on [:hourly :on?] false)
                            {:daily "2026-12-17" :broad noon :any noon}
                            (.toEpochMilli (java.time.Instant/parse "2026-12-18T12:00:00Z")) false))
          "4 am in Vancouver is before 7"))
    (testing "then hourly, whether anyone's playing or not"
      (is (= :hourly (agents/due on {:daily (agents/today noon) :broad (- noon (* 61 min))} noon false)))
      (is (nil? (agents/due on {:daily (agents/today noon) :broad (- noon (* 30 min)) :any (- noon (* 30 min))} noon false))))
    (testing "and quick ones only while someone is playing"
      (let [last {:daily (agents/today noon) :broad (- noon (* 30 min)) :any (- noon (* 16 min))}]
        (is (= :quick (agents/due on last noon true)))
        (is (nil? (agents/due on last noon false)))))))

(deftest settings-are-kept-sensible
  (let [s (agents/clean-settings {:enabled? "yes" :daily-cap 500 :hourly {:model "gpt-9" :turns 99 :every-min 1}})]
    (is (true? (:enabled? s)))
    (is (= 20.0 (:daily-cap s)))
    (is (= "haiku-5.5" (get-in s [:hourly :model])) "an unknown model falls back to the default")
    (is (= 20 (get-in s [:hourly :turns])))
    (is (= 5 (get-in s [:hourly :every-min])))))

(deftest a-check-in-costs-what-its-tokens-cost
  (is (< (Math/abs (- 0.66 (agents/cost "haiku-5.5" {:input 1000000 :output 1000000}))) 1e-9))
  (is (< (Math/abs (- 0.011 (agents/cost "haiku-5.5" {:cache-read 1000000}))) 1e-9)))

(deftest the-overseer-checks-in
  (let [sys  (test-system)
        clock (atom noon)
        [model seen] (scripted
                      [{:content [{:text "Let me look."} (use-tool "t1" "world_report" {:world "home"})
                                  (use-tool "t2" "decree" {:text "I am watching the station."})]
                        :stop-reason :tool_use :usage {:input 2000 :output 100 :cache-write 1500}}
                       {:content [(use-tool "t3" "notebook_write" {:text "Agenda: keep it lively.\nPosted my first decree."})]
                        :stop-reason :tool_use :usage {:input 500 :output 50 :cache-read 3000}}])
        ag   (agents/create {:on? true} {overseer/id overseer/spec} :converse model :now #(deref clock))]
    (try
      (agents/set-settings! ag "overseer" {:enabled? true})
      (let [entry (agents/check-in! ag sys "overseer" :daily)
            req   (first @seen)]
        (testing "it wakes with its prompt, its notebook and a briefing, on the daily model"
          (is (= "ca.anthropic.claude-sonnet-5-5" (:model req)))
          (is (str/includes? (:system req) "Overseer"))
          (is (str/includes? (get-in req [:messages 0 :content 0 :text]) "first check-in"))
          (is (str/includes? (get-in req [:messages 0 :content 0 :text]) "\"worlds\""))
          (is (= #{"world_report" "decree" "notebook_write"} (set (map :name (:tools req)))))
          (is (:cache? req)))
        (testing "its tools ran, and the results went back"
          (let [results (keep :tool-result (get-in (second @seen) [:messages 2 :content]))]
            (is (= ["t1" "t2"] (map :id results)))
            (is (= "home" (get-in (first results) [:content :id])))
            (is (not-any? :error? results))))
        (testing "the decree is on the Monitor"
          (is (some #(and (= :decree (:do %)) (= "I am watching the station." (:text %)))
                    (:log (surveillance/report (:environments sys))))))
        (testing "it wrote its notebook, and the check-in is logged and paid for"
          (is (str/starts-with? (agents/notebook ag "overseer") "Agenda: keep it lively."))
          (is (= 2 (:turns entry)))
          (is (:notebook? entry))
          (is (= ["world_report" "decree" "notebook_write"] (map :tool (:tools entry))))
          (let [usd (+ (agents/cost "sonnet-5.5" {:input 2000 :output 100 :cache-write 1500})
                       (agents/cost "sonnet-5.5" {:input 500 :output 50 :cache-read 3000}))]
            (is (< (Math/abs (- usd (:usd entry))) 1e-12))
            (is (< (Math/abs (- usd (agents/spent-today ag "overseer" noon))) 1e-12))))
        (testing "next time, it reads what it wrote"
          (let [[model2 seen2] (scripted [])
                ag2 (assoc ag :converse model2)]
            (agents/check-in! ag2 sys "overseer" :hourly)
            (is (= "ca.anthropic.claude-haiku-5-5" (:model (first @seen2))))
            (is (str/includes? (get-in (first @seen2) [:messages 0 :content 0 :text]) "Posted my first decree.")))))
      (finally (system/stop sys)))))

(deftest an-agent-stops-at-its-budget
  (let [sys (test-system)
        [model seen] (scripted (repeat {:content [(use-tool "x" "world_report" {:world "home"})]
                                        :stop-reason :tool_use :usage {:output 100000}}))
        ag  (agents/create {:on? true} {overseer/id overseer/spec} :converse model :now (constantly noon))]
    (try
      (agents/set-settings! ag "overseer" {:enabled? true :daily-cap 1.0})
      (let [entry (agents/check-in! ag sys "overseer" :daily)]
        (testing "a check-in stops once the day's money is gone"
          (is (= "today's budget is spent" (:stopped entry)))
          (is (= 1 (count @seen)) "$1.10 of output is past the cap after the first turn"))
        (testing "and no more start today"
          (is (= "today's budget is spent" (agents/check-in-now! ag sys "overseer")))
          (agents/tick! ag sys true)
          (is (not (agents/running? ag "overseer")))
          (is (= 1 (count @seen)))))
      (finally (system/stop sys)))))

(deftest a-model-that-fails-is-logged-not-thrown
  (let [sys (test-system)
        ag  (agents/create {:on? true} {overseer/id overseer/spec}
                           :converse (fn [_] (throw (ex-info "no access to that model" {}))) :now (constantly noon))]
    (try
      (is (= "the model call failed: no access to that model" (:stopped (agents/check-in! ag sys "overseer" :quick))))
      (is (= 1 (count (agents/check-ins ag "overseer"))))
      (finally (system/stop sys)))))

(deftest agents-off-means-no-calls
  (let [sys (test-system)
        ag  (agents/create {:on? false} {overseer/id overseer/spec} :converse (fn [_] (throw (ex-info "called" {}))))]
    (try
      (agents/set-settings! ag "overseer" {:enabled? true})
      (is (str/includes? (agents/check-in-now! ag sys "overseer") "agents are off"))
      (is (nil? (agents/tick! ag sys true)))
      (is (empty? (agents/check-ins ag "overseer")))
      (finally (system/stop sys)))))

(deftest settings-notebooks-and-prompts-are-kept-in-the-folder
  (let [dir (temp-dir)
        ag  (agents/create {:on? false :dir dir} {overseer/id overseer/spec})]
    (agents/set-settings! ag "overseer" {:enabled? true :hourly {:model "nova-lite"}})
    (is (str/includes? (agents/prompt ag "overseer") "You are the Overseer") "the default prompt, from resources")
    (is (not (agents/own-prompt? ag "overseer")))
    (agents/set-prompt! ag "overseer" "Be terse.")
    (is (= "Be terse." (slurp (io/file dir "prompts" "overseer.md"))))
    (let [again (agents/create {:on? false :dir dir} {overseer/id overseer/spec})]
      (is (true? (:enabled? (agents/settings again "overseer"))))
      (is (= "nova-lite" (get-in (agents/settings again "overseer") [:hourly :model])))
      (is (= "Be terse." (agents/prompt again "overseer")))
      (agents/set-prompt! again "overseer" nil)
      (is (not (agents/own-prompt? again "overseer")))
      (is (str/includes? (agents/prompt again "overseer") "You are the Overseer")))))

(deftest data-goes-to-and-from-bedrock-documents
  (let [x {:type "object" :n 3 :x 1.5 :ok true :none nil :list ["a" 2] :nested {:k "v"}}]
    (is (= x (bedrock/doc-> (bedrock/->doc x)))))
  (testing "a request in data makes an SDK request"
    (let [r (bedrock/request {:model "ca.amazon.nova-lite-v1:0" :system "hi" :max-tokens 100 :cache? true
                              :tools [{:name "t" :description "d" :input-schema {:type "object"}}]
                              :messages [{:role :user :content [{:text "go"}]}
                                         {:role :assistant :content [{:tool-use {:id "1" :name "t" :input {:a 1}}}]}
                                         {:role :user :content [{:tool-result {:id "1" :content {:b 2}}}
                                                                {:tool-result {:id "2" :content {:error "no"} :error? true}}]}]})]
      (is (= "ca.amazon.nova-lite-v1:0" (.modelId r)))
      (is (= 3 (count (.messages r))))
      (is (= 2 (count (.system r))) "the prompt and a cache point")
      (is (= 2 (count (.tools (.toolConfig r)))) "the tool and a cache point")
      (is (= 100 (.maxTokens (.inferenceConfig r)))))))

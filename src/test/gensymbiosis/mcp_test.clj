(ns gensymbiosis.mcp-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [gensymbiosis.environments :as environments]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.habitat :as habitat]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.rng :as rng]
            [gensymbiosis.mcp :as mcp]
            [gensymbiosis.store :as store]
            [gensymbiosis.world :as world]))

(use-fixtures :each (partial rng/with-seed 42))

(defn- ctx []
  (let [genome (evolve/create {:timeout-ms 500})
        w      (world/create)]
    {:genome genome
     :habitat (habitat/start! (habitat/create genome))
     :store (store/create {:initial {:greeting "Hello"}})
     :world w
     :environments (doto (environments/create w) (environments/define! environments/home environments/home-source))
     :equiv =
     :encode pr-str}))

(defn- rpc [ctx method params]
  (mcp/handle ctx {:jsonrpc "2.0" :id 1 :method method :params params}))

(defn- tool [ctx tool-name args]
  (:result (rpc ctx "tools/call" {:name tool-name :arguments args})))

(deftest lifecycle
  (let [c (ctx)]
    (testing "initialize answers with the client's protocol version when supported"
      (let [r (:result (rpc c "initialize" {:protocolVersion "2025-06-18" :capabilities {}
                                            :clientInfo {:name "test" :version "0"}}))]
        (is (= "2025-06-18" (:protocolVersion r)))
        (is (= {:tools {:listChanged false}} (:capabilities r)))
        (is (= "gensymbiosis" (-> r :serverInfo :name)))))
    (testing "and with its own newest version otherwise"
      (is (= (first mcp/supported-protocol-versions)
             (-> (rpc c "initialize" {:protocolVersion "1999-01-01"}) :result :protocolVersion))))
    (testing "notifications get no answer"
      (is (nil? (mcp/handle c {:jsonrpc "2.0" :method "notifications/initialized"}))))
    (testing "ping, unknown methods, malformed messages"
      (is (= {:jsonrpc "2.0" :id 1 :result {}} (rpc c "ping" nil)))
      (is (= -32601 (-> (rpc c "resources/list" {}) :error :code)))
      (is (= -32600 (-> (mcp/handle c {:id 3 :method "ping"}) :error :code)))
      (is (= -32600 (-> (mcp/handle c "nonsense") :error :code))))
    (testing "batches"
      (is (= [1 2] (map :id (mcp/handle-payload c [{:jsonrpc "2.0" :id 1 :method "ping"}
                                                   {:jsonrpc "2.0" :method "notifications/initialized"}
                                                   {:jsonrpc "2.0" :id 2 :method "ping"}]))))
      (is (nil? (mcp/handle-payload c [{:jsonrpc "2.0" :method "notifications/initialized"}]))))))

(deftest tools-list
  (is (= #{"list_definitions" "get_definition" "define" "call" "rollback" "log"
           "list_starters" "load_starter" "habitat" "habitat_event" "set_world" "eval"
           "census" "wait" "strains" "sample" "organism" "express" "disassemble" "search" "sandbox" "phylogeny" "release" "vaccinate" "cull" "life_params" "dreams" "dream" "forecast" "sweep" "tournament"
           "watch" "intervene" "set_watch" "define_controller"
           "environments" "environment" "define_environment" "link_environments" "remove_environment" "show_on_canvas"
           "cells_new" "cells_look" "cells_levers" "cells_undo" "cells_scent" "cells_add" "cells_transmute" "cells_run" "cells_rewind" "cells_say"
           "storm_look" "storm_act"}
         (set (map :name (-> (rpc (ctx) "tools/list" {}) :result :tools))))))

(deftest driving-the-genome
  (let [c (ctx)]
    (testing "define with passing examples"
      (let [r (tool c "define" {:name "greet"
                                :source "(fn [{:keys [body state]}] (str (:greeting state) \", \" (:who body)))"
                                :examples [{:input {:body {:who "Dan"} :state {:greeting "Hi"}} :output "Hi, Dan"}]})]
        (is (false? (:isError r)))
        (is (= {:name "greet" :version 1} (:structuredContent r)))
        (is (= "{:name \"greet\", :version 1}" (-> r :content first :text)))))

    (testing "call sees the real app state"
      (is (= {:result "Hello, Dan"} (:structuredContent (tool c "call" {:name "greet" :body {:who "Dan"}})))))

    (testing "query params arrive with keyword keys, like over HTTP"
      (tool c "define" {:name "q" :source "(fn [{:keys [query-params]}] (:x query-params))"})
      (is (= {:result "1"} (:structuredContent (tool c "call" {:name "q" :query_params {:x "1"}})))))

    (testing "failing examples are a tool error, and change nothing"
      (let [r (tool c "define" {:name "greet" :source "(fn [_] \"nope\")"
                                :examples [{:input {} :output "Hi, Dan"}]})]
        (is (true? (:isError r)))
        (is (= "1 of 1 examples failed" (-> r :structuredContent :error))))
      (is (= 1 (-> (tool c "get_definition" {:name "greet"}) :structuredContent :active))))

    (testing "guard failures and bad arguments are tool errors"
      (is (true? (:isError (tool c "define" {:name "evil" :source "(fn [_] (System/exit 1))"}))))
      (is (true? (:isError (tool c "define" {:name "Bad Name" :source "(fn [x] x)"}))))
      (is (true? (:isError (tool c "define" {:name "x" :source "(fn [x] x)" :examples [{:input 1}]}))))
      (is (true? (:isError (tool c "call" {:name "missing"})))))

    (testing "list, rollback, log"
      (tool c "define" {:name "greet" :source "(fn [_] \"v2\")"})
      (is (= {"greet" {:active 2 :versions 2} "q" {:active 1 :versions 1}}
             (-> (tool c "list_definitions" {}) :structuredContent :definitions)))
      (is (= {:name "greet" :version 1} (:structuredContent (tool c "rollback" {:name "greet"}))))
      (is (= [[:define "greet"] [:define "q"] [:define "greet"] [:rollback "greet"]]
             (map (juxt :event :name) (-> (tool c "log" {}) :structuredContent :events))))
      (is (every? #(= "mcp" (:author %)) (-> (tool c "log" {}) :structuredContent :events))))

    (testing "unknown tools are a protocol error"
      (is (= -32602 (-> (rpc c "tools/call" {:name "format_disk" :arguments {}}) :error :code))))))

(deftest habitat-tools
  (let [c (ctx)]
    (try
      (testing "starters are listed"
        (is (some #{"counter"} (map :name (:starters (:structuredContent (tool c "list_starters" {}))))))
        (is (:isError (tool c "load_starter" {:name "nope"}))))
      (testing "loading the counter, then poking it"
        (let [r (tool c "load_starter" {:name "counter"})]
          (is (false? (:isError r)) (pr-str r)))
        (habitat/await-snapshot (:habitat c) #(:view %) 2000)
        (let [r (tool c "habitat_event" {:event {:type "inc"}})]
          (is (false? (:isError r)))
          (is (= {:count 1} (-> r :structuredContent :world))))
        (is (= {:count 1} (-> (tool c "habitat" {}) :structuredContent :world))))
      (testing "set_world"
        (is (= {:count 41} (-> (tool c "set_world" {:world {:count 41}}) :structuredContent :world)))
        (is (= {:count 42} (-> (tool c "habitat_event" {:event {:type "inc"}}) :structuredContent :world))))
      (testing "missing arguments are tool errors"
        (is (:isError (tool c "habitat_event" {})))
        (is (:isError (tool c "set_world" {}))))
      (finally (habitat/stop! (:habitat c))))))

(deftest eval-tool
  (is (= {:value "3" :out ""} (:structuredContent (tool (ctx) "eval" {:code "(+ 1 2)"}))))
  (is (:isError (tool (ctx) "eval" {:code "(/ 1 0)"})))
  (is (:isError (tool (ctx) "eval" {}))))

(deftest watching-the-world-of-hosts-and-viruses
  (let [c (ctx)]
    (dotimes [_ 30] (world/tick! (:world c)))
    (testing "census, with its history as rows"
      (let [r (:structuredContent (tool c "census" {}))]
        (is (= 30 (get-in r [:census :tick])))
        (is (vector? (get-in r [:history :rows])))))
    (testing "sampling and reading genomes: hex bytes, proteins and a listing"
      (let [[o] (:organisms (:structuredContent (tool c "sample" {:kind "host" :n 1})))
            one (:structuredContent (tool c "organism" {:id (:id o)}))]
        (is (re-matches #"[0-9a-f]{2}( [0-9a-f]{2})*" (:genome o)))
        (is (string? (:proteins o)))
        (is (= (:id o) (:id one)))
        (is (re-find #"start" (:listing one)))))
    (testing "five futures"
      (let [r (:structuredContent (tool c "forecast" {:runs 3 :ticks 20}))]
        (is (= 3 (count (:futures r))))
        (is (<= 0 (get-in r [:end :low]) (get-in r [:end :mean]) (get-in r [:end :high]) 1))
        (is (= 30 (get-in r [:futures 0 0 0])) "each future starts where the world is")
        (is (= 30 (:tick (world/census (:world c)))) "and the world itself hasn't moved")))
    (testing "a sweep"
      (let [r (:structuredContent (tool c "sweep" {:param "contact" :values [0 0.3] :runs 2 :ticks 20}))]
        (is (= [0 0.3] (map :value (:points r))))
        (is (every? #(<= 0 (:mean %) 1) (:points r)))
        (is (contains? #{0 0.3} (:wildest r)))
        (is (= 30 (:tick (world/census (:world c)))) "and the world itself hasn't moved"))
      (is (:error (:structuredContent (tool c "sweep" {:param "tick-ms"})))))
    (testing "a tournament with entrants of your own"
      (let [v (first (vals (:viruses (world/state (:world c)))))
            r (:structuredContent (tool c "tournament" {:entrants {"mine" "[(coat 3) (gene (tag odd? :virion))]"
                                                                   "local" (:id v)}
                                                        :classics false :runs 1 :ticks 20}))]
        (is (= #{"mine" "local"} (set (map name (:names r)))))
        (is (= 1 (count (:games r))))
        (is (= 2 (count (:standings r))))
        (is (= (set (map name (:names r))) (set (map name (keys (:entrants r))))))
        (is (= 30 (:tick (world/census (:world c)))) "and the world itself hasn't moved"))
      (is (re-find #"at most 6" (:error (:structuredContent (tool c "tournament" {:entrants {"a" "[(coat 1) (gene (tag odd? :virion))]"
                                                                                            "b" "[(coat 2) (gene (tag odd? :virion))]"
                                                                                            "c" "[(coat 3) (gene (tag odd? :virion))]"}})))))
      (is (re-find #"already a classic" (:error (:structuredContent (tool c "tournament" {:entrants {"imp" "[(coat 1)]"}})))))
      (is (re-find #"at least two" (:error (:structuredContent (tool c "tournament" {:classics false}))))))
    (testing "expressing a genome by hand"
      (let [r (:structuredContent (tool c "express" {:genome "[(map inc) (tag (> 6) :divide)]" :inputs [5 6]}))]
        (is (= [6 7 :divide] (map #(if (string? %) (keyword (subs % 1)) %) (:out r))))
        (is (= ["(map inc)" "(tag (> 6) :divide)"] (:proteins r)))
        (is (string? (:bytes r))))
      (testing "as assembly, with a program run once"
        (let [r (:structuredContent (tool c "express" {:genome "[(gene (map inc)) (macro reproduce 18)]" :inputs [1]}))]
          (is (= [2] (:out r)))
          (is (= 1 (get-in r [:cpu :motors "divide"])) "20 energy is enough to divide at 18")))
      (testing "as hex"
        (is (= ["(map inc)"] (:proteins (:structuredContent (tool c "express" {:genome "04 20 0c"}))))))
      (testing "and nonsense refused"
        (is (true? (:isError (tool c "express" {:genome "[(map inc) (eval 1)]"}))))))
    (testing "disassembling an organism or a genome"
      ;; Viruses can die out by now; a robot does as well then.
      (let [[o] (or (seq (:organisms (:structuredContent (tool c "sample" {:kind "virus" :n 1}))))
                    (:organisms (:structuredContent (tool c "sample" {:kind "host" :n 1}))))
            r   (:structuredContent (tool c "disassemble" {:id (:id o)}))]
        (is (= (:genome o) (:bytes r)))
        (is (vector? (:genes r)))
        (is (some #(= "reproduce" (:name %)) (:macros r))))
      (let [r (:structuredContent (tool c "disassemble" {:genome "[(gene (receptor 3) (part :dish))]"}))]
        (is (= ["(receptor 3)" "(part :dish)"] (:proteins r)))
        (is (= "[start (receptor 3) (part :dish) stop]" (:assembly r))))
      (is (true? (:isError (tool c "disassemble" {:id "h999999"})))))
    (testing "the bench: search and sandbox"
      (let [[o] (:organisms (:structuredContent (tool c "sample" {:kind "host" :n 1})))
            r   (:structuredContent (tool c "search" {:id (:id o) :kind "host"}))]
        (is (pos? (:sampled r)))
        (is (every? #(and (:score %) (:alignment %) (<= 0 (:distance %) 1)) (:hits r)))
        (is (not-any? #(= (:id o) (:id %)) (:hits r)) "not itself"))
      (let [r (:structuredContent (tool c "sandbox" {:kind "host" :genome "[(gene (receptor 3) (part :dish))]" :ticks 40 :every 10}))]
        (is (= 4 (count (:rows r))))
        (is (= "host" (:kind r))))
      (is (true? (:isError (tool c "sandbox" {:genome "[(gene (part :dish))]"}))))
      (is (true? (:isError (tool c "search" {})))))
    (testing "dreams"
      (let [d (:structuredContent (tool c "dream" {}))
            r (:structuredContent (tool c "dreams" {}))]
        (is (contains? d :looked))
        (is (vector? (:words r)))
        (is (= (count (:log r)) 1) "one dream so far")
        (when (:learnt d)
          (is (= (:learnt d) (:name (first (:words r))))))))
    (testing "interventions"
      (is (true? (:isError (tool c "release" {:kind "host" :genome "[(eval 1)]"}))))
      (is (false? (:isError (tool c "release" {:kind "virus" :genome "[(tag odd? :virion)]"}))))
      (is (false? (:isError (tool c "release" {:kind "virus" :genome "[(gene (coat 3) (tag odd? :virion))]"}))))
      (is (false? (:isError (tool c "vaccinate" {:virus "[(tag odd? :virion)]" :share 0.5}))))
      (is (true? (:isError (tool c "life_params" {:changes {:nonsense 1}})))))
    (testing "waiting some ticks, with the rows in between"
      (let [r (:structuredContent (tool c "wait" {:ticks 5}))]
        (is (= 5 (- (get-in r [:to :tick]) (get-in r [:from :tick]))))
        (is (= 5 (count (get-in r [:history :rows]))))))
    (testing "strains, most common first, genomes as text"
      (let [r (:structuredContent (tool c "strains" {:n 3}))
            counts (map #(+ (:free %) (:infecting %)) (:strains r))]
        (is (<= (count (:strains r)) 3))
        (is (every? (comp string? :genome) (:strains r)))
        (is (= counts (sort > counts)))))
    (testing "the recently dead can still be looked up"
      (let [[o] (:organisms (:structuredContent (tool c "sample" {:kind "host" :n 1})))]
        (is (true? (-> (tool c "cull" {:id (:id o)}) :structuredContent :culled)))
        (let [d (:structuredContent (tool c "organism" {:id (:id o)}))]
          (is (false? (:alive d)))
          (is (= "culled" (:cause d))))))
    (testing "a tree of the viruses"
      (is (re-find #";$" (-> (tool c "phylogeny" {:kind "virus"}) :structuredContent :newick))))))

(deftest proteins-read-with-the-worlds-words
  ;; A word the world learnt (here put in by hand at byte 255) stands for a
  ;; whole gene. sample, organism, release and strains must read it as the
  ;; world's ribosomes do, as disassemble does, not as nothing.
  (let [c    (ctx)
        w    (:world c)
        word (vec (concat [4] (dna/assemble '[(receptor 9)]) [12]))]
    (world/set-params! w {:min-hosts 0 :spillover 100000})
    (swap! (:state w) assoc :macros (assoc (world/macros (world/state w))
                                           15 {:name 'dream1 :doc "a test word" :bytes word}))
    (let [h (:structuredContent (tool c "release" {:kind "host" :genome "ff"}))
          v (:structuredContent (tool c "release" {:kind "virus" :genome "[(gene (coat 9))]"}))]
      (testing "release"
        (is (re-find #"\(receptor 9\)" (:proteins h))))
      (testing "organism"
        (is (re-find #"\(receptor 9\)" (:proteins (:structuredContent (tool c "organism" {:id (:id h)}))))))
      (testing "sample"
        (let [os (:organisms (:structuredContent (tool c "sample" {:kind "host" :n 100})))]
          (is (re-find #"\(receptor 9\)" (:proteins (first (filter #(= (:id h) (:id %)) os))))))))
    (testing "strains"
      (world/release! w :virus (vec (concat (dna/assemble '[(gene (coat 9))]) [255])))
      (let [rows (:strains (:structuredContent (tool c "strains" {:n 100})))]
        (is (some #(and (re-find #"\(coat 9\)" (:proteins %)) (re-find #"\(receptor 9\)" (:proteins %))) rows))))))

(deftest environments-over-mcp
  (let [c (ctx)
        ok #(let [r (tool c %1 %2)] (is (false? (:isError r)) (pr-str [%1 r])) (:structuredContent r))]
    (testing "define one, see it, and its source"
      (let [r (ok "define_environment" {:id "reef" :source "(def about \"Warm\") (def params {:contact 0.2}) (defn food [t] (range 5 15))"})]
        (is (= "reef" (:id r)))
        (is (true? (:food r))))
      (is (= ["home" "reef"] (map :id (:environments (ok "environments" {})))))
      (is (re-find #"defn food" (:source (ok "environment" {:id "reef"}))))
      (is (true? (:isError (tool c "define_environment" {:id "reef" :source "(def params {:bogus 1})"})))))
    (testing "life tools take env"
      (is (= 0.2 (-> (ok "life_params" {:env "reef"}) :params :contact)))
      (is (= 0.05 (-> (ok "life_params" {}) :params :contact)) "home by default")
      (is (= 3 (- (get-in (ok "wait" {:env "reef" :ticks 3}) [:to :tick])
                  (get-in (ok "census" {:env "home"}) [:census :tick])))
          "only reef ticked")
      (is (true? (:isError (tool c "census" {:env "atlantis"})))))
    (testing "links and removal"
      (is (= [{:from "home" :to "reef" :rate 0.5 :moved 0}]
             (:links (ok "link_environments" {:from "home" :to "reef" :rate 0.5}))))
      (is (true? (:isError (tool c "link_environments" {:from "home" :to "atlantis" :rate 0.5}))))
      (is (true? (:isError (tool c "remove_environment" {:id "home"}))))
      (is (= {:canvas "reef"} (ok "show_on_canvas" {:env "reef"})))
      (is (= "reef" (:canvas (ok "environments" {}))))
      (is (true? (:isError (tool c "show_on_canvas" {:env "atlantis"}))))
      (is (true? (:removed (ok "remove_environment" {:id "reef"}))))
      (is (= "home" (:canvas (ok "environments" {}))) "removing it puts the canvas back on home"))))

(deftest surveillance-over-mcp
  (let [c (ctx)
        ok #(let [r (tool c %1 %2)] (is (false? (:isError r)) (pr-str [%1 r])) (:structuredContent r))]
    (ok "define_environment" {:id "reef" :source "(def params {:contact 0.2})"})
    (ok "link_environments" {:from "reef" :to "home" :rate 0.2})
    (is (= 3 (get-in (ok "set_watch" {:scheme {:delay 3 :max_per_round 5} :fog true :mode "rules"
                                      :knobs {:gate_at 0.5}})
                     [:scheme :delay])))
    (let [r (ok "watch" {})]
      (is (:fog r))
      (is (= :rules (get-in r [:controller :mode])))
      (is (= 0.5 (get-in r [:controller :knobs :gate-at]))))
    (is (= 3.0 (:cost (ok "intervene" {:do "close-gate" :from "reef" :to "home"}))))
    (is (true? (:isError (tool c "intervene" {:do "lockdown"}))))
    (is (true? (:isError (tool c "set_watch" {:mode "chaos"}))))
    (is (re-find #"defn control" (:source (ok "define_controller" {}))))
    (is (true? (:isError (tool c "define_controller" {:source "(oops"}))))))

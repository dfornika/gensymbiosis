(ns gensymbiosis.evolve.guard-test
  (:require [clojure.test :refer [deftest is testing]]
            [gensymbiosis.evolve :as evolve]
            [gensymbiosis.evolve.guard :as guard]))

(defn- problems [source]
  (let [ns (evolve/sandbox-ns)
        {:keys [form error]} (guard/read-one ns source)]
    (or (some-> error vector)
        (guard/check ns form))))

(defn- ok? [source]
  (testing source (is (= [] (problems source)))))

(defn- rejected? [source]
  (testing source (is (seq (problems source)))))

(deftest allows-plain-data-functions
  (run! ok?
   [   "(fn [x] x)"
   "(fn [{:keys [query-params]}] {:n (count query-params)})"
   "(fn [{:keys [body]}] (->> (:xs body) (map inc) (filter even?) vec))"
   "(fn [in] (str/upper-case (get-in in [:body :name] \"world\")))"
   "(fn fib [n] (if (< n 2) n (+ (fib (- n 1)) (fib (- n 2)))))"
   "#(assoc % :seen true)"]))

(deftest rejects-ways-out
  (testing "interop, eval, I/O, defs and vars"
    (run! rejected?
     [     "(fn [_] (System/exit 0))"
     "(fn [_] (.exec (Runtime/getRuntime) \"ls\"))"
     "(fn [_] (java.io.File. \"/etc/passwd\"))"
     "(fn [_] (eval '(+ 1 2)))"
     "(fn [_] (slurp \"/etc/passwd\"))"
     "(fn [_] (def x 1))"
     "(fn [_] #'clojure.core/eval)"
     "(fn [_] (resolve 'eval))"
     "(fn [_] (read-string \"#=(+ 1 2)\"))"
     "(fn [_] (future 1))"
     "(fn [_] (clojure.java.shell/sh \"ls\"))"])))

(deftest reader-rules
  (is (= ["source must contain exactly one form"] (problems "(fn [x] x) (fn [y] y)")))
  (is (= ["source is empty"] (problems "   ")))
  (is (re-find #"read error" (first (problems "#=(+ 1 2)"))))
  (is (re-find #"read error" (first (problems "(fn [x]")))))

(ns gensymbiosis.ui.forms-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.page.forms :as forms]))

(defn- text-of [s [from to]] (subs s from to))

(deftest top-level-forms
  (let [s "(def a 1)\n\n;; a comment (not a form\n(defn f [x]\n  (str \"a ) b\" x))\n'(1 2) #_(skip) @x"]
    (is (= ["(def a 1)" "(defn f [x]\n  (str \"a ) b\" x))" "'(1 2)" "#_(skip)" "@x"]
           (map #(subs s (:from %) (:to %)) (forms/top-level s))))
    (testing "the form around the cursor, even deep inside it"
      (is (= "(defn f [x]\n  (str \"a ) b\" x))"
             (text-of s (forms/top-level-at s (.indexOf s "str"))))))
    (testing "in the blank between forms, the one before"
      (is (= "(def a 1)" (text-of s (forms/top-level-at s 10)))))
    (testing "before any form, the first"
      (is (= "(x)" (text-of "  (x)" (forms/top-level-at "  (x)" 0)))))
    (is (nil? (forms/top-level-at "  ;; nothing\n" 3)))))

(deftest the-form-before-the-cursor
  (let [s "(a (b c) d)"]
    (is (= "(b c)" (text-of s (forms/before s 8))))
    (is (= "(b c)" (text-of s (forms/before s 9))) "a space after counts too")
    (is (= "d" (text-of s (forms/before s 10))))
    (is (= "(a (b c) d)" (text-of s (forms/before s 11))))
    (is (= "c" (text-of s (forms/before s 7)))))
  (testing "prefixes go with their form, outermost first"
    (let [s "(x 'foo #(inc %) ~@xs)"]
      (is (= "'foo" (text-of s (forms/before s 7))))
      (is (= "#(inc %)" (text-of s (forms/before s 16))))
      (is (= "~@xs" (text-of s (forms/before s 21))))))
  (testing "strings, chars and unfinished forms"
    (is (= "\"a (b\"" (text-of "\"a (b\"" (forms/before "\"a (b\"" 6))))
    (is (= "\\(" (text-of "[\\( 1]" (forms/before "[\\( 1]" 3))))
    (is (= "(b 1)" (text-of "(a (b 1)" (forms/before "(a (b 1)" 8)))))
  (is (nil? (forms/before "(a)" 0))))

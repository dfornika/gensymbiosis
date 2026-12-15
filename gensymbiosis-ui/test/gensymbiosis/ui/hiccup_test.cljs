(ns gensymbiosis.ui.hiccup-test
  (:require [cljs.test :refer [deftest is testing]]
            [gensymbiosis.ui.hiccup :as hiccup]))

(defn- kids [^js el]
  (let [c (.. el -props -children)]
    (cond (nil? c) [] (array? c) (vec c) :else [c])))

(deftest renders-json-hiccup
  (let [sent (atom [])
        ^js el (hiccup/element ["div" {"style" {"font-size" "4rem"}}
                            ["button" {"on-click" {"type" "inc"}} "+"]
                            [["span" "a"] ["span" "b"]]
                            7]
                           #(swap! sent conj %))]
    (is (= "div" (.-type el)))
    (is (= "4rem" (.. el -props -style -fontSize)) "style keys are camel-cased")
    (let [[^js button a b seven] (kids el)]
      (testing "runs of children from `for` are spliced in"
        (is (= ["button" "span" "span"] (map #(.-type ^js %) [button a b])))
        (is (= "7" seven)))
      (testing "on-click sends its data back"
        ((.. button -props -onClick) #js {:stopPropagation (fn [])})
        (is (= [{"type" "inc"}] @sent))))))

(deftest blocks-what-could-escape
  (let [^js el (hiccup/element ["div" {"href" "javascript:alert(1)"
                                    "on-mouse-over" "x"
                                    "dangerouslySetInnerHTML" {"__html" "<b>"}
                                    "style" {"background" "url(http://example.com/x.png)" "color" "red"}}
                            ["script" "alert(1)"]]
                           identity)]
    (is (nil? (.. el -props -href)))
    (is (nil? (.. el -props -onMouseOver)))
    (is (nil? (.. el -props -dangerouslySetInnerHTML)))
    (is (nil? (.. el -props -style -background)))
    (is (= "red" (.. el -props -style -color)))
    (testing "an unknown tag is just text"
      (is (= ["script" "alert(1)"] (kids el))))))

(deftest inputs-report-their-value
  (let [sent (atom nil)
        ^js el (hiccup/element ["input" {"value" "hi" "on-change" {"type" "typed"}}] #(reset! sent %))]
    (is (= "hi" (.. el -props -defaultValue)))
    ((.. el -props -onChange) #js {:target #js {:type "text" :value "hello"}})
    (is (= {"type" "typed" "value" "hello"} @sent))))

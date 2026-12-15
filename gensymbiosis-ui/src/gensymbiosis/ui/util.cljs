(ns gensymbiosis.ui.util
  "Small pure helpers for the UI, kept apart so they can be tested in Node.")

(defn pretty [x]
  (js/JSON.stringify (clj->js x) nil 2))

(defn parse-json
  "{:value v} or {:error msg}. Blank text is {:value nil}."
  [s]
  (if (or (nil? s) (re-matches #"\s*" s))
    {:value nil}
    (try
      {:value (js->clj (js/JSON.parse s))}
      (catch :default e
        {:error (.-message e)}))))

(defn on-text
  "An on-change handler that passes the input's text to `set-value`.
  (Don't name that parameter `set!`: `set!` is a special form, so
  `(set! x)` would assign to `x` instead of calling the function.)"
  [set-value]
  (fn [e] (set-value (.. e -target -value))))

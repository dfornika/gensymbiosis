(ns gensymbiosis.ui.util
  "Small pure helpers for the UI, kept apart so they can be tested in Node.")

(defn on-text
  "An on-change handler that passes the input's text to `set-value`.
  (Don't name that parameter `set!`: `set!` is a special form, so
  `(set! x)` would assign to `x` instead of calling the function.)"
  [set-value]
  (fn [e] (set-value (.. e -target -value))))

(ns gensymbiosis.ui.page.hooks
  "React hooks the page's panels share."
  (:require [uix.core :as uix]))

(defn use-atom
  "The value of atom `a`, re-rendering when it changes."
  [a]
  (let [[v set-v!] (uix/use-state @a)]
    (uix/use-effect
     (fn []
       (let [k (gensym "use-atom")]
         (add-watch a k (fn [_ _ _ new] (set-v! new)))
         (set-v! @a)
         #(remove-watch a k)))
     [a])
    v))

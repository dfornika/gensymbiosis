(ns gensymbiosis.ui.page.console
  "What went back and forth between this page and the server, newest last.
  Entries are {:id n :kind k :text \"...\"}, where kind is one of
    :sent      code this page sent the server to evaluate
    :value     what the server's evaluation returned (or :error)
    :out       what it printed
    :pushed    code the server sent this page to evaluate
    :log       page/log! here, or page-log! on the server
    :error     something that went wrong
    :note      the connection's comings and goings")

(def max-entries 300)

(defonce !log (atom []))
(defonce ^:private !n (atom 0))

(defn add!
  "Add an entry. The same entry twice in a row just counts up (:times), so
  a loop doesn't scroll everything else away."
  [kind text]
  (let [text (str text)]
    (swap! !log (fn [l]
                  (let [{last-kind :kind last-text :text} (peek l)]
                    (if (and (= kind last-kind) (= text last-text))
                      (update-in l [(dec (count l)) :times] (fnil inc 1))
                      (let [l (conj l {:id (swap! !n inc) :kind kind :text text})]
                        (if (> (count l) max-entries) (subvec l (- (count l) max-entries)) l))))))
    nil))

(defn clear! [] (reset! !log []))

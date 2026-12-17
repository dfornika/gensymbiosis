(ns gensymbiosis.page
  "The canvas page, as the server sees it: the program every browser runs,
  and the code going back and forth.

  The server keeps one shared program (cells of Clojure source; see
  gensymbiosis.page.cells). Browsers that have the token can change it, and
  every change goes out to every open page. Server code can also push forms
  for the pages to evaluate (`push!`), and pages can send data back
  (`report!`), which a reflex function on the server may answer. That is
  enough for code to go round in loops.

  Messages to browsers go out on a mult:
    {:kind :program :program {...}}  the shared program changed
    {:kind :eval :code \"...\"}       evaluate this in your program
    {:kind :log :text \"...\"}        show this in the console
    {:kind :reset}                   go back to the known-good program
    {:kind :census ...}              how the world of hosts and viruses is doing"
  (:require [clojure.core.async :as a]
            [clojure.tools.logging :as log]
            [gensymbiosis.page.cells :as cells])
  (:import [java.time Instant]))

(def max-reports 50)

(def max-pushes-per-second
  "Pushes beyond this are dropped, so a runaway loop can't flood browsers."
  60)

(defn create []
  (let [out (a/chan (a/dropping-buffer 1024))]
    {:state   (atom {:program {:epoch   (str (random-uuid))
                               :version 0
                               :cells   cells/known-good
                               :author  "known good"
                               :at      (str (Instant/now))}
                     :reports []
                     :reflex  nil})
     :rate    (atom {:second 0 :n 0 :dropped 0})
     :watchers (atom 0)
     :out     out
     :mult    (a/mult out)}))

(defn program
  "The shared program: {:epoch :version :cells :author :at}. The epoch
  changes every time the server starts, so a page can tell a new server's
  version 3 from an old one's."
  [page]
  (:program @(:state page)))

(defn emit! [{:keys [out]} msg]
  (a/put! out msg))

(defn set-program!
  "Make `cells` the shared program. Returns the new program, or
  {:error ...} if `cells` isn't one."
  [page cells author]
  (if-let [why (cells/problem cells)]
    {:error why}
    (let [p (-> (swap! (:state page) update :program
                       (fn [p] (assoc p :version (inc (:version p)) :cells cells
                                      :author author :at (str (Instant/now)))))
                :program)]
      (emit! page {:kind :program :program p})
      p)))

(defn restore-program!
  "Put back a program saved earlier (on start, from the journal). No
  checks beyond the shape, and nothing goes out: no one is connected yet."
  [page {:keys [cells author at]}]
  (when-not (cells/problem cells)
    (swap! (:state page) update :program assoc :cells cells :author author :at at)))

(defn- allow-push? [{:keys [rate]}]
  (let [now (quot (System/currentTimeMillis) 1000)
        r   (swap! rate (fn [{:keys [second n] :as r}]
                          (if (= second now)
                            (assoc r :n (inc n))
                            (assoc r :second now :n 1))))]
    (or (<= (:n r) max-pushes-per-second)
        (do (swap! rate update :dropped inc) false))))

(defn push!
  "Send `code` (a string of forms, or a form, which is printed) to every
  open page to evaluate in its program. Returns true, or false if it was
  dropped for going over max-pushes-per-second."
  [page code]
  (let [code (if (string? code) code (pr-str code))]
    (if (allow-push? page)
      (do (emit! page {:kind :eval :code code}) true)
      false)))

(defn log!
  "Show `text` in every open page's console."
  [page text]
  (emit! page {:kind :log :text (str text)}))

(defn reset-pages!
  "Tell every open page to go back to the known-good program and a fresh
  world, stopping its timers."
  [page]
  (emit! page {:kind :reset}))

(defn reports
  "The last few reports from pages, oldest first: [{:at :data}]."
  [page]
  (:reports @(:state page)))

(defn set-reflex!
  "Call `f` with the data of every report from now on (nil to stop). It runs
  on its own thread, so a slow reflex doesn't hold up the socket."
  [page f]
  (swap! (:state page) assoc :reflex f)
  nil)

(defn report!
  "A page sent `data`. Keep it, and hand it to the reflex if there is one."
  [page data]
  (let [s (swap! (:state page) update :reports
                 (fn [rs] (vec (take-last max-reports (conj rs {:at (str (Instant/now)) :data data})))))]
    (when (:reflex s)
      (future
        ;; Looked up again here, so a reset in between stops it.
        (when-let [f (:reflex @(:state page))]
          (try (f data)
               (catch Throwable t
                 (log/debug t "page reflex threw")
                 (log! page (str "reflex threw: " (or (ex-message t) (class t)))))))))
    nil))

(defn watch!
  "A channel of every message for browsers. Close it with unwatch!."
  [{:keys [mult watchers]}]
  (let [ch (a/chan (a/dropping-buffer 256))]
    (a/tap mult ch)
    (swap! watchers inc)
    ch))

(defn unwatch! [{:keys [mult watchers]} ch]
  (a/untap mult ch)
  (a/close! ch)
  (swap! watchers #(max 0 (dec %))))

(defn watched?
  "Is anyone (an open page, say) watching?"
  [{:keys [watchers]}]
  (pos? @watchers))

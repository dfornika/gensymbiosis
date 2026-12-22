(ns gensymbiosis.ui.storm-log
  "The Storm page's link to an agent steering the storm
  (gensymbiosis.cells.storm-link), and the log beside the field where it
  says what it's thinking and the pilot can write back."
  (:require [clojure.string :as str]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.util :refer [on-text]]
            [uix.core :as uix :refer [defui $]]))

(def max-say 280)

;; how long to wait between one word with the server and the next, in ms:
;; with an agent about, without one, and after a failure
(def pace {:agent 200 :alone 2000 :failed 3000})

(defonce !link
  ;; the log and whether an agent is about, as the server last said; :seen
  ;; is the number of the last line it has
  (atom {:log [] :agent false :seen 0 :lost? false}))

(defonce ^:private page-id (str (random-uuid)))

(defn carry-out
  "Do each of `orders` with `order!` (which returns why not, or nil), and
  say how they went, for the server."
  [orders order!]
  (mapv (fn [{:keys [seq order]}]
          (let [error (order! order)] (cond-> {:seq seq} error (assoc :error error))))
        orders))

(defn heard
  "The link after the server's answer."
  [link {:keys [log agent seq]}]
  (cond-> (assoc link :agent (boolean agent) :seen seq :lost? false)
    log (assoc :log log)))

(defn use-link
  "While the page is open, keep telling the server how the game stands
  (`snap`, a fn) and carry out the orders it passes on with `order!`. One
  word at a time: the next waits for the last one's answer."
  [snap order!]
  (uix/use-effect
   (fn []
     (let [stop? (atom false)
           later (fn [f ms] (when-not @stop? (js/setTimeout f ms)))]
       (letfn [(talk [done]
                 (when-not @stop?
                   (-> (api/request "POST" "/api/storm/link"
                                    {:body {:page page-id :seen (:seen @!link) :done done :snap (snap)}})
                       (.then (fn [{:keys [status body]}]
                                (when (not= 200 status) (throw (js/Error. (str "status " status))))
                                (when-not @stop?
                                  (swap! !link heard body)
                                  (let [done (carry-out (:orders body) order!)]
                                    ;; how orders went is worth saying at once
                                    (later #(talk done) (cond (seq done) 0 (:agent body) (:agent pace) :else (:alone pace)))))))
                       (.catch (fn [_]
                                 (swap! !link assoc :lost? true :agent false)
                                 ;; what was done is said again, or the agent
                                 ;; never hears of it
                                 (later #(talk done) (:failed pace)))))))]
         (talk []))
       #(reset! stop? true)))
   ;; both only read atoms, so the first ones do for good
   ^:lint/disable []))

(defn focus!
  "Go to the log's box to type, if there is one to see."
  []
  (when-let [^js box (js/document.querySelector ".storm-log input")]
    (.focus box)
    true))

(defui panel
  "The log, and a box to write in."
  [{:keys [flying?]}]
  (let [{:keys [log agent lost?]} @!link
        [text set-text!] (uix/use-state "")
        [error set-error!] (uix/use-state nil)
        ref  (uix/use-ref nil)
        newest (:seq (peek log))
        send! (fn [^js e]
                (.preventDefault e)
                ;; the keys go back to the ship
                (some-> js/document.activeElement .blur)
                (when-not (str/blank? text)
                  (-> (api/request "POST" "/api/storm/say" {:body {:text (str/trim text)}})
                      (.then (fn [{:keys [status]}]
                               (if (= 200 status)
                                 (do (set-text! "") (set-error! nil))
                                 (set-error! "That didn't get through."))))
                      (.catch (fn [_] (set-error! "That didn't get through."))))))]
    (uix/use-effect
     (fn [] (when-let [^js el @ref] (set! (.-scrollTop el) (.-scrollHeight el))) js/undefined)
     [newest])
    ($ :aside {:class (str "storm-log" (when flying? " flying")) :aria-label "The storm's log" :data-testid "storm-log"}
       ($ :div {:class (str "storm-log-who" (when agent " here")) :role "status"}
          (cond lost? "Can't reach the server"
                agent "● An agent is steering the storm"
                :else "The storm is running by itself"))
       ($ :ol {:ref ref :aria-live "polite"}
          (when (empty? log)
            ($ :li {:class "move"} (str "An AI agent connected to this server with the gensymbiosis tools can steer the storm "
                                        "against you (it starts with storm_look). What it's thinking shows up here.")))
          (for [{:keys [seq kind text]} log]
            (case kind
              "move" ($ :li {:key seq :class "move"} (str "The storm " text))
              ($ :li {:key seq :class kind} ($ :b (if (= "pilot" kind) "You" "Storm")) (str " " text)))))
       ($ :form {:on-submit send!}
          ($ :input {:value text :max-length max-say :placeholder "Say something (T)" :aria-label "Message to the storm"
                     :data-testid "storm-say" :auto-complete "off" :on-change (on-text set-text!)
                     :on-key-down (fn [^js e] (when (= "Escape" (.-key e)) (.blur (.-currentTarget e))))})
          ($ :button {:type "submit"} "Send"))
       (when error ($ :span {:class "bad" :role "alert"} error)))))

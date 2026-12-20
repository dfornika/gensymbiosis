(ns gensymbiosis.ui.cells-watch
  "Watch: the Cells tab's view of the dishes agents play on the server
  (gensymbiosis.cells.tools, over gensymbiosis.http.cells-api). Pick a
  dish and see its cells move as the agent runs it, with its goal and the
  log of the agent's moves and words. Watching slows the agent's runs to
  real time, so the cells move here as they would on your own bench."
  (:require [gensymbiosis.cells.config :as config]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.cells :as cells]
            [uix.core :as uix :refer [defui $]]))

(def poll-ms "Pause between looks at the dish being watched." 120)

(def list-ms "Pause between looks at the list of dishes." 3000)

(defn- f64s [xs] (js/Float64Array.from (clj->js (or xs []))))

(defn view->world
  "A dish's view as a world the renderer (cells/draw-world!) can draw."
  [{:keys [n xs ys types food]}]
  {:n     (js/Int32Array.of (or n 0))
   :xs    (f64s xs)
   :ys    (f64s ys)
   :types (js/Int32Array.from (clj->js (or types [])))
   :food  {:xs (f64s (:xs food)) :ys (f64s (:ys food))
           :stock (f64s (:stock food)) :rad (f64s (:rad food))}})

(defn- use-dishes
  "The dishes being played, re-read every few seconds."
  []
  (let [[ds set-ds!] (uix/use-state nil)]
    (uix/use-effect
     (fn []
       (let [stop? (atom false)
             look  (fn look []
                     (-> (api/request "GET" "/api/cells/dishes")
                         (.then (fn [{:keys [status body]}]
                                  (when (and (not @stop?) (= 200 status)) (set-ds! (:dishes body)))))
                         (.catch (fn [_]))
                         (.finally (fn [] (when-not @stop? (js/setTimeout look list-ms))))))]
         (look)
         #(reset! stop? true)))
     [])
    ds))

(defn- use-dish
  "Dish `id` as it is now, looked at again as soon as each look comes
  back (plus a breath). Puts the latest world in `!world` for the canvas."
  [id !world]
  (let [[v set-v!] (uix/use-state nil)]
    (uix/use-effect
     (fn []
       (set-v! nil)
       (reset! !world nil)
       (when id
         (let [stop? (atom false)
               look  (fn look []
                       (-> (api/request "GET" (str "/api/cells/dishes/" id))
                           (.then (fn [{:keys [status body]}]
                                    (when (and (not @stop?) (= 200 status))
                                      (reset! !world {:world (view->world body)
                                                      :scents (:scents body)
                                                      :pulse (:patch_age body)})
                                      (set-v! body))))
                           (.catch (fn [_]))
                           (.finally (fn [] (when-not @stop? (js/setTimeout look poll-ms))))))]
           (look)
           #(reset! stop? true))))
     [!world id])
    v))

(defn- dot [t] ($ :span {:class "cells-dot" :style {:background (nth config/colors t)}}))

(defn- log-line [k player {:keys [kind text time]}]
  ($ :li {:key k :class (str "watch-log-" kind)}
     ($ :span {:class "watch-log-time"} (.toFixed (js/Number (or time 0)) 1) "s")
     (case kind
       "say"   ($ :<> ($ :b player ": ") "“" text "”")
       "event" ($ :b "★ " text)
       ($ :<> ($ :span {:class "muted"} player " ") text))))

(defui watch-view []
  (let [dishes        (use-dishes)
        [picked set-picked!] (uix/use-state nil)
        id            (or picked (:id (first dishes)))
        !world        (uix/use-ref nil)
        v             (use-dish id !world)
        cfg           config/bench
        running?      (and v (< (:active_seconds_ago v) 3))]
    ($ :main {:class "watch-view" :data-testid "cells-watch"}
       (if (empty? dishes)
         ($ :div {:class "watch-empty"}
            ($ :p (if (nil? dishes) "Looking for dishes…" "No agent is playing a dish right now."))
            ($ :p {:class "muted"}
               "An AI agent connected to this server with the gensymbiosis tools can play the cells bench "
               "(it starts with cells_look). Its dish shows up here, and you can watch it steer."))
         ($ :<>
            ($ :div {:class "watch-dishes" :role "tablist"}
               (for [{d :id :keys [player goals_done time]} dishes]
                 ($ :button {:key d :role "tab" :aria-selected (= d id)
                             :class (str "cells-mode" (when (= d id) " selected"))
                             :on-click #(set-picked! d)}
                    player "’s dish · " goals_done "/5 · " (js/Math.round time) "s")))
            ($ :div {:class "watch-body"}
               ($ :div {:class "watch-dish"}
                  ($ cells/dish-canvas
                     {:on-frame (fn [canvas]
                                  (when-let [{:keys [world scents pulse]} @!world]
                                    (cells/draw-world! canvas world cfg {:scents scents :pulse pulse})))})
                  (when v
                    ($ :div {:class "watch-badge"}
                       ($ :span {:class (str "watch-live" (when running? " on"))} (if running? "● running" "paused"))
                       (when (pos? (:watchers v)) ($ :span " · " (:watchers v) " watching")))))
               (when v
                 ($ :aside {:class "watch-side"}
                    ($ :h3 (:player v) "’s cells")
                    (if-let [g (:goal v)]
                      ($ :div {:class "watch-goal"}
                         ($ :div ($ :b (:name g)) " — " (:short g))
                         ($ :div {:class "watch-held"}
                            ($ :span {:style {:width (str (* 100 (min 1 (/ (:held g) (max 0.1 (:hold g))))) "%")}})))
                      ($ :div {:class "watch-goal"} ($ :b "Every goal is done.")))
                    ($ :p {:class "watch-stats"}
                       "Goals " (:goals_done v) "/5 · ⚡" (js/Math.floor (or (:energy v) 0))
                       " · " (.toFixed (js/Number (:time v)) 1) " s"
                       (when (= "lost" (:mode v)) " · a cell type died out"))
                    (when-let [pt (:per_type v)]
                      ($ :p {:class "watch-stats"}
                         (for [[t k] (map-indexed vector pt)]
                           ($ :span {:key t :class "watch-count"} (dot t) " " k))))
                    ($ :ol {:class "watch-log" :reversed true}
                       (for [[i e] (map-indexed vector (reverse (:log v)))]
                         (log-line (str (:at e) "-" i) (:player v) e)))))))))))

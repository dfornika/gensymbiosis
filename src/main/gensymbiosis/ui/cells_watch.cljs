(ns gensymbiosis.ui.cells-watch
  "Watch: the Cells tab's view of the dishes agents play on the server
  (gensymbiosis.cells.tools, over gensymbiosis.http.cells-api). Pick a
  dish and see its cells move as the agent runs it, with its goal and the
  log of the agent's moves and words.

  The server keeps the dish's recent frames; this page fetches the ones it
  hasn't seen and plays them back a little behind, at a steady pace,
  blending between frames so the cells glide at the screen's rate. If the
  server runs the dish slower than a clock, playback slows to match rather
  than stuttering. Each move shows on the dish, as a caption (and a ring
  where it was made) at the moment of dish time it was made."
  (:require [gensymbiosis.cells.config :as config]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.cells :as cells]
            [uix.core :as uix :refer [defui $]]))

(def poll-ms "Pause between looks at the dish being watched." 150)

(def list-ms "Pause between looks at the list of dishes." 3000)

(def lag "Seconds of dish time playback keeps behind the newest frame." 0.5)

(def scale "Frame positions are whole numbers out of this." 10000.0)

(def caption-ms "How long a caption shows, by kind of log line."
  {"say" 7000 "event" 5000 "move" 3500 "run" 1800})

(def ring-ms "How long the ring where a move was made shows." 1600)

(def stagger-ms "Least time between two captions appearing, so a burst of moves can be read." 700)

(def max-captions "Captions on show at once." 3)

(defn- f64s [xs] (js/Float64Array.from (clj->js (or xs []))))

(defn- unpack [xs] (js/Float64Array.from (clj->js (or xs [])) #(/ % scale)))

(defn frame->js
  "A frame from the server, with its arrays as typed arrays."
  [{:keys [t n xs ys types food scents patch_age]}]
  #js {:t t :n (or n 0) :xs (unpack xs) :ys (unpack ys)
       :types (js/Int32Array.from (clj->js (or types [])))
       :food {:xs (unpack (:xs food)) :ys (unpack (:ys food))
              :stock (f64s (:stock food)) :rad (f64s (:rad food))}
       :scents scents :patch patch_age})

(defn blend
  "The world between frames `a` and `b`, `u` (0..1) of the way from a to
  b: a cell that kept its slot and moved only a little glides; one that
  didn't (born, died, or swapped in for a dead one) jumps at halfway."
  [^js a ^js b u]
  (let [near? (fn [d] (< (js/Math.abs d) 0.03))
        pick  (if (< u 0.5) a b)
        n     (.-n pick)
        m     (min (.-n a) (.-n b))
        xs    (js/Float64Array. n)
        ys    (js/Float64Array. n)
        ts    (js/Int32Array. n)
        ax (.-xs a) ay (.-ys a) at (.-types a)
        bx (.-xs b) by (.-ys b) bt (.-types b)
        px (.-xs pick) py (.-ys pick) pt (.-types pick)]
    (dotimes [i n]
      (if (and (< i m) (== (aget at i) (aget bt i))
               (near? (- (aget bx i) (aget ax i))) (near? (- (aget by i) (aget ay i))))
        (do (aset xs i (+ (aget ax i) (* u (- (aget bx i) (aget ax i)))))
            (aset ys i (+ (aget ay i) (* u (- (aget by i) (aget ay i)))))
            (aset ts i (aget at i)))
        (do (aset xs i (aget px i)) (aset ys i (aget py i)) (aset ts i (aget pt i)))))
    {:n (js/Int32Array.of n) :xs xs :ys ys :types ts :food (.-food pick)}))

(defn- fresh-player
  "Playback state: frames waiting (oldest first), the dish time being
  shown, log lines seen and waiting, and what is on show."
  []
  #js {:frames #js [] :pt nil :wall nil :seen #{} :waiting [] :shown [] :fresh true :capsKey nil})

(defn- take-frames!
  "Add the frames of a look to the player. A frame from before the last
  one (a rewind, or a new dish) starts playback afresh from it."
  [^js p frames]
  (doseq [f frames]
    (let [^js f  (frame->js f)
          ^js fs (.-frames p)
          last-t (when (pos? (.-length fs)) (.-t (aget fs (dec (.-length fs)))))]
      (when (and last-t (< (.-t f) (- last-t 1e-6)))
        (set! (.-frames p) #js [])
        (set! (.-pt p) nil))
      (.push (.-frames p) f)
      (when (nil? (.-pt p)) (set! (.-pt p) (.-t f))))))

(defn- line-key [{:keys [at kind text]}] (str at "|" kind "|" text))

(defn- take-log!
  "Queue the log lines not seen before, to show when playback reaches
  their moment; on the first look, the old ones are just marked seen."
  [^js p log]
  (let [new (remove #((.-seen p) (line-key %)) log)]
    (set! (.-seen p) (into (.-seen p) (map line-key) new))
    (if (.-fresh p)
      (set! (.-fresh p) false)
      (set! (.-waiting p) (into (.-waiting p) new)))))

(defn- type-colour [text]
  (when-let [[_ n] (re-find #"type (\d)" (or text ""))]
    (nth config/colors (dec (js/parseInt n)) nil)))

(defn- advance!
  "Move playback on by the wall time since the last frame drawn, steadily:
  it runs at the dish's own pace while about `lag` of frames are waiting,
  slower when fewer are, and catches up if many are. -> the world to draw
  and its extras, or nil."
  [^js p now]
  (let [^js fs (.-frames p)
        dt     (if-let [w (.-wall p)] (min 0.1 (/ (- now w) 1000)) 0)]
    (set! (.-wall p) now)
    (when (pos? (.-length fs))
      (let [newest (.-t (aget fs (dec (.-length fs))))
            pt     (or (.-pt p) newest)
            ahead  (- newest pt)
            pt     (if (> ahead 4) (- newest lag) pt)
            rate   (max 0 (min 2 (/ ahead lag)))
            pt     (min newest (+ pt (* rate dt)))]
        (set! (.-pt p) pt)
        (while (and (> (.-length fs) 1) (<= (.-t (aget fs 1)) pt)) (.shift fs))
        (let [^js a (aget fs 0)
              ^js b (when (> (.-length fs) 1) (aget fs 1))
              u     (if b (max 0 (min 1 (/ (- pt (.-t a)) (max 1e-6 (- (.-t b) (.-t a)))))) 0)]
          {:world  (if b (blend a b u) (blend a a 0))
           :scents (.-scents a)
           :pulse  (when-let [pa (.-patch a)] (+ pa (- pt (.-t a))))
           :pt     pt})))))

(defn- show-due!
  "Put on show the next waiting log line playback has reached (one at a
  time, `stagger-ms` apart); drop the ones whose time is up. -> the
  captions on show, newest last."
  [^js p pt now]
  (let [[due & later] (.-waiting p)
        last-from     (:from (peek (.-shown p)) -1e9)]
    (when (and due (<= (:time due) (+ pt 1e-3)) (>= (- now last-from) stagger-ms))
      (set! (.-waiting p) (vec later))
      (set! (.-shown p) (conj (.-shown p) (assoc due :from now))))
    (set! (.-shown p) (->> (.-shown p)
                           (filter #(< (- now (:from %)) (get caption-ms (:kind %) 3000)))
                           (take-last max-captions)
                           vec))
    (.-shown p)))

(defn- draw-rings!
  "A ring swelling out where each move on show was made."
  [^js canvas shown now]
  (let [ctx (.getContext canvas "2d")
        px  (.-width canvas)
        dpr (or js/window.devicePixelRatio 1)]
    (doseq [{:keys [x y from text]} shown
            :when (and x y (< (- now from) ring-ms))]
      (let [u  (/ (- now from) ring-ms)
            c  (or (type-colour text) "#e6f0ff")]
        (set! (.-globalCompositeOperation ctx) "source-over")
        (set! (.-globalAlpha ctx) (* 0.9 (- 1 u)))
        (set! (.-strokeStyle ctx) c)
        (set! (.-lineWidth ctx) (* 2.5 dpr))
        (.beginPath ctx)
        (.arc ctx (* px x) (* px y) (* px (+ 0.015 (* 0.07 u))) 0 (* 2 js/Math.PI))
        (.stroke ctx)
        (.beginPath ctx)
        (.arc ctx (* px x) (* px y) (* 3 dpr) 0 (* 2 js/Math.PI))
        (set! (.-fillStyle ctx) c)
        (.fill ctx)
        (set! (.-globalAlpha ctx) 1.0)))))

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
  "Dish `id`, looked at again as soon as each look comes back (plus a
  breath), asking only for the frames not seen yet. Feeds the frames and
  log to the player in `!player`; returns the latest look (its clock,
  goal, counts and log)."
  [id !player]
  (let [[v set-v!] (uix/use-state nil)]
    (uix/use-effect
     (fn []
       (set-v! nil)
       (reset! !player (fresh-player))
       (when id
         (let [stop? (atom false)
               after (atom nil)
               look  (fn look []
                       (-> (api/request "GET" (str "/api/cells/dishes/" id (when-let [a @after] (str "?after=" a))))
                           (.then (fn [{:keys [status body]}]
                                    (when (and (not @stop?) (= 200 status))
                                      (let [fs (:frames body)]
                                        (when (seq fs) (reset! after (:seq (last fs))))
                                        (take-frames! @!player fs)
                                        (take-log! @!player (:log body))
                                        (set-v! (dissoc body :frames))))))
                           (.catch (fn [_]))
                           (.finally (fn [] (when-not @stop? (js/setTimeout look poll-ms))))))]
           (look)
           #(reset! stop? true))))
     [!player id])
    v))

(defn- dot [t] ($ :span {:class "cells-dot" :style {:background (nth config/colors t)}}))

(defn- log-line [k player {:keys [kind text time]}]
  ($ :li {:key k :class (str "watch-log-" kind)}
     ($ :span {:class "watch-log-time"} (.toFixed (js/Number (or time 0)) 1) "s")
     (case kind
       "say"   ($ :<> ($ :b player ": ") "“" text "”")
       "event" ($ :b "★ " text)
       ($ :<> ($ :span {:class "muted"} player " ") text))))

(defn- caption [player {:keys [kind text from at] :as e}]
  ($ :div {:key (str at "|" from "|" text) :class (str "watch-caption watch-caption-" kind)}
     (case kind
       "say"   ($ :<> ($ :b player ": ") "“" text "”")
       "event" ($ :b "★ " text)
       ($ :<>
          (when-let [c (type-colour text)] ($ :span {:class "cells-dot" :style {:background c}}))
          text))))

(defui watch-view []
  (let [dishes        (use-dishes)
        [picked set-picked!] (uix/use-state nil)
        id            (or picked (:id (first dishes)))
        !player       (uix/use-ref (fresh-player))
        v             (use-dish id !player)
        [caps set-caps!] (uix/use-state [])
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
                                  (let [^js p @!player
                                        now   (js/performance.now)]
                                    (when-let [{:keys [world scents pulse pt]} (advance! p now)]
                                      (cells/draw-world! canvas world cfg {:scents scents :pulse pulse})
                                      (let [shown (show-due! p pt now)
                                            k     (map #(str (:at %) "|" (:from %)) shown)]
                                        (draw-rings! canvas shown now)
                                        (when (not= k (.-capsKey p))
                                          (set! (.-capsKey p) k)
                                          (set-caps! shown))))))})
                  ($ :div {:class "watch-captions" :aria-live "polite"}
                     (for [e caps] (caption (:player v) e)))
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
                         (when-let [n (:not_yet g)] ($ :div {:class "watch-not-yet"} n))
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

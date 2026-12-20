(ns gensymbiosis.ui.cells
  "The cell dish: two consortia of glowing cells, yours and a rival's, in
  one organ. It runs in the browser for now (gensymbiosis.cells.sim is
  shared code, so the server can run it later).

  You tune your side's genome: a 3 by 3 matrix of how your types pull or
  push each other, a row for how they treat rival cells, and a drive dial
  between staying together and chasing food. Each nudge costs energy from
  a store that refills slowly. Left alone, your genome drifts, faster the
  longer you stay away. The rival drifts too and tunes itself back toward
  its favourite genome now and then."
  (:require [gensymbiosis.cells.config :as config]
            [gensymbiosis.cells.sim :as sim]
            [uix.core :as uix :refer [defui $]]))

(def cfg config/config)

(def look
  "How the dish is drawn: a cell's glow as a fraction of the dish's width,
  and how opaque it is (cells add up, so a crowd glows brighter)."
  {:cell-size 0.02 :cell-alpha 0.6})

(defn- fresh []
  (let [sides [config/your-start config/rival-ideal]]
    {:world     (sim/make-world cfg sides)
     :sides     sides
     ;; your genome as you last set it, to show how far it has drifted
     :set       config/your-start
     :tuned-at  [0.0 0.0]
     :store     (* 0.5 (:store-max cfg))
     :next-tick 1.0
     :nudges    0
     :rival-nudges 0}))

(defonce !dish (atom nil))

(defn- dish [] (or @!dish (reset! !dish (fresh))))

(defn- once-a-second
  "Drift both genomes, refill your store, and let the rival retune."
  [{:keys [world sides tuned-at] :as d}]
  (let [t      (sim/clock world)
        drift  (fn [s] (sim/drift-genome (nth sides s) (sim/drift-rate cfg (- t (nth tuned-at s))) 1.0))
        sides' [(drift 0) (drift 1)]
        rival? (>= (- t (nth tuned-at 1)) (:rival-every cfg))]
    (cond-> (assoc d
                   :sides sides'
                   :store (min (:store-max cfg) (+ (:store d) (:store-regen cfg)))
                   :next-tick (+ (:next-tick d) 1.0))
      rival? (-> (assoc-in [:sides 1] (sim/tune-toward (nth sides' 1) config/rival-ideal (:rival-step cfg)))
                 (assoc-in [:tuned-at 1] t)
                 (update :rival-nudges inc)))))

(defn advance!
  "Run the dish for one frame."
  []
  (let [d (dish)]
    (dotimes [_ (:steps-per-frame cfg)]
      (sim/step! (:world d) cfg (:sides d)))
    (when (>= (sim/clock (:world d)) (:next-tick d))
      (swap! !dish once-a-second))))

(defn nudge!
  "Set your genome to `g` if the store can pay `cost`. True when it could."
  [g cost]
  (let [d (dish)]
    (if (< (:store d) cost)
      false
      (do (swap! !dish (fn [d]
                         (let [g (sim/clamp-genome g)]
                           (-> d
                               (assoc-in [:sides 0] g)
                               (assoc :set g)
                               (assoc-in [:tuned-at 0] (sim/clock (:world d)))
                               (update :store - cost)
                               (update :nudges inc)))))
          true))))

(defn ^:export debug
  "For the screenshot script: counts and the store."
  []
  (let [d (dish) w (:world d)]
    (clj->js {:counts (sim/side-counts w cfg)
              :together (sim/togetherness w cfg)
              :clock (sim/clock w)
              :store (:store d)
              :tally (sim/tally w)
              :nudges (:nudges d)})))

;; ---------------------------------------------------------------------------
;; Drawing

(defn- glow
  "A soft dot of `color`, `size` pixels across, to stamp with drawImage."
  [color size]
  (let [c    (js/document.createElement "canvas")
        half (/ size 2)
        _    (set! (.-width c) size)
        _    (set! (.-height c) size)
        ctx  (.getContext c "2d")
        g    (.createRadialGradient ctx half half 0 half half half)]
    (.addColorStop g 0.0 color)
    (.addColorStop g 0.18 (str color "cc"))
    (.addColorStop g 0.45 (str color "33"))
    (.addColorStop g 1.0 (str color "00"))
    (set! (.-fillStyle ctx) g)
    (.fillRect ctx 0 0 size size)
    c))

(def sprite-px 48)
(defonce sprites (delay {:cells (mapv #(glow % sprite-px) config/colors)
                         :food  (glow config/food-color sprite-px)}))

(defn draw-world!
  "Draw world `w` (or a snapshot of one) on `canvas`. Options: :scents, a
  list of [x y strength] drawn as faint rings; :ghost, another world drawn
  as pale dots beside it; :clear?, wipe instead of leaving trails; :pulse,
  seconds since a food patch was planted, which rings it and points an
  arrow at it from the middle of the cells for a few seconds."
  [^js canvas w cfg {:keys [scents ghost clear? pulse]}]
  (let [ctx  (.getContext canvas "2d")
        px   (.-width canvas)
        dpr  (or js/window.devicePixelRatio 1)
        r    (* px (:dish-radius cfg))
        {:keys [cells food]} @sprites
        cell (* px (:cell-size look))
        {:keys [xs ys types]} w
        {fx :xs fy :ys stock :stock frad :rad} (:food w)]
    ;; trails: fade the last frame instead of clearing it
    (set! (.-globalCompositeOperation ctx) "source-over")
    (set! (.-fillStyle ctx) (if clear? "rgb(5,5,10)" "rgba(5,5,10,0.35)"))
    (.fillRect ctx 0 0 px px)
    ;; the dish rim
    (set! (.-strokeStyle ctx) "rgba(120,140,170,0.35)")
    (set! (.-lineWidth ctx) (* 1.5 dpr))
    (.beginPath ctx)
    (.arc ctx (* 0.5 px) (* 0.5 px) r 0 (* 2 js/Math.PI))
    (.stroke ctx)
    (doseq [[x y st] scents]
      (set! (.-strokeStyle ctx) (str "rgba(220,240,255," (* 0.5 st) ")"))
      (set! (.-lineWidth ctx) (* 1.5 dpr))
      (.beginPath ctx)
      (.arc ctx (* px x) (* px y) (* px (:scent-sense cfg 0.3) (- 1.05 st) 0.4) 0 (* 2 js/Math.PI))
      (.stroke ctx))
    (set! (.-globalCompositeOperation ctx) "lighter")
    (dotimes [f (:food-sources cfg)]
      (if (and frad (sim/patch? w cfg f))
        ;; a planted patch: a big glow that shrinks as it's eaten, inside a
        ;; steady ring that marks where "on the food" starts
        (let [full (min 1.0 (/ (aget stock f) (:patch-stock cfg)))
              rad  (aget frad f)
              x    (* px (aget fx f)) y (* px (aget fy f))
              s    (* px rad (+ 2.4 (* 2.2 full)))
              reach (* px rad 1.5)]
          (set! (.-globalAlpha ctx) (+ 0.4 (* 0.5 full)))
          (.drawImage ctx food (- x (/ s 2)) (- y (/ s 2)) s s)
          (set! (.-globalCompositeOperation ctx) "source-over")
          (set! (.-globalAlpha ctx) 1.0)
          (set! (.-strokeStyle ctx) "rgba(157,255,122,0.45)")
          (set! (.-lineWidth ctx) (* 1.5 dpr))
          (.setLineDash ctx #js [(* 5 dpr) (* 5 dpr)])
          (.beginPath ctx)
          (.arc ctx x y reach 0 (* 2 js/Math.PI))
          (.stroke ctx)
          (.setLineDash ctx #js [])
          (when (and pulse (< pulse 6.0))
            ;; a ring swelling out once a second, and a chevron on the rim
            (let [ph (- pulse (js/Math.floor pulse))
                  a  (* (- 1.0 ph) (- 1.0 (/ pulse 6.0)))]
              (set! (.-strokeStyle ctx) (str "rgba(200,255,170," (* 0.9 a) ")"))
              (set! (.-lineWidth ctx) (* 3 dpr))
              (.beginPath ctx)
              (.arc ctx x y (+ reach (* px 0.1 ph)) 0 (* 2 js/Math.PI))
              (.stroke ctx)
              ;; an arrow from the middle of your cells to the patch
              (let [[cx cy] (sim/cells-centre w)
                    dx (- (aget fx f) cx) dy (- (aget fy f) cy)
                    d  (js/Math.sqrt (+ (* dx dx) (* dy dy)))
                    reach-w (* rad 1.5)]
                (when (> d (+ reach-w 0.04))
                  (let [ux (/ dx d) uy (/ dy d)
                        sx (* px (+ cx (* 0.02 ux))) sy (* px (+ cy (* 0.02 uy)))
                        tx (* px (- (aget fx f) (* ux (+ reach-w 0.015))))
                        ty (* px (- (aget fy f) (* uy (+ reach-w 0.015))))
                        ang (js/Math.atan2 uy ux)
                        len (* px 0.035)
                        head (fn [sgn] [(- tx (* len (js/Math.cos (+ ang (* sgn 0.5)))))
                                        (- ty (* len (js/Math.sin (+ ang (* sgn 0.5)))))])
                        [ax ay] (head 1) [bx by] (head -1)]
                    (set! (.-strokeStyle ctx) (str "rgba(200,255,170," (+ 0.25 (* 0.6 (- 1.0 (/ pulse 6.0)))) ")"))
                    (set! (.-lineWidth ctx) (* 3 dpr))
                    (set! (.-lineCap ctx) "round")
                    (.beginPath ctx)
                    (.moveTo ctx sx sy) (.lineTo ctx tx ty)
                    (.moveTo ctx ax ay) (.lineTo ctx tx ty) (.lineTo ctx bx by)
                    (.stroke ctx))))))
          (set! (.-globalCompositeOperation ctx) "lighter"))
        (let [full (/ (aget stock f) (:food-stock cfg))
              s    (* px (+ 0.05 (* 0.11 full)))]
          (set! (.-globalAlpha ctx) (+ 0.25 (* 0.5 full)))
          (.drawImage ctx food (- (* px (aget fx f)) (/ s 2)) (- (* px (aget fy f)) (/ s 2)) s s))))
    (set! (.-globalAlpha ctx) (:cell-alpha look))
    (dotimes [i (sim/live-count w)]
      (.drawImage ctx (nth cells (aget types i))
                  (- (* px (aget xs i)) (/ cell 2)) (- (* px (aget ys i)) (/ cell 2)) cell cell))
    (when ghost
      ;; the old run as small white rings, which show over the glow
      (set! (.-globalCompositeOperation ctx) "source-over")
      (set! (.-globalAlpha ctx) 0.85)
      (set! (.-strokeStyle ctx) "#ffffff")
      (set! (.-lineWidth ctx) (* 1.2 dpr))
      (let [gx (:xs ghost) gy (:ys ghost) r (* 0.22 cell)]
        (.beginPath ctx)
        (dotimes [i (sim/live-count ghost)]
          (let [x (* px (aget gx i)) y (* px (aget gy i))]
            (.moveTo ctx (+ x r) y)
            (.arc ctx x y r 0 (* 2 js/Math.PI))))
        (.stroke ctx)))
    (set! (.-globalAlpha ctx) 1.0)))

(defn- draw! [canvas]
  (draw-world! canvas (:world (dish)) cfg {}))

(defui dish-canvas
  "A square canvas that calls `on-frame` with itself every animation frame
  (default: run and draw the versus dish), and `on-tap` with the world
  point [x y] it was tapped at."
  [{:keys [on-frame on-tap]}]
  (let [ref (uix/use-ref nil)
        !on (uix/use-ref nil)
        _   (reset! !on {:frame on-frame :tap on-tap})]
    (uix/use-effect
     (fn []
       (let [^js canvas @ref
             stop?      (atom false)
             fit        (fn []
                          (let [dpr  (or js/window.devicePixelRatio 1)
                                side (.-clientWidth canvas)
                                px   (js/Math.round (* side dpr))]
                            (when (not= px (.-width canvas))
                              (set! (.-width canvas) px)
                              (set! (.-height canvas) px))))
             frame      (fn frame []
                          (when-not @stop?
                            (fit)
                            (if-let [f (:frame @!on)]
                              (f canvas)
                              (do (advance!) (draw! canvas)))
                            (js/requestAnimationFrame frame)))]
         (js/requestAnimationFrame frame)
         #(reset! stop? true)))
     [])
    ($ :canvas {:ref ref :class "cells-dish" :data-testid "cells-dish"
                :on-pointer-down (fn [^js e]
                                   (when-let [f (:tap @!on)]
                                     (let [r (.getBoundingClientRect (.-currentTarget e))]
                                       (f [(/ (- (.-clientX e) (.-left r)) (.-width r))
                                           (/ (- (.-clientY e) (.-top r)) (.-height r))]))))
                :aria-label "The dish: glowing cells of two consortia, and green food"})))

;; ---------------------------------------------------------------------------
;; Controls

(defn use-dish
  "The dish's state, re-read a few times a second for the panel."
  []
  (let [[d set-d!] (uix/use-state dish)]
    (uix/use-effect
     (fn []
       (let [id (js/setInterval #(set-d! (dish)) 400)]
         #(js/clearInterval id)))
     [])
    d))

(defn- value-color
  "Green for a pull, red for a push, brighter the stronger."
  [v]
  (let [a (min 1 (js/Math.abs v))]
    (if (neg? v)
      (str "rgba(255,80,90," (+ 0.15 (* 0.75 a)) ")")
      (str "rgba(90,230,140," (+ 0.15 (* 0.75 a)) ")"))))

(defn- dot [t]
  ($ :span {:class "cells-dot" :style {:background (nth config/colors t)}}))

(defn- fmt [v] (.toFixed (js/Number v) 2))

(defn use-release
  "Calls `on-release` with the input's value when a range input is let go
  (the native change event, which fires on release, not while dragging)."
  [ref on-release]
  (uix/use-effect
   (fn []
     (let [^js el @ref
           f      (fn [e] (on-release (js/parseFloat (.. e -target -value))))]
       (when el (.addEventListener el "change" f))
       #(when el (.removeEventListener el "change" f))))
   [ref on-release]))

(defui matrix-panel [{:keys [genome store]}]
  (let [[[r c] set-pick!] (uix/use-state [0 1])
        rival?            (= c 3)
        current           (if rival? (get-in genome [:rival r]) (get-in genome [:within r c]))
        [draft set-draft!] (uix/use-state nil)
        ref               (uix/use-ref nil)
        cost              (:nudge-cost cfg)
        afford?           (>= store cost)
        on-release        (uix/use-callback
                           (fn [v]
                             (nudge! (if rival?
                                       (assoc-in genome [:rival r] v)
                                       (assoc-in genome [:within r c] v))
                                     cost)
                             (set-draft! nil))
                           [genome r c rival? cost])]
    (use-release ref on-release)
    ($ :div {:class "cells-matrix-box"}
       ($ :div {:class "cells-matrix" :role "grid" :aria-label "Your genome: how each of your types treats each other type"}
          ($ :span)
          (for [j (range 3)] ($ :span {:key j :class "cells-head"} (dot j)))
          ($ :span {:class "cells-head muted"} "rivals")
          (for [i (range 3)]
            ($ :<> {:key i}
               ($ :span {:class "cells-head"} (dot i))
               (for [j (range 4)]
                 (let [v (if (= j 3) (get-in genome [:rival i]) (get-in genome [:within i j]))]
                   ($ :button {:key j :class (str "cells-m" (when (= [i j] [r c]) " picked"))
                               :data-testid (str "cells-m-" i "-" j)
                               :style {:background (value-color v)}
                               :aria-label (str "type " (inc i) " toward " (if (= j 3) "rivals" (str "type " (inc j))) ": " (fmt v))
                               :on-click #(do (set-pick! [i j]) (set-draft! nil))}
                      (fmt v)))))))
       ($ :label {:class "cells-pick"}
          ($ :span (dot r) " toward " (if rival? "rival cells" (dot c)) ": "
             ($ :b (let [v (or draft current)] (str (if (neg? v) "pushes " "pulls ") (fmt (js/Math.abs v))))))
          ($ :input {:ref ref :type "range" :min -1 :max 1 :step 0.05
                     :data-testid "cells-slider" :disabled (not afford?)
                     :value (or draft current)
                     :on-change #(set-draft! (js/parseFloat (.. % -target -value)))})
          ($ :span {:class "cells-ends muted"} ($ :span "push") ($ :span "pull"))))))

(defui drive-dial [{:keys [genome store]}]
  (let [[draft set-draft!] (uix/use-state nil)
        ref                (uix/use-ref nil)
        cost               (:drive-cost cfg)
        on-release         (uix/use-callback
                            (fn [v] (nudge! (assoc genome :drive v) cost) (set-draft! nil))
                            [genome cost])]
    (use-release ref on-release)
    ($ :label {:class "cells-drive"}
       ($ :span "Drive")
       ($ :input {:ref ref :type "range" :min 0 :max 1 :step 0.05
                  :data-testid "cells-drive" :disabled (< store cost)
                  :value (or draft (:drive genome))
                  :on-change #(set-draft! (js/parseFloat (.. % -target -value)))})
       ($ :span {:class "cells-ends muted"} ($ :span "stay together") ($ :span "chase food")))))

(defn- clock-text [secs]
  (let [s (js/Math.floor secs)]
    (str (quot s 60) ":" (.padStart (str (mod s 60)) 2 "0"))))

(defui panel []
  (let [d        (use-dish)
        w        (:world d)
        [mine rival] (sim/side-counts w cfg)
        genome   (first (:sides d))
        store    (:store d)
        t        (sim/clock w)
        untended (- t (first (:tuned-at d)))
        drifted  (sim/genome-distance genome (:set d))
        ok?      (>= store (:drive-cost cfg))]
    ($ :section {:class "cells-panel" :data-testid "cells-panel"}
       ($ :div {:class "cells-counts" :data-testid "cells-counts"}
          ($ :span (dot 0) (dot 1) (dot 2) " yours " ($ :b mine))
          ($ :span (dot 3) (dot 4) (dot 5) " rival " ($ :b rival)))
       ($ :div {:class "cells-energy" :data-testid "cells-energy"}
          ($ :span "Energy " ($ :b (js/Math.floor store)) " / " (:store-max cfg))
          ($ :span {:class "cells-bar"}
             ($ :span {:style {:width (str (* 100 (/ store (:store-max cfg))) "%")}}))
          ($ :span {:class "muted"} "a nudge costs " (:nudge-cost cfg) ", drive " (:drive-cost cfg)))
       (when-not ok? ($ :p {:class "muted"} "Not enough energy for a nudge yet. It refills while you watch."))
       ($ matrix-panel {:genome genome :store store})
       ($ drive-dial {:genome genome :store store})
       ($ :p {:class "muted cells-drift" :data-testid "cells-drift"}
          (if (< untended 5)
            "You just tuned it."
            (str "Untended " (clock-text untended) ": your genome has drifted "
                 (fmt drifted) " from what you set"
                 (when (> untended (* 0.5 (:drift-ramp cfg))) ", and faster now")
                 ".")))
       ($ :div {:class "cells-foot"}
          ($ :span {:class "muted"} "dish time " (clock-text t)
             " · rival retuned " (:rival-nudges d) "×")
          ($ :button {:class "quiet" :on-click #(reset! !dish (fresh))} "New dish")))))

(defui cells-view []
  ($ :main {:class "cells-view" :data-testid "cells-view"}
     ($ :div {:class "cells-stage"} ($ dish-canvas))
     ($ panel)))

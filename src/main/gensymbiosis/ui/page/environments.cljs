(ns gensymbiosis.ui.page.environments
  "The canvas's Environments panel: the world this page shows, in brief,
  with a button to the Galaxy screen (gensymbiosis.ui.galaxy), which shows
  every world and, for the one picked, the detail here (`env-detail`:
  futures, sweeps, strains, dreams). The server sends a view of them every
  second (see gensymbiosis.environments/view); the canvas itself shows one
  of them, home unless someone with the token points it at another."
  (:require [clojure.string :as str]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.mode :as mode]
            [gensymbiosis.ui.page.hooks :as hooks]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.wire :as wire]
            [uix.core :as uix :refer [defui $]]))

(def series
  "The census lines: which column of a history row, its colour, its name."
  [[0 "#66bb6a" "susceptible"] [1 "#ef5350" "infected"] [2 "#64b5f6" "recovered"] [3 "#ce93d8" "free viruses"]])

(defn- pct [x] (str (js/Math.round (* 100 x)) "%"))

(defui fog-line
  "In the fog: the estimates of prevalence, as one line, 0 to 100%."
  [{:keys [estimates w h]}]
  (let [n  (count estimates)
        px (fn [i] (* w (/ i (max 1 (dec n)))))
        py (fn [v] (- h (* (- h 2) v)))]
    ($ :svg {:class "spark" :width w :height h :view-box (str "0 0 " w " " h)
             :preserve-aspect-ratio "none" :aria-hidden true}
       (when (> n 1)
         ($ :polyline {:fill "none" :stroke "#ef9a9a" :stroke-width 1.5 :stroke-dasharray "4 2"
                       :points (str/join " " (map-indexed (fn [i v] (str (px i) "," (py (or v 0)))) estimates))})))))

(defui sparkline [{:keys [history w h]}]
  (let [rows (vec history)
        top  (max 1 (reduce max 1 (map #(reduce max 1 %) rows)))
        n    (count rows)
        px   (fn [i] (* w (/ i (max 1 (dec n)))))
        py   (fn [v] (- h (* (- h 2) (/ v top))))]
    ($ :svg {:class "spark" :width w :height h :view-box (str "0 0 " w " " h)
             :preserve-aspect-ratio "none" :aria-hidden true}
       (when (> n 1)
         (for [[k colour] series]
           ($ :polyline {:key k :fill "none" :stroke colour :stroke-width 1.5
                         :points (str/join " " (map-indexed (fn [i r] (str (px i) "," (py (nth r k)))) rows))}))))))

(defn site-colour [k] (if (= k 16) "#5c5c66" (str "hsl(" (* k 22.5) ",65%,58%)")))

(defn- top-site [counts]
  (let [total (reduce + counts)]
    (when (pos? total)
      (let [k (apply max-key #(nth counts %) (range (count counts)))]
        [k (/ (nth counts k) total)]))))

(defn- site-name [what k] (if (= k 16) (str "no " what "s") (str what " " k)))

(defn- bits-off [a b] (loop [x (bit-xor a b) n 0] (if (zero? x) n (recur (bit-shift-right x 1) (+ n (bit-and x 1))))))

(defn red-queen-line
  "One sentence on the latest receptors and coats, and how often the
  commonest coat changed over the stretch shown. Each of `types` is
  [receptor-counts coat-counts], 16 sites then none."
  [types fit-bits]
  (when-let [[rs cs] (last types)]
    (let [[r rp] (top-site rs) [c cp] (top-site cs)
          ;; Changes that held for at least three points, so a near tie
          ;; flickering doesn't count.
          changes (->> types (keep (comp first top-site second)) (partition-by identity)
                       (filter #(>= (count %) 3)) (map first) dedupe count dec (max 0))]
      (str (if r (str "Most robots carry " (site-name "receptor" r) " (" (pct rp) ")") "No robots")
           (if c (str "; most free viruses wear " (site-name "coat" c) " (" (pct cp) ")") "; no free viruses")
           (when (and r c)
             (cond (or (= 16 r) (= 16 c)) (if (= r c) ", and those fit" ", and those don't fit")
                   (<= (bits-off r c) fit-bits) ", which fits"
                   :else ", which doesn't fit"))
           ". The commonest coat changed " changes (if (= 1 changes) " time" " times") " here."))))

(defui red-queen [{:keys [types w h fit-bits]}]
  (let [rows (vec types) n (count rows)
        band (/ (- h 4) 2)
        cw   (/ w (max 1 n))]
    ($ :div {:class "red-queen" :data-testid "red-queen"
             :title "The Red Queen: above, the receptors robots carry; below, the coats free viruses wear, over the last 1200 ticks. Same colour, same site; grey is none, and a coatless virus fits a robot with no receptors"}
       ($ :svg {:class "spark" :width w :height h :view-box (str "0 0 " w " " h) :preserve-aspect-ratio "none" :aria-hidden true}
          (for [[i row] (map-indexed vector rows)
                [side y0] [[0 0] [1 (+ band 4)]]
                :let [counts (nth row side) total (reduce + counts)]
                :when (pos? total)
                [k y] (map vector (range 17) (reductions + 0 (map #(* band (/ % total)) counts)))
                :let [c (nth counts k)]
                :when (pos? c)]
            ($ :rect {:key (str i "-" side "-" k) :x (* i cw) :y (+ y0 y) :width (+ cw 0.5)
                      :height (* band (/ c total)) :fill (site-colour k)})))
       ($ :div {:class "env-sub"} (red-queen-line rows fit-bits)))))

(defn verdict
  "Words for how far apart the futures ended: their spread in the share
  infected (a standard deviation, 0-1)."
  [spread]
  (cond (< spread 0.03) "the futures agree: an orderly world"
        (< spread 0.1)  "the futures differ"
        :else           "the futures scatter: close to chaos"))

(defui futures [{:keys [env]}]
  (let [[r set-r!] (uix/use-state nil)
        [busy? set-busy!] (uix/use-state false)
        w 290 h 50]
    (uix/use-effect (fn [] (set-r! nil) js/undefined) [env])
    ($ :div {:class "env-futures" :data-testid "futures"}
       ($ :div {:class "row"}
          ($ :button {:class "quiet small" :disabled busy?
                      :title "Run five copies of this world 200 ticks on, each with its own luck"
                      :on-click (fn []
                                  (set-busy! true)
                                  (-> (api/request "POST" "/api/lab/forecast" {:body {:env env :runs 5 :ticks 200}})
                                      (.then (fn [{:keys [status body]}]
                                               (set-busy! false)
                                               (when (= 200 status) (set-r! body))))
                                      (.catch (fn [_] (set-busy! false)))))}
             (if busy? "Running five futures…" "Five futures"))
          (when-let [{:keys [low high spread]} (:end r)]
            ($ :span {:class "env-sub"}
               (str (pct low) " to " (pct high) " infected · " (verdict spread)))))
       (when-let [fs (seq (:futures r))]
         (let [t0 (ffirst (first fs)) t1 (first (peek (vec (first fs))))
               px (fn [t] (* w (/ (- t t0) (max 1 (- t1 t0)))))
               py (fn [v] (- h 1 (* (- h 2) v)))]
           ($ :svg {:class "spark" :width w :height h :view-box (str "0 0 " w " " h)
                    :preserve-aspect-ratio "none" :aria-label "Five futures of the share infected"}
              (for [[i f] (map-indexed vector fs)]
                ($ :polyline {:key i :fill "none" :stroke "#ef5350" :stroke-opacity 0.7 :stroke-width 1.2
                              :points (str/join " " (map (fn [[t v]] (str (px t) "," (py v))) f))}))))))))

(def sweep-params ["contact" "mutation" "virus-mutation" "fit-bits" "recovery" "virus-ttl" "stress-mutation" "graze" "cycle-theft" "slicer"])

(defn- hex-byte [b] (let [h (.toString b 16)] (if (< b 16) (str "0" h) h)))

(defn paralog-line
  "Words for a word copied, or a copy drifting."
  [{:keys [night copied as moved drifted at from to]}]
  (if copied
    (str "Night " night ": copied " copied " as " as ", and " moved
         (if (= 1 moved) " robot" " robots") " switched to the copy")
    (str "Night " night ": " drifted " drifted, byte " at " now " (hex-byte to) " (was "
         (if (int? from) (hex-byte from) "?") ")")))

(defn sweep-summary
  "Words for a sweep: where the futures scatter most, and how much."
  [{:keys [param points wildest]}]
  (when-let [p (some #(when (= wildest (:value %)) %) points)]
    (let [sp (:spread p)]
      (str "Futures scatter most at " param " " wildest ", spread " (pct sp) " ("
           (cond (< sp 0.03) "still orderly" (< sp 0.1) "unsettled" :else "close to chaos") ")"))))

(defn fantasy-line
  "Words for a night in the dream world."
  [{:keys [night fantasies best bar walked-out]}]
  (str "Night " night ": dreamt up " fantasies " robots; the best scored " best " against the real robots' "
       bar (if walked-out (str ", and walked out as " walked-out) ", so it stayed a dream")))

(defui sweep-view [{:keys [env]}]
  (let [[r set-r!] (uix/use-state nil)
        [param set-param!] (uix/use-state "contact")
        [busy? set-busy!] (uix/use-state false)
        w 290 h 64 lab 12]
    (uix/use-effect (fn [] (set-r! nil) js/undefined) [env])
    ($ :div {:class "env-futures" :data-testid "sweep"}
       ($ :div {:class "row"}
          ($ :select {:value param :aria-label "Setting to sweep" :disabled busy?
                      :on-change #(set-param! (.. % -target -value))}
             (for [p sweep-params] ($ :option {:key p :value p} p)))
          ($ :button {:class "quiet small" :disabled busy?
                      :title "Try this setting at several values, four futures each, on copies of the world"
                      :on-click (fn []
                                  (set-busy! true)
                                  (-> (api/request "POST" "/api/lab/sweep" {:body {:env env :param param}})
                                      (.then (fn [{:keys [status body]}]
                                               (set-busy! false)
                                               (when (= 200 status) (set-r! body))))
                                      (.catch (fn [_] (set-busy! false)))))}
             (if busy? "Sweeping…" "Sweep")))
       (when-let [ps (seq (:points r))]
         (let [n  (count ps)
               bw (/ w n)
               py (fn [v] (- h lab 1 (* (- h lab 2) v)))]
           ($ :<>
              ($ :svg {:class "spark" :width w :height h :view-box (str "0 0 " w " " h)
                       :preserve-aspect-ratio "none" :aria-label (str "Sweep of " (:param r))}
                 (for [[i {:keys [value mean low high]}] (map-indexed vector ps)
                       :let [x (* i bw) cx (+ x (/ bw 2))]]
                   ($ :g {:key i}
                      ($ :rect {:x (+ x 3) :width (- bw 6) :y (py mean) :height (- (py 0) (py mean))
                                :fill (if (= value (:wildest r)) "#ef5350" "#90a4ae") :fill-opacity 0.7})
                      ($ :line {:x1 cx :x2 cx :y1 (py low) :y2 (py high) :stroke "#eceff1" :stroke-width 1})
                      ($ :text {:x cx :y (- h 1) :text-anchor "middle" :font-size 9 :fill "#b0bec5"} (str value)))))
              ($ :div {:class "env-sub"} (sweep-summary r))))))))

(defui env-detail [{:keys [env view authed?]}]
  (let [{:keys [id about census history strains top params food code code-doc bored rewards running estimate sampled lag estimates seen
               night words dream paralogs fantasy types]} env
        fog (:fog view)
        {:keys [S I R viruses genes bytes energy tick shed parasites bloom theft virus-bytes]} census
        canvas (:canvas view)
        outs   (filter #(= id (:from %)) (:links view))
        ins    (filter #(= id (:to %)) (:links view))]
    ($ :div {:class "env-detail" :data-testid "environment-detail"}
       ($ :div {:class "env-head"}
          ($ :strong (places/name-of id))
          (when-not running ($ :span {:class "env-tag"} "paused"))
          (when night ($ :span {:class "env-tag night" :data-testid "night"} "night"))
          (if (= id canvas)
            ($ :span {:class "env-tag" :data-testid "on-canvas"} "on the canvas")
            ($ :button {:class "quiet small" :disabled (not authed?)
                        :title (cond authed? (str "Show " (places/name-of id) " on every canvas")
                                     (mode/public?) "This server picks what the canvas shows"
                                     :else "Enter the token at the top to change what the canvas shows")
                        :on-click #(wire/show-on-canvas! id)}
               "Show on canvas")))
       (when about ($ :p {:class "env-about"} about))
       (if fog
         ($ :<>
            ($ :div {:class "env-numbers" :data-testid "fog"}
               ($ :span ($ :b {:style {:color "#ef9a9a"}} (if estimate (str "≈ " (pct estimate)) "?")) " infected")
               ($ :span ($ :b (str sampled)) " samples")
               ($ :span ($ :b (str lag)) " rounds late")
               ($ :span ($ :b (str seen)) " strains seen"))
            ($ fog-line {:estimates estimates :w 290 :h 40})
            ($ :div {:class "env-sub"} "Fog of war: this is all surveillance knows. See the Monitor tab."))
       ($ :<>
       ($ :div {:class "env-numbers"}
          (for [[label v colour] [["S" S "#66bb6a"] ["I" I "#ef5350"] ["R" R "#64b5f6"] ["viruses" viruses "#ce93d8"]
                                  ["strains" strains nil] ["proteins" genes nil] ["bytes" bytes nil]
                                  ["energy" energy nil] ["shed" (or shed 0) nil] ["parasites" (or parasites 0) nil] ["bloom" bloom "#9ccc65"]
                                  ["CPU stolen" (when theft (pct theft)) "#ffb74d"] ["virus bytes" virus-bytes nil]
                                  ["tick" tick nil]]
                                 :when (or (not (#{"bloom" "CPU stolen" "virus bytes"} label)) (some? v))]
            ($ :span {:key label}
               ($ :b {:style (when colour {:color colour})} (str v))
               " " label)))
       ($ sparkline {:history history :w 290 :h 40})
       (when (seq types) ($ red-queen {:types types :w 290 :h 36 :fit-bits (:fit-bits params 1)}))
       ($ futures {:env id})
       ($ sweep-view {:env id})
       (when (seq top)
         ($ :div {:class "env-strains"}
            ($ :div {:class "env-sub"} "Commonest strains")
            (for [{:keys [genome proteins share parasite]} top]
              ($ :div {:key genome :class "env-strain" :title (str genome "\n" proteins)}
                 ($ :span {:class "share"} (pct share)) " " ($ :code genome)
                 (when parasite
                   ($ :span {:class "env-tag parasite" :title "Can't copy itself: it lives off hosts whose firmware does"}
                      "parasite"))
                 (when proteins ($ :div {:class "env-proteins"} proteins))))))))
       ($ :div {:class "env-words" :data-testid "words"}
          ($ :div {:class "env-sub"} "Learnt in dreams")
          (if (seq words)
            ($ :div (for [w words] ($ :code {:key w :class "word"} w)))
            ($ :div {:class "muted"} "nothing yet: it dreams at each nightfall"))
          (when dream
            ($ :div {:class "env-sub"}
               (if (:learnt dream)
                 (str "Night " (:night dream) ": learnt " (:learnt dream) ", saving " (:gain dream) " bytes, said by "
                      (:uses dream) " robots" (when (:forgot dream) (str "; forgot " (:forgot dream))))
                 (str "Night " (:night dream) ": nothing new worth a word"))))
          (for [[i n] (map-indexed vector paralogs)]
            ($ :div {:key i :class "env-sub" :data-testid "paralog"} (paralog-line n)))
          (when fantasy
            ($ :div {:class "env-sub" :data-testid "fantasy"
                     :title "At nightfall the world dreams up robots and tries them in a dream world; the best may walk out"}
               (fantasy-line fantasy))))
       (when (seq bored)
         ($ :div {:class "env-sub" :data-testid "bored"
                  :title "Signatures that keep firing get bored and let viruses by, as Pask's Musicolour did; resting brings them back"}
            (str "Antivirus bored of " (count bored) (if (= 1 (count bored)) " signature" " signatures")
                 " (the most bored fires " (pct (:alert (first bored))) " of the time)")))
       (when (seq rewards)
         ($ :div {:class "env-sub" :data-testid "rewards"
                  :title "Energy a tick for a robot whose firmware leaves the answer in m0: echo is this tick's random byte, double is twice it, sum is food + clock"}
            (str "Pays for sums: " (str/join ", " (for [[t r] rewards] (str (name t) " " r " energy a tick")))
                 "; " (:solvers census 0) " robots doing one")))
       (when (and code (not= "standard" code))
         ($ :div {:class "env-sub" :data-testid "genetic-code"
                  :title "Robots and viruses born here are written for it; newcomers read some of their bytes differently"}
            (str "Genetic code: " code (when code-doc (str " (" code-doc ")")))))
       ($ :div {:class "env-sub"}
          (str (if food "Own food" "Default food (0 to 19)")
               (when (seq params) (str "; overrides " (pr-str params)))))
       (when (or (seq outs) (seq ins))
         ($ :div {:class "env-links"}
            (for [{:keys [from to rate moved]} (concat outs ins)]
              ($ :div {:key (str from ">" to)}
                 (str (places/name-of from) " → " (places/name-of to) ": " (pct rate) " a round, " moved " moved"))))))))

(defui current
  "The world this page shows, in brief: what the Galaxy screen shows in
  full."
  [{:keys [env view]}]
  (let [{:keys [id census history estimate sampled lag estimates night sides]} env
        {:keys [hosts S I R viruses]} census]
    ($ :div {:class "env-current" :data-testid "environment-now" :data-env id}
       ($ :div {:class "env-head"}
          ($ :strong (places/name-of id))
          (when night ($ :span {:class "env-tag night" :data-testid "night"} "night"))
          ($ :button {:class "quiet small" :data-testid "open-galaxy" :on-click #(engine/open-galaxy! id)}
             "Galaxy ›"))
       (if (:fog view)
         ($ :<>
            ($ :div {:class "env-numbers" :data-testid "fog"}
               ($ :span ($ :b {:style {:color "#ef9a9a"}} (if estimate (str "≈ " (pct estimate)) "?")) " infected")
               ($ :span ($ :b (str sampled)) " samples")
               ($ :span ($ :b (str lag)) " rounds late"))
            ($ fog-line {:estimates estimates :w 290 :h 34}))
         ($ :<>
            ($ :div {:class "env-numbers"}
               (for [[label v colour] [["robots" hosts nil] ["S" S "#66bb6a"] ["I" I "#ef5350"] ["R" R "#64b5f6"]
                                       ["viruses" viruses "#ce93d8"]]]
                 ($ :span {:key label} ($ :b {:style (when colour {:color colour})} (str v)) " " label)))
            ($ sparkline {:history history :w 290 :h 34})))
       (when (seq sides)
         ($ :div {:class "env-numbers" :data-testid "sides-here"}
            (for [[f {:keys [n energy]}] sides]
              ($ :span {:key f} ($ :b (str n)) " " (places/name-of f) " (" energy " ⚡)")))))))

(defui panel []
  (let [view (hooks/use-atom engine/!environments)
        _    (hooks/use-atom engine/!looking)
        here (engine/shown-env)
        env  (some #(when (= here (:id %)) %) (:envs view))]
    ($ :section {:class "env-panel" :aria-label "Environments"}
       ($ :div {:class "env-title"}
          ($ :span "Here")
          (when view
            ($ :span {:class "muted-light" :data-testid "canvas-env" :data-env (:canvas view)}
               (str "the canvas shows " (places/name-of (:canvas view))))))
       (cond
         (not view) ($ :p {:class "muted-light"} "Waiting for the server…")
         env        ($ current {:env env :view view})
         :else      ($ :p {:class "muted-light"} "This world isn't on the server any more.")))))

(ns gensymbiosis.ui.lab
  "The repair bench: pull robots and viruses out of an environment, look
  inside them (genes, what each is for, how close they are to each
  other), change one, try it in a sandbox, and put it back.

  The analysis runs here in the page with gensymbiosis.life.lab, the same
  code the server has; the server lends the organisms, runs the sandbox
  and does the release (which needs the token)."
  (:require [gensymbiosis.ui.mecha :as mecha]
            [cljs.reader :as reader]
            [clojure.string :as str]
            [gensymbiosis.life.dna :as dna]
            [gensymbiosis.life.lab :as lab]
            [gensymbiosis.life.places :as places]
            [gensymbiosis.life.modules :as modules]
            [gensymbiosis.life.sprites :as sprites]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.genome :as genome-ui]
            [gensymbiosis.ui.names :as names]
            [gensymbiosis.ui.binding :as binding-ui]
            [gensymbiosis.ui.eva :as eva]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.sound :as sound]
            [uix.core :as uix :refer [defui $]]))

;; ---------------------------------------------------------------------------
;; Talking to the server

(defn- read-edn [{:keys [status body]}]
  (if (= 200 status)
    (reader/read-string (:edn body))
    (throw (js/Error. (or (:error body) (str "status " status))))))

(defn pull [env kind n]
  (-> (api/request "GET" (str "/api/lab/organisms?env=" (js/encodeURIComponent env)
                              (when (seq kind) (str "&kind=" kind)) "&n=" n))
      (.then read-edn)))

(defn run-sandbox [env kind genome ticks]
  (api/request "POST" "/api/lab/sandbox"
               {:body {:env env :kind kind :genome (pr-str genome) :ticks ticks}}))

(defn run-tournament [env]
  (api/request "POST" "/api/lab/tournament" {:body {:env env}}))

(defn tournament-verdict
  "What a tournament's games (each {:a :b :a-score :b-score :winner}, names
  as strings) came to, in a sentence: an outright winner, a loop where
  each beats the next, or who won most."
  [names games]
  (let [wins (frequencies (keep :winner games))
        beats (set (for [{:keys [a b winner]} games :when winner] [winner (if (= winner a) b a)]))
        loop3 (first (for [x names y names z names
                           :when (and (beats [x y]) (beats [y z]) (beats [z x]))]
                       [x y z]))
        best (when (seq wins) (apply max-key val wins))
        n (dec (count names))]
    (cond
      (empty? games) "No games."
      (empty? wins) "Every game was a draw: none of them got going well enough to beat another here."
      loop3 (let [[x y z] loop3] (str x " beats " y ", " y " beats " z " and " z " beats " x ": rock, paper, scissors."))
      (= n (val best)) (str (key best) " beats every other here.")
      :else (str (key best) " won the most games here (" (val best) " of " n ")."))))

(defui tournament-view [{:keys [result]}]
  (let [{:keys [names games ticks runs]} result
        names (map name names)
        games (map #(-> % (update :a name) (update :b name) (update :winner (fn [w] (some-> w name)))) games)
        cell (fn [x y]
               (some (fn [{:keys [a b a-score b-score winner]}]
                       (cond (and (= a x) (= b y)) [a-score b-score winner]
                             (and (= a y) (= b x)) [b-score a-score winner]))
                     games))]
    ($ :div {:data-testid "tournament"}
       ($ :table {:class "ledger"}
          ($ :thead ($ :tr ($ :th "") (for [y names] ($ :th {:key y} y))))
          ($ :tbody
             (for [x names]
               ($ :tr {:key x}
                  ($ :th x)
                  (for [y names :let [[mine theirs winner] (cell x y)]]
                    ($ :td {:key y :class (cond (= x y) "muted" (= winner x) "ok" (= winner y) "bad")
                            :title (when mine (str x " scored " mine ", " y " scored " theirs))}
                       (if (= x y) "·" (str mine " to " theirs))))))))
       ($ :p {:class "muted"} (tournament-verdict names games))
       ($ :p {:class "muted"}
          (str "Twenty of each pair let loose together among a copy of the robots, " runs " times for " ticks
               " ticks; a score is free viruses plus robots infected, averaged over the second half.")))))

(defn release! [token env kind genome]
  (api/request "POST" "/api/lab/release"
               {:token token :body {:env env :kind kind :genome (pr-str genome)}}))

;; ---------------------------------------------------------------------------
;; Sprites as little pictures

(def ^:private !thumbs (atom {}))

(defn sprite-url
  "A data URL for `sprite` ({:w :h :data :palette}), drawn one pixel per
  cell; the img scales it up with nearest-neighbour."
  [{:keys [w h data palette] :as sprite}]
  (or (get @!thumbs sprite)
      (let [canvas (js/document.createElement "canvas")
            _      (set! (.-width canvas) w)
            _      (set! (.-height canvas) h)
            ctx    (.getContext canvas "2d")
            img    (.createImageData ctx w h)
            px     (.-data img)
            pal    (vec palette)]
        (dotimes [i (min (* w h) (count data))]
          (let [k (nth data i)]
            (when (pos? k)
              (let [c (get pal (dec k) 0xff00ff) o (* 4 i)]
                (aset px o (bit-and (bit-shift-right c 16) 255))
                (aset px (+ o 1) (bit-and (bit-shift-right c 8) 255))
                (aset px (+ o 2) (bit-and c 255))
                (aset px (+ o 3) 255)))))
        (.putImageData ctx img 0 0)
        (let [url (.toDataURL canvas)]
          (when (> (count @!thumbs) 600) (reset! !thumbs {}))
          (swap! !thumbs assoc sprite url)
          url))))

(defui thumb [{:keys [organism size]}]
  (let [s (sprites/of organism)]
    ($ :img {:class "lab-thumb" :alt "" :src (sprite-url s)
             :width (* size (:w s)) :height (* size (:h s))})))

;; ---------------------------------------------------------------------------
;; Genomes as text you can edit

(defn genome-text
  "Assembly, one instruction a line, that assembles back to `genome`."
  ([genome macros] (genome-text genome macros nil))
  ([genome macros code]
   (binding [dna/*code* (not-empty code)]
     (str "[" (str/join "\n " (map pr-str (dna/disassemble-asm genome macros))) "]"))))

(defn read-text
  "Bytes from the bench's text (assembly, hex, or bytes), or {:error ...}."
  ([text macros] (read-text text macros nil))
  ([text macros code]
   (let [g (binding [dna/*code* (not-empty code)] (dna/as-bytes text macros))]
     (cond
       (:error g) g
       (> (count g) dna/max-bytes) {:error (str "a genome is at most " dna/max-bytes " bytes")}
       :else g))))

;; ---------------------------------------------------------------------------
;; The sandbox as a chart

(def chart-series
  "Sandbox columns to draw: [column colour name]."
  [["hosts" "#9e9e9e" "hosts"] ["I" "#ef5350" "infected"] ["latent" "#b066ff" "latent"]
   ["viruses" "#ce93d8" "free viruses"] ["energy" "#ffb74d" "energy (avg)"]])

(defui sandbox-chart [{:keys [result]}]
  (let [{:keys [columns rows kind ticks]} result
        idx   (into {} (map-indexed (fn [i c] [c i]) columns))
        w 340 h 150 pad 4
        top   (max 1 (apply max 1 (for [r rows [c] chart-series :let [i (idx c)] :when i] (nth r i 0))))
        n     (max 1 (dec (count rows)))
        pt    (fn [t v] (str (+ pad (* (- w (* 2 pad)) (/ t n))) "," (- h pad (* (- h (* 2 pad)) (/ v top)))))]
    ($ :div {:class "lab-chart"}
       ($ :svg {:width "100%" :viewBox (str "0 0 " w " " h) :role "img"
                :aria-label (str "Sandbox run of a " (name kind) " for " ticks " ticks")}
          ($ :rect {:x 0 :y 0 :width w :height h :fill "none" :stroke "var(--line)"})
          (for [[c colour] chart-series
                :let [i (idx c)]
                :when i]
            ($ :polyline {:key c :fill "none" :stroke colour :stroke-width 1.6
                          :points (str/join " " (map-indexed (fn [t r] (pt t (nth r i 0))) rows))})))
       ($ :div {:class "lab-legend"}
          (for [[c colour label] chart-series :when (idx c)]
            ($ :span {:key c} ($ :i {:style {:background colour}}) label))
          ($ :span {:class "muted"} (str "top " (js/Math.round top)))))))

(defn summary [{:keys [rows columns ticks]}]
  (let [idx  (into {} (map-indexed (fn [i c] [c i]) columns))
        end  (peek rows)
        at   (fn [c] (some-> (idx c) (#(nth end %))))
        peak (fn [c] (apply max 0 (map #(nth % (idx c)) rows)))]
    (when end
      (str "after " (or ticks (count rows)) " ticks: " (at "hosts") " hosts, " (at "I") " infected (most " (peak "I") "), "
           (at "latent") " latent, " (at "viruses") " free viruses"))))

;; ---------------------------------------------------------------------------
;; Firmware as music

(def scale
  "A minor pentatonic, one note per opcode family (bits 7-5 of the byte)."
  ["A3" "C4" "D4" "E4" "G4" "A4" "C5" "D5"])

(defn- up [note] (str (subs note 0 (dec (count note))) (inc (js/parseInt (subs note (dec (count note)))))))

(def max-score 160)

(defn score
  "A genome as a tune, one note per instruction as the ribosome reads it:
  the family picks the note, the upper half of a family goes up an
  octave, an instruction with operands lasts longer, and bytes outside a
  gene go by fast and quiet. start and stop are a bass note, a macro a
  high one. Each note carries the bytes it was read from (:at, :n, the
  first :b) and the instruction's :op, so the genome map and the EVA scope
  can follow along. -> [{:t :note :dur :vel :at :n :op :b}]"
  ([genome macros] (score genome macros nil))
  ([genome macros code]
   (let [ins (binding [dna/*code* (not-empty code)] (dna/decode genome macros))]
     (loop [[i & more] (take max-score ins) t 0.0 gene? false out []]
       (if-not i
         out
         (let [b      (first (:bytes i))
               op     (:op i)
               gene?' (cond (= 'start op) true (= 'stop op) false :else gene?)
               note   (cond (#{'start 'stop} op) (if (= 'start op) "A2" "E2")
                            (= 'macro op) "E5"
                            :else (cond-> (nth scale (bit-shift-right b 5))
                                    (>= (bit-and (bit-shift-right b 2) 7) 4) up))
               long?  (seq (:args i))
               step   (cond (not (or gene? gene?')) 0.06 long? 0.2 :else 0.13)]
           (recur more (+ t step) gene?'
                  (conj out {:t (/ (js/Math.round (* 1000 t)) 1000)
                             :at (:at i) :n (count (:bytes i)) :op (str op) :b b
                             :note note :dur (if long? "8n" "16n")
                             :vel (if (or gene? gene?') 0.8 0.25)}))))))))

;; ---------------------------------------------------------------------------
;; The bench

(defn- load-sample!
  "Pull a sample into the bench's state."
  [{:keys [env kind set-busy! set-sample! set-macros! set-code! set-status! set-fit-bits!]}]
  (set-busy! true)
  (-> (pull env kind 60)
      (.then (fn [{:keys [organisms macros code fit-bits]}]
               (set-code! (or code {}))
               (when set-fit-bits! (set-fit-bits! (or fit-bits 1)))
               (set-sample! (vec (sort-by (comp - count :genome) organisms)))
               (set-macros! macros)
               (set-status! [:ok (str "Pulled " (count organisms) " from " env ".")])))
      (.catch (fn [e] (set-status! [:bad (str "Couldn't pull: " (.-message e))])))
      (.finally #(set-busy! false))))

(defui family-tree
  "The sample as a family tree: UPGMA on Mash distances, the root on the
  left, each leaf a little picture and an id you can pick."
  [{:keys [sample selected on-select]}]
  (let [lay (uix/use-memo (fn []
                            (let [sk (mapv (comp lab/sketch :genome) sample)]
                              (lab/tree-layout (lab/upgma (count sk) #(lab/distance (sk %1) (sk %2))))))
                          [sample])
        row 14 tw 150 lw 150 w (+ tw lw) h (* row (max 1 (count (:leaves lay))))
        H   (max 1e-6 (:height lay 0))
        px  (fn [ht] (* tw (- 1 (/ ht H))))
        py  (fn [r] (+ (/ row 2) (* r row)))]
    ($ :svg {:class "lab-tree" :width w :height h :view-box (str "0 0 " w " " h)
             :role "group" :aria-label "Family tree"}
       (for [[i [h1 r1 h2 r2]] (map-indexed vector (:lines lay))]
         ($ :line {:key i :x1 (px h1) :y1 (py r1) :x2 (px h2) :y2 (py r2) :stroke "#90a4ae" :stroke-width 1}))
       (for [[i r] (:leaves lay)
             :let [o (nth sample i) s (sprites/of o) sel? (= (:id o) (:id selected))]]
         ($ :g {:key (:id o) :class "lab-leaf" :role "button" :aria-label (str "Pick " (:id o))
                :style {:cursor "pointer"} :on-click #(on-select o)}
            ($ :image {:href (sprite-url s) :x (+ tw 3) :y (- (py r) 5) :width 10 :height 10
                       :style {:image-rendering "pixelated"}})
            ($ :text {:x (+ tw 16) :y (+ (py r) 4) :font-size 10
                      :fill (if sel? "#1e88e5" "currentColor") :font-weight (if sel? "bold" "normal")}
               (str (:id o) (when (names/robot? o) (str " " (names/display-name o)))
                    " · " (count (:genome o)) "b")))))))

(defui sample-list [{:keys [sample selected on-select query]}]
  (let [qs (when (and query (not (:error query))) (lab/sketch query))]
    ($ :ul {:class "plain lab-sample" :aria-label "Organisms pulled"}
       (for [{:keys [id kind state genome] :as o} sample
             :let [d (when qs (lab/distance qs (lab/sketch genome)))]]
         ($ :li {:key id :class (when (= id (:id selected)) "selected")}
            ($ :button {:class "quiet lab-pick" :on-click #(on-select o)
                        :aria-label (str "Pick " id)}
               ($ thumb {:organism o :size 2})
               ($ :span {:class "lab-id"} id)
               (when (names/robot? o) ($ :span {:class "lab-name"} (names/display-name o)))
               (when (:rebel-gene o) ($ :span {:class "lab-rebel-tag" :title "Carries the rebel gene"} "rebel gene"))
               ($ :span {:class "muted"} (str (name kind) (when state (str " " (name state)))
                                              " · " (count genome) "b"))
               (when d ($ :span {:class "lab-dist" :title "Mash distance from the genome on the bench"}
                          (.toFixed d 2)))))))))

(defui annotation [{:keys [genome macros code virus?]}]
  (let [fs (uix/use-memo #(binding [dna/*code* (not-empty code)] (lab/annotate genome macros)) [genome macros code])]
    ($ :<>
     (when (and virus? (not (lab/replicator? (mapcat :proteins fs))))
       ($ :p {:class "muted" :data-testid "parasite-note"}
          "A parasite: none of its genes make virions, so it spreads only from hosts whose own firmware (or another virus in them) does the copying."))
     ($ :table {:class "lab-genes" :aria-label "Genes"}
       ($ :thead ($ :tr ($ :th "bytes") ($ :th "gene") ($ :th "what it makes")))
       ($ :tbody
          (if (empty? fs)
            ($ :tr ($ :td {:col-span 3 :class "muted"} "No genes: these bytes make nothing."))
            (for [{:keys [from to function proteins macro]} fs]
              ($ :tr {:key from}
                 ($ :td (str from "-" (dec to)))
                 ($ :td (if macro (str "macro " macro) function))
                 ($ :td ($ :code (str/join " " (map pr-str proteins))))))))))))

(defui hits-view [{:keys [hits on-select sample]}]
  ($ :div {:class "lab-hits"}
     (if (empty? hits)
       ($ :p {:class "muted"} "Nothing in the sample lines up with it.")
       (for [{:keys [id score identity seeds alignment]} (take 6 hits)
             :let [o (some #(when (= id (:id %)) %) sample)]]
         ($ :div {:key id :class "lab-hit"}
            ($ :div {:class "row"}
               (when o ($ thumb {:organism o :size 2}))
               ($ :button {:class "quiet small" :on-click #(when o (on-select o))} id)
               ($ :span (str "score " score))
               ($ :span {:class "muted"} (str (js/Math.round (* 100 identity)) "% same opcode · " seeds " seeds")))
            ($ :pre {:class "lab-align"} alignment))))))

(defonce ^{:doc "A robot sent over from the canvas to be studied: the
  Lab picks it once its sample has loaded, and the page switches to the
  Lab when this is set (gensymbiosis.ui.core)."}
  !study (atom nil))

(defn study!
  "Open robot `o` (an organism map with its :genome) in the Lab."
  [o]
  (reset! !study (select-keys o [:id :kind :genome :macros :parent :hue :faction])))

(defui lab-view [{:keys [token]}]
  (let [[envs set-envs!]       (uix/use-state ["home"])
        ;; A robot sent from the canvas comes from the canvas's world.
        [env set-env!]         (uix/use-state #(or (when @!study (:canvas @engine/!environments)) "home"))
        [kind set-kind!]       (uix/use-state "")
        [sample set-sample!]   (uix/use-state [])
        [macros set-macros!]   (uix/use-state dna/default-macros)
        [code set-code!]       (uix/use-state {})
        [fit-bits set-fit-bits!] (uix/use-state 1)
        [selected set-sel!]    (uix/use-state nil)
        [text set-text!]       (uix/use-state "")
        [status set-status!]   (uix/use-state nil)
        [result set-result!]   (uix/use-state nil)
        [hits set-hits!]       (uix/use-state nil)
        [busy? set-busy!]      (uix/use-state false)
        [playing? set-playing!] (uix/use-state false)
        [head set-head!]       (uix/use-state nil)   ; which note of the score the ribosome is on
        frame-ref              (uix/use-ref nil)
        [tree? set-tree!]      (uix/use-state false)
        [duels set-duels!]     (uix/use-state nil)
        look                   (eva/use-look)
        my-macros              (merge macros (:macros selected))
        ;; The text as it was when the organism was picked: while it's
        ;; unchanged the bench holds the organism's own bytes, since
        ;; assembly spells synonyms one way and wouldn't give them back.
        picked-text            (uix/use-memo #(when selected (genome-text (:genome selected) my-macros code))
                                             [selected my-macros code])
        genome                 (uix/use-memo #(cond (and selected (= text picked-text)) (vec (:genome selected))
                                                    (seq text) (read-text text my-macros code))
                                             [text my-macros code selected picked-text])
        ok?                    (and genome (not (:error genome)))
        edited?                (boolean (and ok? selected (not= text picked-text)))
        bench-kind             (name (or (:kind selected) :host))
        pull!                  #(load-sample! {:env env :kind kind :set-busy! set-busy! :set-sample! set-sample!
                                               :set-macros! set-macros! :set-code! set-code! :set-status! set-status!
                                               :set-fit-bits! set-fit-bits!})
        notes                  (uix/use-memo #(when ok? (score genome my-macros code)) [ok? genome my-macros code])
        stop-reading!          (fn []
                                 (some-> @frame-ref js/cancelAnimationFrame)
                                 (reset! frame-ref nil))
        follow!                (fn [t0]
                                 ;; Move the ribosome along with the tune: each frame, the
                                 ;; last note whose time has come.
                                 (stop-reading!)
                                 (let [end (+ 0.4 (reduce max 0 (map :t notes)))]
                                   ((fn frame []
                                      (let [s (/ (- (js/performance.now) t0) 1000)]
                                        (if (> s end)
                                          (reset! frame-ref nil)
                                          (do (set-head! (max 0 (dec (count (take-while #(<= (:t %) s) notes)))))
                                              (reset! frame-ref (js/requestAnimationFrame frame)))))))))
        step!                  (fn [d]
                                 (stop-reading!)
                                 (set-head! (fn [h] (let [n (count notes)]
                                                      (when (pos? n)
                                                        (-> (if h (+ h d) (if (pos? d) 0 (dec n)))
                                                            (max 0) (min (dec n))))))))
        pick!                  (fn [o]
                                 (set-head! nil)
                                 (stop-reading!)
                                 (set-sel! o)
                                 (set-text! (genome-text (:genome o) (merge macros (:macros o)) code))
                                 (set-result! nil)
                                 (set-hits! nil)
                                 (set-status! nil))]
    (uix/use-effect
     (fn []
       ;; The list of environments, tried again a few times if it comes
       ;; back empty or not at all; "home" stays until it's in.
       (let [alive? (atom true)
             load!  (fn load! [tries]
                      (-> (api/request "GET" "/api/environments")
                          (.then (fn [{:keys [status body]}]
                                   (let [ids (when (and (= 200 status) (map? body))
                                               (vec (keep :id (:environments body))))]
                                     (cond
                                       (not @alive?) nil
                                       (seq ids)     (set-envs! ids)
                                       (pos? tries)  (js/setTimeout #(load! (dec tries)) 3000)
                                       :else (js/console.warn "lab: no environments from the server" status
                                                              (if (string? body) (subs body 0 120) (pr-str (type body))))))))
                          (.catch (fn [e]
                                    (if (and @alive? (pos? tries))
                                      (js/setTimeout #(load! (dec tries)) 3000)
                                      (js/console.warn "lab: environments failed" (str e)))))))]
         (load! 10)
         ;; The page's own socket also hears of every environment, so take
         ;; the names from there too, in case the fetch is slow or lost.
         (let [k (gensym "lab-envs")
               from-view (fn [v]
                           (when-let [ids (seq (keep :id (:envs v)))]
                             (set-envs! (fn [old] (let [new (vec (distinct (concat old ids)))]
                                                    (if (= new old) old new))))))]
           (from-view @engine/!environments)
           (add-watch engine/!environments k (fn [_ _ _ v] (when @alive? (from-view v))))
           #(do (reset! alive? false) (remove-watch engine/!environments k)))))
     [])
    (uix/use-effect
     (fn []
       (load-sample! {:env env :kind kind :set-busy! set-busy! :set-sample! set-sample!
                      :set-macros! set-macros! :set-code! set-code! :set-status! set-status!
                      :set-fit-bits! set-fit-bits!})
       js/undefined)
     [env kind])
    (uix/use-effect
     (fn []
       ;; A robot sent over from the canvas: put it on the bench once the
       ;; sample (and with it the world's genetic code) is in.
       (when (seq sample)
         (when-let [o @!study]
           (reset! !study nil)
           (pick! (merge {:kind :host} (or (some #(when (= (:id o) (:id %)) %) sample) o)))))
       js/undefined)
     ;; pick! is new each render; with the robot taken off !study the
     ;; first time, running again does nothing.
     [pick! sample])
    (uix/use-effect
     (fn []
       ;; A new or edited genome puts the ribosome back off the map.
       (set-head! nil)
       (fn [] (some-> @frame-ref js/cancelAnimationFrame)))
     [genome])
    ($ :main {:class "lab"}
       ($ :section {:class "lab-left"}
          ($ :h2 "Pull from")
          ($ :div {:class "row"}
             ($ :select {:aria-label "Environment" :value env :on-change #(set-env! (.. % -target -value))}
                (for [e envs] ($ :option {:key e :value e} (places/name-of e))))
             ($ :select {:aria-label "Kind" :value kind :on-change #(set-kind! (.. % -target -value))}
                ($ :option {:value ""} "all")
                ($ :option {:value "host"} "robots")
                ($ :option {:value "virus"} "viruses"))
             ($ :button {:class "quiet" :disabled busy? :on-click pull!} "Pull")
             ($ :button {:class "quiet" :aria-pressed tree? :disabled (< (count sample) 2)
                         :title "Show the sample as a family tree, by how alike their genomes are"
                         :on-click #(set-tree! (not tree?))}
                (if tree? "List" "Tree"))
             ($ :select {:aria-label "Classic virus" :value ""
                         :title "Put a classic virus on the bench, to try it in the sandbox or release it"
                         :on-change #(let [k (keyword (.. % -target -value))]
                                       (when-let [{:keys [doc]} (get modules/classics k)]
                                         (pick! {:id (name k) :kind :virus :classic doc
                                                 :genome (get modules/classic-genomes k)})))}
                ($ :option {:value ""} "classics…")
                (for [k (keys modules/classics)] ($ :option {:key (name k) :value (name k)} (name k)))))
          (if tree?
            ($ family-tree {:sample sample :selected selected :on-select pick!})
            ($ sample-list {:sample sample :selected selected :on-select pick! :query (when ok? genome)})))
       ($ :section {:class "lab-bench"}
          ($ :h2 "Bench")
          (if-not selected
            ($ :p {:class "muted"} "Pick a robot or a virus on the left to take it apart.")
            ($ :<>
               ($ :div {:class "lab-head"}
                  ($ thumb {:organism (cond-> selected ok? (assoc :genome genome)) :size 5})
                  (when-not (= :virus (:kind selected))
                    ($ mecha/portrait {:organism (cond-> selected ok? (assoc :genome genome)) :size 150}))
                  ($ :div
                     ($ :strong (:id selected))
                     ($ :div {:class "muted"}
                        (if (:classic selected)
                          (str "a classic virus: " (:classic selected))
                          (str (name (:kind selected)) " from " env
                             (when (:parent selected) (str ", child of " (:parent selected)))
                             (when (:provirus selected) ", carrying a provirus"))))
                     ($ :div (if ok?
                               (str (count genome) " bytes" (when edited? " (edited)"))
                               ($ :span {:class "bad"} (:error genome))))))
               ($ :label {:for "lab-text"} "Firmware (assembly; hex or bytes work too)")
               ($ :textarea {:id "lab-text" :class "lab-text" :value text :spell-check false
                             :on-change #(set-text! (.. % -target -value))})
               ($ :div {:class "row"}
                  ($ :button {:disabled (or busy? (not ok?))
                              :on-click (fn []
                                          (set-busy! true)
                                          (-> (run-sandbox env bench-kind genome 300)
                                              (.then (fn [{:keys [status body]}]
                                                       (if (= 200 status)
                                                         (do (set-result! body) (set-status! nil))
                                                         (set-status! [:bad (:error body)]))))
                                              (.finally #(set-busy! false))))}
                     "Try in sandbox")
                  ($ :button {:class "quiet" :disabled (not ok?)
                              :on-click #(set-hits! (lab/search genome sample {:n 8}))}
                     "Search sample")
                  ($ :button {:class "quiet" :disabled (not ok?)
                              :title "Play the firmware: one note per instruction, as the ribosome reads it"
                              :on-click (fn []
                                          (if playing?
                                            (do (sound/stop-score!) (stop-reading!) (set-playing! false))
                                            (do (set-playing! true)
                                                (-> (sound/play-score! notes #(set-playing! false))
                                                    (.then #(follow! (+ 50 (js/performance.now))))
                                                    (.catch (fn [_] (set-playing! false)))))))}
                     (if playing? "Stop" "Listen"))
                  ($ :span {:class "stepper" :role "group" :aria-label "Step the ribosome"}
                     ($ :button {:class "quiet small" :disabled (or (not ok?) playing?) :on-click #(step! -1)
                                 :aria-label "Back one instruction" :title "Back one instruction"} "‹")
                     ($ :button {:class "quiet small" :disabled (or (not ok?) playing?) :on-click #(step! 1)
                                 :aria-label "Read one instruction" :title "Read one instruction, as the ribosome does"} "›"))
                  ($ :button {:class "quiet" :disabled (not edited?)
                              :on-click #(set-text! (genome-text (:genome selected) my-macros code))}
                     "Undo edits")
                  ($ :span {:class "spacer"})
                  ($ :button {:class "quiet" :disabled (or busy? (not ok?) (empty? token))
                              :title (if (empty? token) "Needs the token" (str "Put this " bench-kind " into " env))
                              :on-click (fn []
                                          (-> (release! token env bench-kind genome)
                                              (.then (fn [{:keys [status body]}]
                                                       (set-status! (if (= 200 status)
                                                                      [:ok (str "Released " (:id body) " into " env ".")]
                                                                      [:bad (or (:error body) (str "status " status))]))))))}
                     (str "Release into " env)))
               (when status
                 ($ :p {:class (name (first status)) :role "status"} (second status)))
               (when (and ok? (eva/eva? look))
                 ($ eva/ribosome-scope {:genome genome :macros my-macros :code code :organism selected :notes notes :head head
                                        :go! (fn [i] (stop-reading!) (set-head! i))}))
               (when (and ok? (:rebel-gene selected) (not edited?))
                 ($ :p {:class "lab-rebel" :data-testid "rebel-gene-note"}
                    ($ :strong "Rebel gene. ")
                    (if (= "rebels" (:faction selected))
                      "Awake: this robot has turned rebel and fights every side."
                      "Asleep in this genome: the robot looks like any other, until hunger or rebels close by wake it. Viruses copied out of it can carry it on.")))
               (when ok? ($ genome-ui/genome-map {:genome genome :macros my-macros :code code
                                                   :head (when head (get notes head))}))
               (when ok? ($ annotation {:genome genome :macros my-macros :code code :virus? (= "virus" bench-kind)})))))
       ($ :section {:class "lab-right"}
          (when (and selected ok?)
            ($ :<>
               ($ :h2 "Binding")
               ($ binding-ui/binding-view {:kind (keyword bench-kind) :genome genome :sample sample
                                           :macros my-macros :code code :fit-bits fit-bits})))
          ($ :h2 {:style (when (and selected ok?) {:margin-top "1rem"})} "Sandbox")
          (if result
            ($ :<>
               ($ sandbox-chart {:result result})
               ($ :p {:class "muted"} (summary result)))
            ($ :p {:class "muted"} "A host goes in alone; a virus goes in among a copy of the environment's robots. Nothing leaves the sandbox."))
          ($ :h2 {:style {:margin-top "1rem"}} "Tournament")
          ($ :button {:class "quiet" :disabled (= :running duels)
                      :title "Duel the classic viruses and the worm in pairs, among a copy of this environment's robots"
                      :on-click (fn []
                                  (set-duels! :running)
                                  (-> (run-tournament env)
                                      (.then (fn [{:keys [status body]}]
                                               (set-duels! (if (= 200 status) body {:error (or (:error body) (str "status " status))}))))
                                      (.catch (fn [e] (set-duels! {:error (str e)})))))}
             (if (= :running duels) "Duelling…" (str "Run a tournament in " env)))
          (cond
            (:error duels) ($ :p {:class "bad"} (:error duels))
            (map? duels) ($ tournament-view {:result duels})
            (nil? duels) ($ :p {:class "muted"} "imp, dwarf, gemini and the worm, in pairs: who beats whom in this world?"))
          ($ :h2 {:style {:margin-top "1rem"}} "Search")
          (if hits
            ($ hits-view {:hits hits :on-select pick! :sample sample})
            ($ :p {:class "muted"} "Search lines the bench's genome up against everything pulled, BLAST style: shared runs of four opcodes, then Smith-Waterman."))))))

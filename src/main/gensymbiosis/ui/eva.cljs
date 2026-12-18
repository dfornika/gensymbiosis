(ns gensymbiosis.ui.eva
  "The EVA look for the Lab and the Monitor: a few EVA-UI components
  (vendor/eva-ui, MIT) and a skin that recolours the panels in its tokens.
  The canvas and its sprites stay pixel art; only the Lab and Monitor
  change. The look is the player's to pick, and kept in localStorage.

  The ribosome scope reads a genome the way the Lab's stepper does: a trace
  with one step per byte, as high as the byte, coloured by what the
  ribosome is reading (the robot's own genes, the bytes between them, or
  bytes a virus wrote in), and a marker on the byte under the stepper's
  cursor, named by its opcode. When the virus's bytes broke a gene, the
  scope flashes KNOCKOUT."
  (:require ["eva-ui" :as eva-ui]
            [gensymbiosis.life.dna :as dna]
            [uix.core :as uix :refer [defui $]]))

;; ---------------------------------------------------------------------------
;; The look

(def looks
  "[id label]: pixel is the page's own look; the rest are EVA-UI's themes."
  [["pixel" "Pixel"] ["original" "EVA"] ["modern" "EVA modern"] ["mono" "EVA mono"]])

(def look-key "gensymbiosis-look")

(defonce !look
  (atom (let [v (try (.getItem js/localStorage look-key) (catch :default _ nil))]
          (if (some #(= v (first %)) looks) v "original"))))

(defn eva? [look] (not= "pixel" look))

(def fonts-href
  (str "https://fonts.googleapis.com/css2?family=Archivo:wdth,wght@100..125,400..700"
       "&family=Barlow+Condensed:wght@500;700&family=Courier+Prime:wght@400;700"
       "&family=Geist+Mono:wght@400..700&family=Geist:wght@400..700&family=League+Gothic"
       "&family=Newsreader:wght@600;700&family=Share+Tech+Mono&family=Shippori+Mincho+B1:wght@800"
       "&display=swap"))

(defn- ensure-styles!
  "EVA-UI's stylesheet, our skin and the fonts, added to the page the first
  time someone picks the EVA look, so the pixel look loads none of them."
  []
  (when-not (js/document.getElementById "eva-styles")
    (doseq [[id href] [["eva-fonts" fonts-href]
                       ["eva-styles" "/ui/eva/eva-ui.css"]
                       ["eva-skin" "/ui/eva/skin.css"]]]
      (let [l (js/document.createElement "link")]
        (set! (.-id l) id)
        (set! (.-rel l) "stylesheet")
        (set! (.-href l) href)
        (.appendChild js/document.head l)))))

(defn set-look! [v]
  (try (.setItem js/localStorage look-key v) (catch :default _ nil))
  (reset! !look v))

(defn use-look []
  (let [[look set-look-state!] (uix/use-state @!look)]
    (uix/use-effect
     (fn []
       (let [k (gensym "look")]
         (set-look-state! @!look)
         (add-watch !look k (fn [_ _ _ v] (set-look-state! v)))
         #(remove-watch !look k)))
     [])
    look))

(defui look-switch []
  (let [look (use-look)]
    ($ :label {:class "look-switch"}
       ($ :span "Look")
       ($ :select {:aria-label "Look of the Lab and Monitor" :value look
                   :on-change #(set-look! (.. % -target -value))}
          (for [[v label] looks] ($ :option {:key v :value v} label))))))

(defui frame
  "The Lab or the Monitor, in the EVA look when it's picked."
  [{:keys [children]}]
  (let [look (use-look)]
    (uix/use-effect #(when (eva? look) (ensure-styles!)) [look])
    (if (eva? look)
      ($ eva-ui/EvaShell {:theme look :post-processing false :class-name "gs-eva"}
         children)
      children)))

(defui frame-always
  "A screen that is always in an EVA look (the Galaxy's charts are
  EVA-UI's): the picked one, or the original when the page's own pixel
  look is picked."
  [{:keys [children]}]
  (let [look (use-look)
        theme (if (eva? look) look "original")]
    (uix/use-effect #(ensure-styles!) [])
    ($ eva-ui/EvaShell {:theme theme :post-processing false :class-name "gs-eva"}
       children)))

(defui stat-tile [props] ($ eva-ui/EvaStatTile props))
(defui status-plate [props] ($ eva-ui/EvaStatusPlate props))

;; ---------------------------------------------------------------------------
;; Reading a genome

(defn insert-span
  "[from to): the bytes the virus infecting `o` wrote into its genome, or
  nil. Where it went in (:at) is right for the robot it went into; a child
  carries the bytes too, maybe moved, so look for them where :at is wrong."
  [o]
  (let [{:keys [at len genes]} (:infection o)
        g     (vec (:genome o))
        n     (count g)
        genes (when (seq genes) (vec genes))
        len   (or len (count genes))
        fits? (and (int? at) (pos? len) (<= 0 at) (<= (+ at len) n)
                   (or (nil? genes) (= genes (subvec g at (+ at len)))))]
    (cond
      fits? [at (+ at len)]
      genes (when-let [i (dna/find-segment g genes)] [i (+ i (count genes))]))))

(defn knockout
  "When the insert [from to) sits inside one of the genes of the genome as
  it was before, the gene it broke: {:gene [a b] :weapon? bool}. nil when
  the virus went in between genes."
  [genome macros [from to]]
  (let [g      (vec genome)
        before (into (subvec g 0 from) (subvec g to))]
    (some (fn [[a b]]
            (when (< a from b)
              {:gene [a b]
               :weapon? (boolean (some #(and (seq? %) (= 'part (first %)) (#{:dish :arm} (second %)))
                                       (dna/proteins (subvec before a b) macros)))}))
          (dna/orfs before macros))))

(defn region
  "What byte `i` of a genome is: :virus (written in by the virus, `span`),
  :own (in one of the `genes`) or :between."
  [i genes span]
  (let [in? (fn [[x y]] (and (<= x i) (< i y)))]
    (cond (and span (in? span)) :virus
          (some in? genes)      :own
          :else                 :between)))

(defn reading
  "What the scope shows with the ribosome on `note` (from the Lab's score):
  {:where :own|:between|:virus :op :at}."
  [note genes span]
  (let [{:keys [at op]} note]
    {:where (region at genes span) :op op :at at}))

(def trace-bytes "How many bytes the scope shows at once." 32)

(defn trace-window
  "The first byte the scope shows, for a genome of `n` bytes with the
  ribosome on byte `at` (or nil): the marker stays a little left of the
  middle, and the window stays inside the genome."
  [n at]
  (max 0 (min (- n trace-bytes) (- (or at 0) 12))))

(defn trace-runs
  "The trace of bytes [from from+trace-bytes) of `genome` as runs of one
  region: [[region [[i byte] ...]] ...]."
  [genome genes span from]
  (let [g (vec genome)]
    (->> (range from (min (count g) (+ from trace-bytes)))
         (map (fn [i] [(region i genes span) [i (nth g i)]]))
         (partition-by first)
         (mapv (fn [run] [(ffirst run) (mapv second run)])))))

(def ^:private region-colour
  {:own "var(--eu-mint, #3ce08a)" :between "var(--eu-muted, #998)" :virus "var(--eu-alert, #e31c18)"})

(defui byte-trace
  "One step per byte the ribosome reads, as high as the byte; the marker
  is the byte under the cursor."
  [{:keys [genome genes span at op]}]
  (let [n     (count genome)
        from  (trace-window n at)
        w 640 h 96 top 10 cell (/ w trace-bytes)
        y     (fn [b] (+ top (* (- 1 (/ b 255)) (- h top 22))))
        hex   (fn [b] (let [x (.toString b 16)] (if (< b 16) (str "0" x) x)))
        marker (when at (* cell (- at from)))]
    ($ :svg {:class "eva-trace" :viewBox (str "0 0 " w " " h) :preserveAspectRatio "none"
             :role "img" :aria-label "The bytes the ribosome reads, one step each"}
       (for [k (range 0 (inc trace-bytes) 4)]
         ($ :line {:key k :x1 (* k cell) :x2 (* k cell) :y1 top :y2 (- h 20) :class "eva-trace-grid"}))
       (when marker
         ($ :rect {:class "eva-trace-marker" :x 0 :y 0 :width cell :height (- h 18)
                   :style {:transform (str "translateX(" marker "px)")}}))
       (for [[i [where steps]] (map-indexed vector (trace-runs genome genes span from))]
         ($ :path {:key i :fill "none" :stroke (region-colour where) :stroke-width 2.5
                   :d (apply str (map-indexed (fn [j [k b]]
                                                (str (if (zero? j) "M" "L") (* cell (- k from)) " " (y b)
                                                     " H" (* cell (inc (- k from)))))
                                              steps))}))
       (for [i (range from (min n (+ from trace-bytes)))]
         ($ :text {:key i :x (* cell (+ 0.5 (- i from))) :y (- h 5) :text-anchor "middle"
                   :class (str "eva-trace-hex" (when (= i at) " on"))}
            (hex (nth genome i))))
       (when (and marker op)
         ($ :text {:x (min (- w 4) (max 4 (+ marker (/ cell 2)))) :y 9 :text-anchor "middle" :class "eva-trace-op"}
            (str op))))))

(defui ribosome-scope
  "The ribosome as a scope, for the bench in the EVA look. `notes` and
  `head` are the Lab's tune and where the stepper is; `go!` moves it."
  [{:keys [genome macros code organism notes head go!]}]
  (let [span   (uix/use-memo #(insert-span organism) [organism])
        ;; Only for the organism's own bytes: an edited genome has moved them.
        span   (when (and span (= (vec genome) (vec (:genome organism)))) span)
        ko     (uix/use-memo #(when span (binding [dna/*code* (not-empty code)] (knockout genome macros span)))
                             [genome macros code span])
        genes  (uix/use-memo #(binding [dna/*code* (not-empty code)] (dna/orfs genome macros)) [genome macros code])
        note   (when head (get notes head))
        r      (when note (reading note genes span))
        inside (= :virus (:where r))
        [flash set-flash!] (uix/use-state false)
        where  (:where r)
        done!  (uix/use-callback #(set-flash! false) [])
        jump   (when span (first (keep-indexed (fn [i n] (when (>= (:at n) (first span)) i)) notes)))]
    (uix/use-effect
     (fn []
       ;; Into the virus's bytes, where they broke a gene: the alarm.
       (when (and inside ko) (set-flash! true))
       js/undefined)
     [inside ko])
    ($ :div {:class "eva-scope"}
       ($ :div {:class "eva-scope-stage" :data-testid "ribosome-scope"}
          ($ :div {:class "eva-scope-head"}
             ($ :span {:class "eva-scope-title"} "RIBOSOME")
             ($ :span {:class "eva-scope-sub"}
                (if note
                  (str "リボソーム · instruction " (inc head) " of " (count notes))
                  "リボソーム · step or listen to read the genome"))
             ($ :span {:class (str "eva-scope-readout" (when where (str " " (name where))))}
                ($ :small "OPCODE ") ($ :b (or (some-> (:op r) str) "—")) ($ :small (if r (str " @" (:at r)) ""))))
          ($ byte-trace {:genome (vec genome) :genes genes :span span :at (:at r) :op (:op r)})
          ($ :div {:class "eva-scope-key"} "one step per byte, as high as the byte · "
             ($ :span {:class "own"} "own gene") " · " ($ :span {:class "between"} "between genes") " · "
             ($ :span {:class "virus"} "viral code"))
          ($ eva-ui/EvaAlertFlash
             (clj->js {:open flash :contained true :variant "emergency"
                       :word "KNOCKOUT" :jp "遺伝子破壊"
                       :tag (if (:weapon? ko) "WEAPON GENE" "GENE")
                       :duration 2600 :onDone done!})))
       ($ :div {:class "eva-scope-row"}
          ($ eva-ui/EvaStatusPlate
             (clj->js (case (:where r)
                        :virus   {:tone "alert" :label "VIRAL CODE" :labelJp "ウイルス"}
                        :own     {:tone "ok" :label "OWN GENE" :labelJp "自己"}
                        :between {:tone "warn" :label "BETWEEN GENES" :labelJp "非コード"}
                        {:tone "neutral" :label "STANDBY" :labelJp "待機"})))
          (when span
            ($ eva-ui/EvaStatTile
               (clj->js {:label "INSERT" :value (str (- (second span) (first span)))
                         :unit "bytes" :caption (cond (:weapon? ko) "broke a weapon gene"
                                                      ko "broke a gene"
                                                      :else "between genes")
                         :tone (if ko "alert" "warn")})))
          (when span
            ($ :button {:class "quiet small" :disabled (nil? jump)
                        :title (if jump "Put the ribosome on the first byte the virus wrote in"
                                   "The virus's bytes are past the end of the tune")
                        :on-click #(go! jump)}
               "Go to the virus"))))))

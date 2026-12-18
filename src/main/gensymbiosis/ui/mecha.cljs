(ns gensymbiosis.ui.mecha
  "A robot's mecha portrait (gensymbiosis.life.mecha) as an SVG: thick
  dark outlines, flat cel-shaded armour, and glowing eyes and lights."
  (:require [cljs.reader :as reader]
            [clojure.string :as str]
            [gensymbiosis.life.mecha :as mecha]
            [gensymbiosis.life.places :as places]
            [uix.core :as uix :refer [defui $]]))

(defui portrait
  "Organism `organism` ({:genome :hue :faction :state ...}) drawn as a
  mecha, `size` pixels tall."
  [{:keys [organism size]}]
  (let [{:keys [genome hue faction state provirus]} organism
        m    (uix/use-memo #(mecha/of {:genome genome :hue hue :faction faction :state state :provirus provirus})
                           [genome hue faction state provirus])
        glow (str "mecha-glow-" (js/Math.abs (hash [genome hue faction state])))
        line (:outline (:colours m))
        size (or size 220)]
    ($ :svg {:class "mecha-portrait" :viewBox (str "-6 -4 " (+ 12 (:w m)) " " (+ 8 (:h m)))
             :width (* size (/ (+ 12 (:w m)) (+ 8 (:h m)))) :height size
             :role "img" :aria-label "Its mecha, drawn from its genes" :data-testid "mecha-portrait"
             :data-head (name (:head (:plan m))) :data-stance (name (:stance (:plan m)))}
       ($ :defs
          ($ :filter {:id glow :x "-60%" :y "-60%" :width "220%" :height "220%"}
             ($ :feGaussianBlur {:stdDeviation 1.6 :result "b"})
             ($ :feMerge ($ :feMergeNode {:in "b"}) ($ :feMergeNode {:in "SourceGraphic"}))))
       ($ :g {:stroke line :stroke-width 2.2 :stroke-linejoin "round"}
          (for [[i {:keys [d circle fill] :as s}] (map-indexed vector (:shapes m))
                :let [glow? (:glow s)
                      props (cond-> {:key i :fill fill}
                              glow? (assoc :filter (str "url(#" glow ")") :stroke-width 1.2))]]
            (if circle
              (let [[x y r] circle] ($ :circle (assoc props :cx x :cy y :r r)))
              ($ :path (assoc props :d d))))))))

;; ---------------------------------------------------------------------------
;; For the screenshots: a row of portraits as plain markup.

(defn- esc [s] (str/escape (str s) {\< "&lt;" \> "&gt;" \& "&amp;" \" "&quot;" \' "&#39;"}))

(defn svg-markup
  "Organism `o` as a mecha, as SVG text `size` pixels tall."
  [o size]
  (let [m    (mecha/of o)
        line (:outline (:colours m))
        vw   (+ 12 (:w m)) vh (+ 8 (:h m))]
    (str "<svg xmlns='http://www.w3.org/2000/svg' viewBox='-6 -4 " vw " " vh "' height='" size "' width='"
         (js/Math.round (* size (/ vw vh))) "'><defs><filter id='g' x='-60%' y='-60%' width='220%' height='220%'>"
         "<feGaussianBlur stdDeviation='1.6' result='b'/><feMerge><feMergeNode in='b'/><feMergeNode in='SourceGraphic'/></feMerge></filter></defs>"
         "<g stroke='" line "' stroke-width='2.2' stroke-linejoin='round'>"
         (apply str (for [{:keys [d circle fill glow]} (:shapes m)
                          :let [extra (if glow " filter='url(#g)' stroke-width='1.2'" "")]]
                      (if circle
                        (let [[x y r] circle] (str "<circle cx='" x "' cy='" y "' r='" r "' fill='" fill "'" extra "/>"))
                        (str "<path d='" d "' fill='" fill "'" extra "/>"))))
         "</g></svg>")))

(defn- card-markup [o label]
  (str "<figure><div class='pic'>" (svg-markup o 220) "</div><figcaption><b>" (esc label) "</b><br>"
       (esc (str (:id o) " · " (places/name-of (:faction o)) " · " (count (:genome o)) " bytes")) "</figcaption></figure>"))

(defn ^:export lineup
  "For the screenshots: a page of mecha portraits from environment `env`,
  a parent and its child first, then a few others. A promise of HTML."
  [env]
  (let [get-edn (fn [url] (-> (js/fetch url) (.then (fn [^js r] (.json r))) (.then (fn [^js j] (reader/read-string (.-edn j))))))]
    (-> (get-edn (str "/api/lab/organisms?env=" env "&kind=host&n=200"))
        (.then (fn [{:keys [organisms]}]
                 (let [hosts  (filter #(seq (:genome %)) organisms)
                       by-id  (into {} (map (juxt :id identity)) hosts)
                       kid    (or (some #(when (by-id (:parent %)) %) hosts) (first (filter :parent hosts)))]
                   (-> (if (and kid (not (by-id (:parent kid))))
                         (-> (get-edn (str "/api/lab/organism?env=" env "&id=" (:parent kid)))
                             (.catch (fn [_] nil)))
                         (js/Promise.resolve (some-> kid :parent by-id)))
                       (.then (fn [parent]
                                (let [others (take (if parent 4 5) (remove #(#{(:id kid) (:id parent)} (:id %)) hosts))
                                      cards  (concat (when (and parent kid)
                                                       [(card-markup parent "parent") (card-markup kid "its child")])
                                                     (map #(card-markup % "") others))]
                                  (str "<html><head><style>"
                                       "body{margin:0;background:#07050b;color:#f4e8dc;font:13px ui-monospace,monospace}"
                                       "main{display:flex;flex-wrap:wrap;gap:14px;padding:16px}"
                                       "figure{margin:0;padding:10px;border:1px solid rgba(240,135,36,.45);"
                                       "background:radial-gradient(ellipse at 50% 60%,#1d1426,#07050b 70%)}"
                                       "figure:nth-child(-n+2){border-color:#f08724}"
                                       "figcaption{margin-top:6px;text-align:center}b{color:#f08724;text-transform:uppercase}"
                                       "</style></head><body><main>" (apply str cards) "</main></body></html>")))))))))))

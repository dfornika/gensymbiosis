(ns gensymbiosis.ui.page.examples
  "Server code to start from, in the code view's server tab. Each runs on
  the server (real eval, so only with the token) in
  gensymbiosis.playground, where (help) lists the helpers.")

(def examples
  [{:title "What's on the server"
    :code ";; Every helper you can call here, with what it does.
(help)"}

   {:title "The server paints the page"
    :code ";; A quoted form is data. The server sends it to every open page,
;; and each page evaluates it in its own program.
(page-eval! '(page/set-setting! :hue 330))"}

   {:title "A heartbeat"
    :code ";; Every 700 ms the server sends every page a new hue.
;; (stop! :heartbeat) stops it, and so does Reset.
(every! :heartbeat 700
  (fn [] (page-eval! (list 'page/set-setting! :hue (rand-int 360)))))"}

   {:title "Drift: the server rewrites the page's code"
    :code ";; Every 1.5 s the server nudges one number in the palette cell and
;; shares the result with every page. If a nudge breaks the cell, the page
;; keeps running the last version that worked. Watch the palette tab.
(every! :drift 1500
  (fn [] (set-cell! \"palette\" (nudge (cell \"palette\")))))"}

   {:title "Echo: a feedback loop"
    :code ";; The page reports how many motes it has. The server answers by
;; setting the Motes slider a little higher, wrapping round at 300, and
;; the page reports again. Round and round.
(on-report!
  (fn [{:keys [motes]}]
    (page-eval! (list 'page/set-setting! :count (mod (+ motes 40) 300)))))

(page-eval!
  '(page/every! :echo 1
     (fn [] (page/report! {:motes (count (motes (page/db)))}))))"}

   {:title "Possession: the server takes over draw"
    :code ";; Pushed code can define the page's hooks too. This draw lasts
;; until the program next loads (Apply, Reset, or a shared change).
(page-eval!
  '(defn draw [db {:keys [width height t]}]
     (for [i (range 60)
           :let [a (+ t (* i 0.3))]]
       {:shape :circle
        :x (+ (/ width 2) (* 0.35 width (Math/cos a)))
        :y (+ (/ height 2) (* 0.3 height (Math/sin (* 2 a))))
        :r 6 :color (hsl (* i 6) 0.8 0.6) :alpha 0.8})))"}

   {:title "Ouroboros: the page sends its own code"
    :code ";; The page builds a form out of its own draw cell and sends it here.
;; The server evaluates it: nudge one number, share the result as every
;; page's new draw. Each turn starts from the last.
(page-eval!
  '(page/every! :ouroboros 2
     (fn []
       (page/send! (list 'set-cell! \"draw\" (list 'nudge (page/cell \"draw\")))))))"}])

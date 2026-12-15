(ns gensymbiosis.ui.page.sound
  "Notes from the program, played with Tone.js. Browsers only allow sound
  after a click, so it starts off and the Sound button turns it on."
  (:require ["tone" :as Tone]))

(defonce !synth (atom nil))

;; Notes played in the last half second, so a hundred bounces in one frame
;; come out as a few notes rather than a wall of noise.
(defonce !recent (atom []))

(def max-notes-per-half-second 6)

(defn on? [] (some? @!synth))

(defn start!
  "Turn sound on. Must be called from a click handler."
  []
  (-> (Tone/start)
      (.then (fn []
               (when-not @!synth
                 (let [^js reverb (.toDestination (new Tone/Reverb #js {:decay 4 :wet 0.35}))
                       ^js synth  (new Tone/PolySynth Tone/Synth
                                                   #js {:oscillator #js {:type "triangle"}
                                                        :envelope   #js {:attack 0.01 :decay 0.2
                                                                         :sustain 0.1 :release 1.2}})]
                   (set! (.. synth -volume -value) -14)
                   (.connect synth reverb)
                   (reset! !synth synth)))))))

(defn stop! []
  (when-let [^js synth @!synth]
    (.dispose synth)
    (reset! !synth nil)))

(defn play!
  "Play some of `notes` (names like \"C4\"), if sound is on."
  [notes]
  (when-let [^js synth @!synth]
    (let [now    (.now js/performance)
          recent (filterv #(> % (- now 500)) @!recent)
          room   (max 0 (- max-notes-per-half-second (count recent)))
          notes  (take room (distinct (filter string? notes)))]
      (reset! !recent (into recent (repeat (count notes) now)))
      (doseq [n notes]
        (try
          (.triggerAttackRelease synth n "16n")
          (catch :default _ nil))))))

(ns gensymbiosis.ui.page.sound
  "The canvas's sounds, played with Tone.js: the battle's sound effects
  (laser zaps, wrecks going up, a robot's chirp now and then, a cough from
  a sick one) and a few chords for what the world does (gensymbiosis.ui.
  page.cues). Browsers only allow sound after a click, so it starts off
  and the Sound button turns it on.

  Each kind of effect has a budget a second (`budgets`), so a big battle
  is a crackle of zaps and the odd boom, not a wall of noise."
  (:require ["tone" :as Tone]))

(defonce !synth (atom nil))

;; The effects' instruments, by name (see `voices`).
(defonce !voices (atom {}))

(defn- voices
  "The instruments for the effects, quiet, through `reverb`."
  [^js reverb]
  (let [out    (doto (new Tone/Volume -10) (.connect reverb))
        ;; Lasers: a bright saw that falls in pitch, a few at a time.
        zap    (doto (new Tone/PolySynth Tone/Synth
                          #js {:oscillator #js {:type "sawtooth"}
                               :envelope   #js {:attack 0.002 :decay 0.09 :sustain 0 :release 0.05}})
                 (-> .-volume .-value (set! -22)) (.connect out))
        ;; Wrecks: a thump and a burst of noise.
        thump  (doto (new Tone/MembraneSynth #js {:pitchDecay 0.08 :octaves 5
                                                  :envelope #js {:attack 0.001 :decay 0.4 :sustain 0 :release 0.2}})
                 (-> .-volume .-value (set! -14)) (.connect out))
        burst  (doto (new Tone/NoiseSynth #js {:noise #js {:type "brown"}
                                               :envelope #js {:attack 0.002 :decay 0.35 :sustain 0 :release 0.1}})
                 (-> .-volume .-value (set! -16)) (.connect out))
        ;; Chirps: a little sine that slides up.
        chirp  (doto (new Tone/Synth #js {:oscillator #js {:type "sine"} :portamento 0.04
                                          :envelope #js {:attack 0.005 :decay 0.08 :sustain 0.2 :release 0.06}})
                 (-> .-volume .-value (set! -20)) (.connect out))
        ;; Coughs: pink noise through a narrow filter, in two short bursts.
        filter (doto (new Tone/Filter 900 "bandpass") (-> .-Q .-value (set! 3)) (.connect out))
        cough  (doto (new Tone/NoiseSynth #js {:noise #js {:type "pink"}
                                               :envelope #js {:attack 0.005 :decay 0.09 :sustain 0 :release 0.03}})
                 (-> .-volume .-value (set! -12)) (.connect filter))]
    {:out out :zap zap :thump thump :burst burst :chirp chirp :filter filter :cough cough}))

(def budgets
  "The most of each effect a second."
  {:zap 5 :boom 2 :chirp 0.4 :cough 0.25 :tick 8})

;; When each effect last played: {kind [times in the last second]}.
(defonce !played (atom {}))

(defn allowed?
  "May an effect of `kind` play at `now` (ms), given what `played`
  already? A budget under 1 means one every 1/budget seconds."
  [played kind now]
  (let [b      (get budgets kind 1)
        window (if (< b 1) (/ 1000 b) 1000)
        recent (filter #(> % (- now window)) (get played kind))]
    (< (count recent) (max 1 b))))

(defn- note-played! [kind now]
  (swap! !played update kind (fn [ts] (conj (vec (take-last 8 ts)) now))))

(defn- play-effect! [^js v kind]
  (let [t (+ (Tone/now) 0.01)
        {:keys [^js zap ^js thump ^js burst ^js chirp ^js cough]} v]
    (case kind
      :zap   (let [hi (+ 1400 (rand-int 900))]
               ;; A quick fall from hi: two notes, the second taking over.
               (.triggerAttackRelease zap hi 0.05 t 0.7)
               (.triggerAttackRelease zap (* 0.35 hi) 0.06 (+ t 0.03) 0.5))
      :boom  (do (.triggerAttackRelease thump (+ 40 (rand-int 25)) 0.3 t)
                 (.triggerAttackRelease burst 0.25 t 0.8))
      :chirp (let [f (+ 900 (rand-int 900))]
               (.triggerAttackRelease chirp f 0.05 t 0.6)
               (.setValueAtTime (.-frequency chirp) (* 1.6 f) (+ t 0.05))
               (when (< (rand) 0.5)
                 (.triggerAttackRelease chirp (* 1.25 f) 0.05 (+ t 0.12) 0.5)))
      :tick  (.triggerAttackRelease chirp 2400 0.015 t 0.25)
      :cough (do (.triggerAttackRelease cough 0.07 t 0.9)
                 (.triggerAttackRelease cough 0.09 (+ t 0.16) 1.0))
      nil)))

(defn sfx!
  "Play an effect, if sound is on and its budget allows: :zap (a laser),
  :boom (a robot wrecked), :chirp (a robot's noise), :cough (a sick
  robot), :tick (the flywheel going round). -> whether it played."
  [kind]
  (let [v @!voices now (.now js/performance)]
    (when (and (seq v) (allowed? @!played kind now))
      (note-played! kind now)
      (try (play-effect! v kind) true
           (catch :default _ false)))))

(defn battle-sounds!
  "The sounds for one battle snapshot: zaps for its `shots`, booms for its
  `wrecks`, and now and then a chirp from the crowd (`robots` of them) or
  a cough from the `sick`."
  [{:keys [shots wrecks robots sick]}]
  (when (seq @!voices)
    (dotimes [_ (min 3 shots)] (sfx! :zap))
    (dotimes [_ (min 2 wrecks)] (sfx! :boom))
    (when (and (pos? sick) (< (rand) (min 0.5 (* 0.05 sick)))) (sfx! :cough))
    (when (and (pos? robots) (< (rand) 0.15)) (sfx! :chirp))))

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
                   (set! (.. synth -volume -value) -18)
                   (.connect synth reverb)
                   (reset! !synth synth)
                   (reset! !voices (voices reverb))))))))

(defn stop! []
  (when-let [^js synth @!synth]
    (.dispose synth)
    (reset! !synth nil))
  (doseq [v (vals @!voices)]
    (try (.dispose ^js v) (catch :default _ nil)))
  (reset! !voices {}))

(defonce !chip (atom nil))

(defn stop-score! []
  (when-let [{:keys [^js synth timer]} @!chip]
    (js/clearTimeout timer)
    (try (.dispose synth) (catch :default _ nil))
    (reset! !chip nil)))

(defn play-score!
  "Play `events` ({:t seconds :note :dur :vel}) on a square-wave chip, on
  its own (it doesn't need the Sound button), then call `on-end`. Must be
  called from a click handler. -> a promise."
  [events on-end]
  (stop-score!)
  (-> (Tone/start)
      (.then (fn []
               (let [^js synth (new Tone/PolySynth Tone/Synth
                                    #js {:oscillator #js {:type "square"}
                                         :envelope   #js {:attack 0.005 :decay 0.08 :sustain 0.2 :release 0.2}})
                     t0  (+ (Tone/now) 0.05)
                     end (reduce max 0 (map :t events))]
                 (set! (.. synth -volume -value) -20)
                 (.toDestination synth)
                 (doseq [{:keys [t note dur vel]} events]
                   (.triggerAttackRelease synth note dur (+ t0 t) vel))
                 (reset! !chip {:synth synth
                                :timer (js/setTimeout (fn [] (stop-score!) (on-end))
                                                      (+ 600 (* 1000 end)))}))))))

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

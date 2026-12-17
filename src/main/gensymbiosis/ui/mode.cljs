(ns gensymbiosis.ui.mode
  "What kind of server this page talks to. Asked once, before the first
  render (see gensymbiosis.ui.core/init), from GET /api/mode.")

(defonce ^:private !mode (atom {:public false}))

(defn set-mode! [m] (reset! !mode (merge {:public false} m)))

(defn public?
  "A public server leaves out everything that sends code to the server or
  to other pages, so the page hides the parts that would."
  []
  (true? (:public @!mode)))

(ns gensymbiosis.ui.page.code-view
  "The code view: the page's own program, one cell at a time, in CodeMirror,
  and a server tab for sending code the other way. It slides in from the
  right, and its left edge drags to resize."
  (:require ["@codemirror/state" :refer [Prec]]
            ["@codemirror/view" :refer [EditorView keymap]]
            ["@nextjournal/lang-clojure" :refer [clojure]]
            ["codemirror" :refer [basicSetup]]
            [clojure.string :as str]
            [gensymbiosis.ui.page.console :as console]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.page.examples :as examples]
            [gensymbiosis.ui.page.program :as program]
            [gensymbiosis.ui.page.wire :as wire]
            [uix.core :as uix :refer [defui $]]))

(def width-key "gensymbiosis-code-width")

(defn- doc-text [^js view]
  (.toString (.. view -state -doc)))

(defui editor
  "CodeMirror on `value`. Typing calls `on-change`, Ctrl/Cmd-Enter calls
  `on-run`. A new `value` from outside (another cell, a reset) replaces the
  text."
  [{:keys [value on-change on-run]}]
  (let [host-ref   (uix/use-ref nil)
        view-ref   (uix/use-ref nil)
        value-ref  (uix/use-ref value)
        change-ref (uix/use-ref on-change)
        run-ref    (uix/use-ref on-run)]
    (uix/use-effect
     (fn []
       (reset! change-ref on-change)
       (reset! run-ref on-run)
       js/undefined)
     [on-change on-run])
    (uix/use-effect
     (fn []
       (let [run    #js {:key "Mod-Enter" :run (fn [_] (@run-ref) true)}
             listen (.of (.-updateListener EditorView)
                         (fn [^js update]
                           (when (.-docChanged update)
                             (@change-ref (doc-text (.-view update))))))
             ^js view (EditorView. #js {:doc        @value-ref
                                        :parent     @host-ref
                                        :extensions #js [(.highest Prec (.of keymap #js [run]))
                                                         basicSetup
                                                         (clojure)
                                                         listen]})]
         (reset! view-ref view)
         (fn [] (.destroy view))))
     [])
    (uix/use-effect
     (fn []
       (reset! value-ref value)
       (when-let [^js view @view-ref]
         (when (not= value (doc-text view))
           (.dispatch view #js {:changes #js {:from 0 :to (.. view -state -doc -length) :insert value}})))
       js/undefined)
     [value])
    ($ :div {:ref host-ref :class "cm-host"})))

(defn use-ui
  "The engine's UI state, re-rendering when it changes."
  []
  (let [[ui set-ui!] (uix/use-state @engine/!ui)]
    (uix/use-effect
     (fn []
       (let [k (gensym "code-view")]
         (add-watch engine/!ui k (fn [_ _ _ new] (set-ui! new)))
         (set-ui! @engine/!ui)
         #(remove-watch engine/!ui k)))
     [])
    ui))

(defn use-atom
  "The value of atom `a`, re-rendering when it changes."
  [a]
  (let [[v set-v!] (uix/use-state @a)]
    (uix/use-effect
     (fn []
       (let [k (gensym "use-atom")]
         (add-watch a k (fn [_ _ _ new] (set-v! new)))
         (set-v! @a)
         #(remove-watch a k)))
     [a])
    v))

(def kind-label
  {:sent "→ server" :value "← server" :out "← printed" :pushed "← pushed" :log "log"
   :error "error" :note "·"})

(defui console-log []
  (let [entries  (use-atom console/!log)
        end-ref  (uix/use-ref nil)]
    (uix/use-effect
     (fn []
       (some-> ^js @end-ref (.scrollIntoView #js {:block "nearest"}))
       js/undefined)
     [entries])
    ($ :div {:class "console" :role "log" :aria-label "Console"}
       (if (empty? entries)
         ($ :p {:class "muted"} "Nothing yet. What goes back and forth shows up here.")
         (for [{:keys [id kind text times]} entries]
           ($ :div {:key id :class (str "entry " (name kind))}
              ($ :span {:class "kind"} (kind-label kind (name kind)) (when times (str " ×" times)))
              ($ :pre text))))
       ($ :div {:ref end-ref}))))

(defui server-pane []
  (let [{:keys [connected? authed? message]} (use-atom wire/!wire)
        [code set-code!] (uix/use-state (:code (first examples/examples)))
        send! #(wire/eval! code)]
    ($ :div {:class "server-pane"}
       ($ :p {:class "cell-meta muted"}
          (cond
            (not connected?) "Not connected to the server; trying again."
            authed? "Clojure here runs on the server with real eval. (help) lists the helpers."
            :else (or message "Enter the token at the top to send code to the server.")))
       ($ :select {:aria-label "Examples"
                   :value ""
                   :on-change (fn [^js e]
                                (let [i (js/parseInt (.. e -target -value))]
                                  (when-let [ex (get examples/examples i)]
                                    (set-code! (:code ex)))))}
          ($ :option {:value ""} "Start from an example...")
          (map-indexed (fn [i {:keys [title]}] ($ :option {:key i :value i} title))
                       examples/examples))
       ($ editor {:value code :on-change set-code! :on-run send!})
       ($ :div {:class "row"}
          ($ :button {:on-click send! :disabled (not authed?)} "Send to server")
          ($ :button {:class "quiet" :on-click console/clear!} "Clear console")
          ($ :span {:class "muted"} "Ctrl/⌘-Enter sends"))
       ($ console-log))))

(defn- use-width []
  (let [[width set-width!] (uix/use-state #(or (some-> (.getItem js/localStorage width-key) js/parseInt) 520))
        start-drag! (fn [^js e]
                      (.preventDefault e)
                      (let [move (fn [^js m]
                                   (let [w (-> (- (.-innerWidth js/window) (.-clientX m))
                                               (max 280)
                                               (min (- (.-innerWidth js/window) 120)))]
                                     (set-width! w)
                                     (.setItem js/localStorage width-key (str w))))
                            up   (fn up [_]
                                   (.removeEventListener js/window "pointermove" move)
                                   (.removeEventListener js/window "pointerup" up))]
                        (.addEventListener js/window "pointermove" move)
                        (.addEventListener js/window "pointerup" up)))]
    [width start-drag!]))

(defui code-view
  "The drawer. `open?` shows it; `on-close` hides it."
  [{:keys [open? on-close]}]
  (let [{:keys [cells errors owners]} (use-ui)
        [selected set-selected!] (uix/use-state "step")
        [drafts set-drafts!]     (uix/use-state {})
        [width start-drag!]      (use-width)
        server?   (= selected ::server)
        cell      (when-not server?
                    (or (some #(when (= selected (:id %)) %) cells) (first cells)))
        id        (:id cell)
        draft     (get drafts id (:source cell))
        changed?  (not= draft (:source cell))
        apply!    (fn []
                    (engine/apply-cell! id draft)
                    (set-drafts! #(dissoc % id)))
        original  (some #(when (= id (:id %)) (:source %)) program/known-good)]
    ($ :aside {:class (str "code-view" (when-not open? " closed"))
               :style {:width width}
               :aria-label "Code view"
               :aria-hidden (not open?)}
       ($ :div {:class "drag-edge" :on-pointer-down start-drag! :title "Drag to resize"})
       ($ :div {:class "code-head"}
          ($ :strong "The page's code")
          ($ :span {:class "spacer"})
          ($ :button {:class "quiet" :on-click on-close :aria-label "Close the code view"} "×"))
       ($ :div {:class "cell-tabs" :role "tablist"}
          (for [{cid :id} cells]
            ($ :button {:key cid :role "tab"
                        :aria-selected (= cid id)
                        :class (str "tab" (when (= cid id) " selected") (when (get errors cid) " has-error")
                                    (when (contains? drafts cid) " edited"))
                        :on-click #(set-selected! cid)}
               cid))
          ($ :button {:role "tab" :aria-selected server?
                      :class (str "tab server-tab" (when server? " selected"))
                      :on-click #(set-selected! ::server)}
             "server"))
       (when server? ($ server-pane))
       (when cell
         ($ :<>
            ($ :div {:class "cell-meta muted"}
               (let [hooks (for [[k owner] owners :when (= owner id)] (name k))]
                 (if (seq hooks) (str "defines " (str/join ", " hooks)) "helpers for the cells after it")))
            ($ editor {:key id
                       :value draft
                       :on-change (fn [text] (set-drafts! #(assoc % id text)))
                       :on-run apply!})
            (when-let [e (get errors id)]
              ($ :div {:class "cell-error bad" :role "alert"}
                 ($ :span e)
                 ($ :button {:class "quiet" :on-click #(engine/clear-error! id)} "Dismiss")))
            ($ :div {:class "row"}
               ($ :button {:on-click apply! :disabled (not changed?)} "Apply")
               ($ :button {:class "quiet" :disabled (not changed?)
                           :on-click #(set-drafts! (fn [d] (dissoc d id)))} "Discard edits")
               (when (and original (not= original (:source cell)))
                 ($ :button {:class "quiet" :on-click #(engine/apply-cell! id original)}
                    "This cell back to known good"))
               ($ :span {:class "muted"} "Ctrl/⌘-Enter applies")))))))

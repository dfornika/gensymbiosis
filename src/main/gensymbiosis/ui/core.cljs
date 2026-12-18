(ns gensymbiosis.ui.core
  "A small UI for watching and changing the genome while it runs."
  (:require [clojure.string :as str]
            [gensymbiosis.ui.api :as api]
            [gensymbiosis.ui.eva :as eva]
            [gensymbiosis.ui.galaxy :as galaxy]
            [gensymbiosis.ui.habitat :as habitat]
            [gensymbiosis.ui.lab :as lab]
            [gensymbiosis.ui.mode :as mode]
            [gensymbiosis.ui.monitor :as monitor]
            [gensymbiosis.ui.page :as page]
            [gensymbiosis.ui.page.engine :as engine]
            [gensymbiosis.ui.util :refer [pretty parse-json on-text]]
            [uix.core :as uix :refer [defui $]]
            [uix.dom]))

(def token-key "gensymbiosis-token")

(defn use-token []
  (let [[token set-token!] (uix/use-state #(or (.getItem js/localStorage token-key) ""))]
    [token (fn [t]
             (.setItem js/localStorage token-key t)
             (set-token! t))]))

;; ---------------------------------------------------------------------------
;; Live genome: definitions plus the event log, kept current by long polling
;; /api/changes. Changes made anywhere (this page, curl, Claude over MCP)
;; show up within a moment.

(defn use-genome []
  (let [[defs set-defs!]           (uix/use-state {})
        [events set-events!]       (uix/use-state [])
        [seen-at-load set-seen!]   (uix/use-state nil)
        [live? set-live!]          (uix/use-state false)]
    (uix/use-effect
     (fn []
       (let [stopped? (atom false)
             refresh-defs! (fn []
                             (-> (api/defs)
                                 (.then (fn [{:keys [body]}] (set-defs! (or body {}))))))
             reload-all! (fn []
                           (refresh-defs!)
                           (-> (api/log)
                               (.then (fn [{:keys [body]}]
                                        (let [log (vec body)]
                                          (set-events! log)
                                          (set-seen! (fn [s] (or s (count log))))
                                          (count log))))))]
         (letfn [(poll [after]
                   (when-not @stopped?
                     (-> (api/changes after 20)
                         (.then (fn [{:keys [status body]}]
                                  (if (not= 200 status)
                                    (throw (js/Error. (str "status " status)))
                                    (let [{new-events :events next :next} body]
                                      (set-live! true)
                                      (cond
                                        ;; The server restarted with a shorter log: start over.
                                        (< next after)
                                        (do (set-seen! 0)
                                            (-> (reload-all!) (.then poll)))

                                        (seq new-events)
                                        (do (set-events! (fn [old] (into old new-events)))
                                            (refresh-defs!)
                                            (poll next))

                                        :else (poll next))))))
                         (.catch (fn [_]
                                   (set-live! false)
                                   (js/setTimeout #(-> (reload-all!) (.then poll)) 2000))))))]
           (-> (reload-all!)
               (.then poll)
               (.catch (fn [_]
                         (set-live! false)
                         (js/setTimeout #(-> (reload-all!) (.then poll)) 2000)))))
         (fn [] (reset! stopped? true))))
     [])
    {:defs defs :events events :seen-at-load (or seen-at-load 0) :live? live?}))

;; ---------------------------------------------------------------------------
;; Components

(def view-key "gensymbiosis-view")

(defn use-token-check
  "Asks the server whether it takes `token`, a moment after typing stops.
  One of :blank, :checking, :accepted, :rejected, :off or :unknown."
  [token]
  (let [[state set-state!] (uix/use-state :blank)]
    (uix/use-effect
     (fn []
       (if (str/blank? token)
         (do (set-state! :blank) js/undefined)
         (let [stale? (atom false)
               timer  (js/setTimeout
                       (fn []
                         (-> (api/check-token token)
                             (.then (fn [{:keys [status body]}]
                                      (when-not @stale?
                                        (set-state! (cond
                                                      (not= 200 status)   :unknown
                                                      (:accepted body)    :accepted
                                                      (false? (:changes body)) :off
                                                      :else               :rejected)))))
                             (.catch (fn [_] (when-not @stale? (set-state! :unknown))))))
                       400)]
           (set-state! :checking)
           (fn [] (reset! stale? true) (js/clearTimeout timer)))))
     [token])
    state))

(def token-states
  {:blank    [nil "muted" "no token: you can watch, not change"]
   :checking [nil "muted" "checking..."]
   :accepted ["✓ accepted" "ok" "the server takes this token for changes"]
   :rejected ["✗ not accepted" "bad" "the server doesn't take this token"]
   :off      ["changes are off" "bad" "this server has changes turned off, whatever the token"]
   :unknown  ["can't check" "bad" "couldn't reach the server to check the token"]})

(defui token-box [{:keys [token set-token!]}]
  (let [[shown? set-shown!] (uix/use-state false)
        state               (use-token-check token)
        [label cls title]   (token-states state)]
    ($ :<>
       ($ :label {:style {:margin 0}} "Token")
       ($ :input {:type (if shown? "text" "password") :value token :aria-label "Token"
                  :placeholder "needed to change anything" :autoComplete "off" :spellCheck false
                  :style {:width "16rem"} :on-change (on-text set-token!)})
       ($ :button {:class "quiet" :aria-label (if shown? "Hide token" "Show token")
                   :aria-pressed shown? :title (if shown? "Hide the token" "Show the token as plain text")
                   :on-click #(set-shown! not)}
          (if shown? "Hide" "Show"))
       ($ :span {:class (str "token-status " cls) :role "status" :aria-label "Token status" :title title}
          (or label (when (= state :checking) "…"))))))

(defui user-box
  "Who's signed in, with sign out (a plain form, so the server's cookie
  and CSRF check do the work) and, for admins, the page that lets people in."
  [{:keys [user]}]
  ($ :<>
     ($ :span {:class "muted" :title (:email user)} (or (:name user) (:email user)))
     (when (:admin user)
       ($ :a {:href "/auth/admin" :class "button quiet"} "Admin"))
     ($ :form {:method "post" :action "/auth/sign-out" :style {:margin 0 :display "inline"}}
        ($ :input {:type "hidden" :name "csrf" :value (:csrf user)})
        ($ :button {:type "submit" :class "quiet"} "Sign out"))))

(defui header-bar [{:keys [live? token set-token! view set-view!]}]
  ($ :header
     ($ :h1 "gensymbiosis")
     ($ :nav {:class "views" :role "tablist"}
        (for [[v label] (cond-> [["canvas" "Canvas"] ["galaxy" "Galaxy"] ["lab" "Lab"] ["monitor" "Monitor"]]
                          (not (mode/public?)) (conj ["workbench" "Workbench"]))]
          ($ :button {:key v :role "tab" :aria-selected (= v view)
                      :class (str "tab" (when (= v view) " selected"))
                      :on-click #(set-view! v)}
             label)))
     ($ :span {:class (if live? "ok" "bad")} (if live? "● live" "○ reconnecting"))
     (when (#{"lab" "monitor" "galaxy"} view) ($ eva/look-switch))
     ($ :span {:class "spacer"})
     (when-let [user (mode/user)]
       ($ user-box {:user user}))
     (when-not (mode/public?)
       ($ token-box {:token token :set-token! set-token!}))))

(defui def-list [{:keys [defs selected on-select]}]
  ($ :section
     ($ :h2 "Definitions")
     (if (empty? defs)
       ($ :p {:class "muted"} "None yet.")
       ($ :ul {:class "plain defs"}
          (for [[k {:keys [active versions]}] (sort-by key defs)
                :let [n (name k)]]
            ($ :li {:key n
                    :class (when (= n selected) "selected")
                    :on-click #(on-select n)}
               ($ :span n)
               ($ :span (str "v" active "/" (count versions)))))))
     ;; With nothing selected, the editor on the right already is the
     ;; new-definition form, so the button only shows when one is selected.
     (when selected
       ($ :div {:class "row"}
          ($ :button {:class "quiet" :on-click #(on-select nil)} "New definition")))))

(defui failures-table [{:keys [failures]}]
  ($ :table
     ($ :thead ($ :tr ($ :th "#") ($ :th "input") ($ :th "expected") ($ :th "got")))
     ($ :tbody
        (for [{:keys [index input expected actual error]} failures]
          ($ :tr {:key index}
             ($ :td index)
             ($ :td ($ :code (pretty input)))
             ($ :td ($ :code (pretty expected)))
             ($ :td {:class "bad"} ($ :code (or error (pretty actual)))))))))

(defui result-view [{:keys [status body]}]
  (let [{:keys [error problems failures]} (when (map? body) body)]
    (cond
      (nil? status) nil

      (< status 300)
      ($ :pre {:class "ok"} (pretty body))

      :else
      ($ :div
         ($ :p {:class "bad"} (str status ": " (or error (pretty body))))
         (when (seq problems)
           ($ :ul (for [p problems] ($ :li {:key p} ($ :code p)))))
         (when (seq failures)
           ($ failures-table {:failures failures}))))))

(defui editor
  "Define a new version. Prefilled from the active version when one is selected."
  [{:keys [def-name active token]}]
  (let [[n set-n!]               (uix/use-state (or def-name ""))
        [source set-source!]     (uix/use-state (or (:source active) "(fn [{:keys [query-params body state]}]\n  body)"))
        [examples set-examples!] (uix/use-state (if (seq (:examples active)) (pretty (:examples active)) ""))
        [result set-result!]     (uix/use-state nil)
        [busy? set-busy!]        (uix/use-state false)
        {:keys [status body]}    result
        parsed                   (parse-json examples)
        submit!                  (fn []
                                   (set-busy! true)
                                   (-> (api/define! token n source (:value parsed))
                                       (.then set-result!)
                                       (.catch (fn [e] (set-result! {:status 0 :body {:error (.-message e)}})))
                                       (.finally #(set-busy! false))))]
    ($ :section
       ($ :h2 (if def-name (str "New version of " def-name) "New definition"))
       (when-not def-name
         ($ :<>
            ($ :label "Name")
            ($ :input {:type "text" :value n :placeholder "word-count" :aria-label "Name"
                       :on-change (on-text set-n!)})))
       ($ :label "Source: one form that evaluates to (fn [input] ...)")
       ($ :textarea {:value source :rows 8 :aria-label "Source" :on-change (on-text set-source!)})
       ($ :label "Examples (JSON): [{\"input\": ..., \"output\": ...}]. The new version only goes live if all pass.")
       ($ :textarea {:value examples :rows 4 :aria-label "Examples" :placeholder "[{\"input\": {\"body\": 2}, \"output\": 4}]"
                     :on-change (on-text set-examples!)})
       (when-let [e (:error parsed)] ($ :p {:class "bad"} (str "Examples aren't valid JSON: " e)))
       ($ :div {:class "row"}
          ($ :button {:disabled (or busy? (str/blank? n) (str/blank? token) (some? (:error parsed)))
                      :on-click submit!}
             (if busy? "Checking..." "Define"))
          (when (str/blank? token) ($ :span {:class "muted"} "Enter the token above to make changes.")))
       (if (and status (< status 300))
         ($ :p {:class "ok"} (str (:name body) " version " (:version body) " is live."))
         ($ result-view result)))))

(defui caller [{:keys [def-name]}]
  (let [[body set-body!]     (uix/use-state "")
        [query set-query!]   (uix/use-state "")
        [result set-result!] (uix/use-state nil)
        parsed               (parse-json body)
        call!                (fn []
                               (-> (api/call! def-name (:value parsed) query)
                                   (.then set-result!)
                                   (.catch (fn [e] (set-result! {:status 0 :body {:error (.-message e)}})))))]
    ($ :section
       ($ :h2 (str "Call " def-name))
       ($ :label "Body (JSON, sent with POST; leave blank to GET)")
       ($ :textarea {:value body :rows 3 :aria-label "Call body" :on-change (on-text set-body!)})
       ($ :label "Query string (GET only)")
       ($ :input {:type "text" :value query :placeholder "name=Dan" :on-change (on-text set-query!)})
       (when-let [e (:error parsed)] ($ :p {:class "bad"} (str "Body isn't valid JSON: " e)))
       ($ :div {:class "row"}
          ($ :button {:disabled (some? (:error parsed)) :on-click call!} "Call"))
       ($ result-view result))))

(defui versions-view [{:keys [def-name the-def token]}]
  (let [{:keys [active versions]} the-def
        [result set-result!] (uix/use-state nil)]
    ($ :section
       ($ :h2 (str def-name ": " (count versions) " versions"))
       ($ :div {:class "row"}
          ($ :button {:class "quiet"
                      :disabled (or (<= active 1) (str/blank? token))
                      :on-click #(-> (api/rollback! token def-name) (.then set-result!))}
             (str "Roll back to v" (dec active))))
       ($ result-view result)
       (for [{:keys [version source author at examples]} (reverse versions)]
         ($ :div {:key version :class "version"}
            ($ :div
               ($ :strong (str "v" version)) " "
               (when (= version active) ($ :span {:class "badge active"} "active")) " "
               ($ :span {:class "muted"} (str author " · " at)))
            ($ :pre source)
            (when (seq examples)
              ($ :details
                 ($ :summary {:class "muted"} (str (count examples) " examples"))
                 ($ :pre (pretty examples)))))))))

(defui event-log [{:keys [events seen-at-load]}]
  ($ :section
     ($ :h2 "Change log")
     (if (empty? events)
       ($ :p {:class "muted"} "No changes yet.")
       ($ :ul {:class "plain log"}
          (for [[i {:keys [event name version author at examples-passed]}]
                (reverse (map-indexed vector events))]
            ($ :li {:key i :class (when (>= i seen-at-load) "fresh")}
               ($ :div ($ :strong (str event " " name " → v" version))
                  (when examples-passed ($ :span {:class "ok"} (str " ✓ " examples-passed " examples"))))
               ($ :div {:class "muted"} (str author " · " at))))))))

(defui workbench [{:keys [defs events seen-at-load token]}]
  (let [[selected set-selected!] (uix/use-state nil)
        the-def                  (when selected (get defs (keyword selected)))
        active                   (when the-def
                                   (some #(when (= (:version %) (:active the-def)) %) (:versions the-def)))]
    ($ :main
       ($ :div
          ($ def-list {:defs defs :selected selected :on-select set-selected!})
          ($ habitat/starters-panel {:token token}))
       ($ :div
          ($ habitat/habitat-panel {:token token})
          (when the-def
            ($ :<>
               ($ caller {:key (str "call-" selected) :def-name selected})
               ($ versions-view {:def-name selected :the-def the-def :token token})))
          ;; Keyed on the active version so it refills when the definition
          ;; changes underneath (say, Claude defines a new version).
          ($ editor {:key (str selected "@" (:active the-def))
                     :def-name selected :active active :token token}))
       ($ :div ($ event-log {:events events :seen-at-load seen-at-load})))))

(defui app []
  (let [{:keys [defs events seen-at-load live?]} (use-genome)
        [token set-token!]       (use-token)
        [view set-view-state!]   (uix/use-state #(or (.getItem js/localStorage view-key) "canvas"))
        set-view!                (uix/use-callback (fn [v]
                                                     (.setItem js/localStorage view-key v)
                                                     (set-view-state! v))
                                                   [])]
    (uix/use-effect
     (fn []
       ;; "Study in the Lab" on a robot's card opens the Lab.
       (add-watch lab/!study ::study (fn [_ _ _ o] (when o (set-view! "lab"))))
       ;; The canvas's "Galaxy" button opens the Galaxy.
       (add-watch engine/!open-galaxy ::galaxy (fn [_ _ _ id] (when id (set-view! "galaxy"))))
       #(do (remove-watch lab/!study ::study)
            (remove-watch engine/!open-galaxy ::galaxy)))
     [set-view!])
    ($ :<>
       ($ header-bar {:live? live? :token token :set-token! set-token! :view view :set-view! set-view!})
       (case (if (and (mode/public?) (= view "workbench")) "canvas" view)
         "workbench" ($ workbench {:defs defs :events events :seen-at-load seen-at-load :token token})
         "galaxy"    ($ eva/frame-always ($ galaxy/galaxy-view {:go-canvas! #(set-view! "canvas")}))
         "lab"       ($ eva/frame ($ lab/lab-view {:token token}))
         "monitor"   ($ eva/frame ($ monitor/monitor-view {:token token}))
         ($ page/page {:token token})))))

;; ---------------------------------------------------------------------------
;; Entry points

(defonce root (delay (uix.dom/create-root (js/document.getElementById "app"))))

(defn render []
  (uix.dom/render-root ($ app) @root))

(defn ^:export init
  "Ask the server what kind it is, then draw. If it can't say, draw anyway
  as a local server would."
  []
  (-> (api/request "GET" "/api/mode")
      (.then (fn [{:keys [status body]}] (when (= 200 status) (mode/set-mode! body))))
      (.catch (fn [_]))
      (.finally render)))

(defn ^:dev/after-load reload! []
  (render))

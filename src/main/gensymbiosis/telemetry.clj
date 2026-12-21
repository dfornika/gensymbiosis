(ns gensymbiosis.telemetry
  "Logs, traces and metrics, through Telemere.

  Every log line in the app goes through Telemere: our own `log!` and
  `event!` calls, clojure.tools.logging calls, and SLF4J from the Java
  libraries (Jetty, the Postgres driver). They come out on stdout in one of
  two formats, chosen with GENSYMBIOSIS_LOG_FORMAT:

    pretty  one readable line per signal, coloured when stdout is a terminal
            (the default, for running it yourself)
    json    one JSON object per line, for CloudWatch, ECS and other log
            collectors

  With GENSYMBIOSIS_OTEL=true the same signals also go out over
  OpenTelemetry (OTLP), along with a span for every API request and a few
  metrics about the worlds. The OpenTelemetry SDK reads its usual OTEL_*
  settings, e.g. OTEL_EXPORTER_OTLP_ENDPOINT. Off by default, so nothing
  tries to reach a collector that isn't there."
  (:require [clojure.string :as str]
            [jsonista.core :as json]
            [taoensso.telemere :as tel]
            [taoensso.telemere.utils :as tel-utils])
  (:import (io.opentelemetry.api.common AttributeKey Attributes)
           (io.opentelemetry.api.metrics Meter ObservableDoubleMeasurement)
           (java.time Instant LocalTime ZoneId)
           (java.time.format DateTimeFormatter)
           (java.util.function Consumer)))

(set! *warn-on-reflection* true)

;; Before anything touches OpenTelemetry: the SDK stays a no-op unless
;; start! is told otherwise. Telemere builds the SDK lazily, the first time a
;; span or an OTel log is made, and reads these properties then.
(when-not (System/getProperty "otel.sdk.disabled")
  (System/setProperty "otel.sdk.disabled" "true"))

;; ---------------------------------------------------------------------------
;; Settings

(defn- env-or [config k env default]
  (let [v (or (get config k) (System/getenv env))]
    (if (str/blank? (str v)) default (str/lower-case (str/trim (str v))))))

(defn settings
  "Telemetry settings from the :telemetry part of the config, falling back
  to the environment, then to the defaults."
  [config]
  (let [t (:telemetry config)]
    {:format   (keyword (env-or t :format "GENSYMBIOSIS_LOG_FORMAT" "pretty"))
     :color    (keyword (env-or t :color "GENSYMBIOSIS_LOG_COLOR" "auto"))
     :requests (= "true" (env-or t :requests "GENSYMBIOSIS_LOG_REQUESTS" "false"))
     :otel?    (contains? #{"true" "1" "yes" "on"} (env-or t :otel "GENSYMBIOSIS_OTEL" "false"))}))

(defn- terminal?
  "Is stdout a terminal? System.console is nil when output is redirected;
  on Java 22+ it may exist anyway, so ask isTerminal where it's there."
  []
  (when-let [c (System/console)]
    (try (boolean (clojure.lang.Reflector/invokeInstanceMethod c "isTerminal" (object-array 0)))
         (catch Exception _ true))))

(defn color?
  "Colour the pretty format? :always, :never, or :auto (a terminal, and no
  NO_COLOR in the environment)."
  [color]
  (case color
    :always true
    :never  false
    (and (str/blank? (System/getenv "NO_COLOR")) (boolean (terminal?)))))

;; ---------------------------------------------------------------------------
;; The pretty format

(def ^:private ansi
  {:reset "\u001b[0m" :dim "\u001b[2m" :bold "\u001b[1m"
   :red "\u001b[31m" :green "\u001b[32m" :yellow "\u001b[33m"
   :blue "\u001b[34m" :magenta "\u001b[35m" :cyan "\u001b[36m"})

(def ^:private level-style
  {:trace  [:dim]   :debug [:dim]  :info [:green]
   :warn   [:yellow :bold] :error [:red :bold] :fatal [:red :bold]
   :report [:cyan]})

(defn short-ns
  "Shorten a namespace or logger name to about `width` characters by cutting
  its leading parts to initials, as logback does:
  org.eclipse.jetty.server.Server -> o.e.j.server.Server."
  ([s] (short-ns s 28))
  ([s width]
   (let [parts (str/split (str s) #"\.")]
     (loop [i 0 parts parts]
       (let [joined (str/join "." parts)]
         (if (or (<= (count joined) width) (>= i (dec (count parts))))
           joined
           (recur (inc i) (update parts i #(subs % 0 (min 1 (count %)))))))))))

(def ^:private clock (DateTimeFormatter/ofPattern "HH:mm:ss.SSS"))

(defn- local-time ^String [inst]
  (.format ^DateTimeFormatter clock
           (LocalTime/ofInstant ^Instant (or inst (Instant/now)) (ZoneId/systemDefault))))

(defn- stack-lines
  "The exception chain, a few frames each, as lines."
  [^Throwable e]
  (loop [e e out [] depth 0]
    (if (or (nil? e) (> depth 4))
      out
      (recur (.getCause e)
             (-> out
                 (conj (str (when (pos? depth) "caused by ") (.getName (class e)) ": " (.getMessage e)))
                 (into (map #(str "    at " %) (take 8 (.getStackTrace e)))))
             (inc depth)))))

(defn pretty-fn
  "Returns (fn [signal]) giving one readable line (plus any stack trace),
  coloured when `color?`."
  [color?]
  (let [paint (fn [styles s]
                (if color? (str (apply str (map ansi styles)) s (:reset ansi)) s))]
    (fn [{:keys [inst level ns id kind msg_ data error run-nsecs]}]
      (let [msg   (some-> msg_ force str)
            lvl   (or level :info)
            text  (cond
                    (not (str/blank? msg)) msg
                    id                     (str id)
                    :else                  (name (or kind :log)))
            extra (cond-> []
                    (and id (not (str/blank? msg))) (conj (str id))
                    run-nsecs (conj (format "%.1fms" (/ run-nsecs 1e6)))
                    (seq data) (conj (pr-str data)))]
        (str (paint [:dim] (local-time inst)) " "
             (paint (level-style lvl [:green]) (format "%-5s" (str/upper-case (name lvl)))) " "
             (paint [:blue] (short-ns (or ns "?"))) " "
             (if (#{:warn :error :fatal} lvl) (paint [:bold] text) text)
             (when (seq extra) (str "  " (paint [:dim] (str/join " " extra))))
             (when error
               (str "\n" (paint [:red] (str/join "\n" (stack-lines error)))))
             "\n")))))

;; ---------------------------------------------------------------------------
;; The JSON format

(def json-fn
  "Returns one JSON line for a signal: the signal map cleaned up by Telemere
  (inst, level, ns, msg, data, error...), written with jsonista."
  (let [clean (tel-utils/clean-signal-fn)]
    (fn [signal]
      (let [m (clean signal)
            m (if (contains? m :msg_) (-> m (assoc :msg (:msg_ m)) (dissoc :msg_)) m)]
        (str (json/write-value-as-string m) "\n")))))

(defn output-fn
  "The stdout formatter for these settings."
  [{:keys [format color]}]
  (case format
    :json json-fn
    (pretty-fn (color? color))))

;; ---------------------------------------------------------------------------
;; OpenTelemetry

(defonce ^:private state (atom nil))

(defn- otel-defaults!
  "Defaults for the OpenTelemetry SDK that only apply when nothing in the
  environment or the JVM says otherwise."
  []
  (System/setProperty "otel.sdk.disabled" "false")
  (when-not (or (System/getenv "OTEL_SERVICE_NAME") (System/getProperty "otel.service.name"))
    (System/setProperty "otel.service.name" "gensymbiosis"))
  ;; Metrics every 10 s rather than the SDK's 60, so a dashboard moves.
  (when-not (or (System/getenv "OTEL_METRIC_EXPORT_INTERVAL") (System/getProperty "otel.metric.export.interval"))
    (System/setProperty "otel.metric.export.interval" "10000"))
  ;; OTLP over HTTP (port 4318) rather than the Java SDK's gRPC default
  ;; (4317): one port for everything, and what the README and compose use.
  (when-not (or (System/getenv "OTEL_EXPORTER_OTLP_PROTOCOL") (System/getProperty "otel.exporter.otlp.protocol"))
    (System/setProperty "otel.exporter.otlp.protocol" "http/protobuf")))

(defn- sdk
  "The OpenTelemetry SDK Telemere built, when OpenTelemetry is on."
  []
  (:auto-configured-sdk (force tel/otel-default-providers_)))

(defn- meter ^Meter []
  (when-let [s (sdk)]
    (.getMeter ^io.opentelemetry.sdk.OpenTelemetrySdk s "gensymbiosis")))

(def ^:private world-key (AttributeKey/stringKey "world"))

(def world-gauges
  "What each world reports as a gauge: metric name, census key, description."
  [["gensymbiosis.world.hosts"   :hosts   "Robots alive in the world"]
   ["gensymbiosis.world.infected" :I      "Robots infected right now"]
   ["gensymbiosis.world.recovered" :R     "Robots recovered (immune)"]
   ["gensymbiosis.world.viruses" :viruses "Free viruses in the world"]
   ["gensymbiosis.world.tick"    :tick    "The world's clock"]])

(defn- watch-worlds!
  "Gauges read from `census-fn` (no args, returns {world-id census-map}),
  once per export."
  [^Meter m census-fn]
  (doall
   (for [[metric k doc] world-gauges]
     (-> (.gaugeBuilder m metric)
         (.setDescription doc)
         (.buildWithCallback
          (reify Consumer
            (accept [_ o]
              (doseq [[id census] (try (census-fn) (catch Exception _ nil))
                      :let [v (get census k)]
                      :when (number? v)]
                (.record ^ObservableDoubleMeasurement o (double v)
                         (Attributes/of world-key (str id)))))))))))

(def vitals-gauges
  "The numbers of gensymbiosis.vitals, as gauges: metric name, key in a
  vitals line, description. They change once a minute, when the lines are
  written; the world ones carry the world's id."
  {:world [["gensymbiosis.world.ticks"        :ticks        "Ticks done in the last minute (120 is full speed)"]
           ["gensymbiosis.world.tick_avg"     :tick_avg     "Mean time of a tick, ms"]
           ["gensymbiosis.world.tick_max"     :tick_max     "Longest tick, ms"]
           ["gensymbiosis.world.tick_retries" :tick_retries "Ticks run again because the world changed under them"]
           ["gensymbiosis.world.moves"        :moves        "Battle steps done in the last minute"]
           ["gensymbiosis.world.move_avg"     :move_avg     "Mean time of a battle step, ms"]
           ["gensymbiosis.world.move_max"     :move_max     "Longest battle step, ms"]
           ["gensymbiosis.world.move_retries" :move_retries "Battle steps run again because the world changed under them"]
           ["gensymbiosis.world.send_avg"     :send_avg     "Mean time to send the battlefield to the pages, ms"]
           ["gensymbiosis.world.behind_max"   :behind_max   "Latest a tick started, ms"]
           ["gensymbiosis.world.wait_max"     :wait_max     "Longest another thread waited for the world's lock, ms"]]
   :jvm   [["gensymbiosis.jvm.cpu_pct"     :cpu_pct     "CPU used, percent of one core"]
           ["gensymbiosis.jvm.cpus"        :cpus        "Processors the JVM sees"]
           ["gensymbiosis.jvm.gc_ms"       :gc_ms       "Garbage collection in the last minute, ms"]
           ["gensymbiosis.jvm.heap_mb"     :heap_mb     "Heap in use, MB"]
           ["gensymbiosis.jvm.heap_max_mb" :heap_max_mb "Largest heap allowed, MB"]
           ["gensymbiosis.jvm.threads"     :threads     "Live threads"]]})

(defn- gauge [^Meter m metric doc f]
  (-> (.gaugeBuilder m metric)
      (.setDescription doc)
      (.buildWithCallback
       (reify Consumer
         (accept [_ o] (try (f o) (catch Exception _ nil)))))))

(defn- watch-vitals-on!
  "Gauges read from `latest-fn` (no args, returns {:worlds {id line} :jvm line})."
  [^Meter m latest-fn]
  (doall
   (concat
    (for [[metric k doc] (:world vitals-gauges)]
      (gauge m metric doc
             (fn [o] (doseq [[id line] (:worlds (latest-fn))
                             :let [v (get line k)] :when (number? v)]
                       (.record ^ObservableDoubleMeasurement o (double v) (Attributes/of world-key (str id)))))))
    (for [[metric k doc] (:jvm vitals-gauges)]
      (gauge m metric doc
             (fn [o] (let [v (get (:jvm (latest-fn)) k)]
                       (when (number? v) (.record ^ObservableDoubleMeasurement o (double v))))))))))

(defn- http-instruments [^Meter m]
  {:requests (-> (.counterBuilder m "gensymbiosis.http.requests")
                 (.setDescription "API requests, by route and status")
                 (.build))
   :duration (-> (.histogramBuilder m "gensymbiosis.http.duration")
                 (.setDescription "How long API requests take")
                 (.setUnit "s")
                 (.build))})

;; ---------------------------------------------------------------------------
;; A collector that isn't up
;;
;; The SDK tries to export every few seconds and logs a whole stack trace
;; each time it can't connect. It carries on by itself once the collector is
;; there, so one line now and then says all there is to say.

(def ^:private unreachable-every-ms (* 10 60 1000))

(defn- unreachable?
  "Is this signal an OpenTelemetry exporter failing to reach its collector?
  (One that was reached and refused the data is left alone.)"
  [{:keys [ns error]}]
  (and (str/starts-with? (str ns) "io.opentelemetry.exporter")
       (instance? java.io.IOException error)))

(defn- echo?
  "The metric reader's bare \"Exporter failed\", which follows every failure
  the exporter has already explained."
  [{:keys [ns msg_]}]
  (and (= "io.opentelemetry.sdk.metrics.export.PeriodicMetricReader" (str ns))
       (= "Exporter failed" (force msg_))))

(defn quiet-unreachable
  "Returns (fn [signal]) for a handler's :xfn: an exporter that can't reach
  its collector gets one line, then silence for ten minutes. Every other
  signal passes through as it is. `now-ms` gives the time (for tests)."
  ([] (quiet-unreachable #(quot (System/nanoTime) 1000000)))
  ([now-ms]
   (let [last-said (atom nil)]
     (fn [signal]
       (cond
         (echo? signal) nil
         (not (unreachable? signal)) signal
         :else
         (let [now (now-ms)
               [before after] (swap-vals! last-said
                                          #(if (or (nil? %) (>= (- now %) unreachable-every-ms)) now %))]
           (when (not= before after)
             (-> signal
                 (assoc :level :warn
                        :msg_ (str "Can't reach the OpenTelemetry collector (" (ex-message (:error signal))
                                   "), so telemetry is dropped until it's up. Still trying;"
                                   " not saying so again for 10 minutes."))
                 (dissoc :error)))))))))

;; ---------------------------------------------------------------------------
;; Starting and stopping

(defn start!
  "Route every log through Telemere and set up the stdout handler; with
  OpenTelemetry on, also the OTLP handler. Returns the settings in use."
  [config]
  (let [{:keys [requests otel?] :as s} (settings config)]
    (when otel? (otel-defaults!))
    ;; clojure.tools.logging calls go to Telemere too. (SLF4J does by itself,
    ;; through telemere-slf4j.)
    (when-let [f (requiring-resolve 'taoensso.telemere.tools-logging/tools-logging->telemere!)]
      (f))
    ;; java.util.logging too (the OpenTelemetry SDK logs that way), through
    ;; SLF4J, so JSON mode stays one JSON object per line.
    (org.slf4j.bridge.SLF4JBridgeHandler/removeHandlersForRootLogger)
    (org.slf4j.bridge.SLF4JBridgeHandler/install)
    (tel/remove-handler! :default/console)
    (tel/add-handler! :gensymbiosis/stdout
                      (tel/handler:console {:output-fn (output-fn s)})
                      (cond-> {:async nil :xfn (quiet-unreachable)}
                        (not requests) (assoc :id-filter {:disallow #{:http/request}})))
    (when otel?
      (when-let [h (requiring-resolve 'taoensso.telemere.open-telemetry/handler:open-telemetry)]
        ;; Not the SDK's own complaints, or a failing exporter would feed
        ;; itself.
        (tel/add-handler! :gensymbiosis/otel (h)
                          {:ns-filter {:disallow "io.opentelemetry.*"}}))
      (when-let [m (meter)]
        (reset! state {:meter m :http (http-instruments m)})))
    (tel/log! {:level :info}
              (str "Logging as " (name (:format s))
                   (if otel? "; sending logs, traces and metrics over OpenTelemetry" "")))
    s))

(defn watch!
  "With OpenTelemetry on: report each world's census as gauges, read with
  `census-fn` ({world-id census})."
  [census-fn]
  (when-let [m (:meter @state)]
    (swap! state assoc :gauges (watch-worlds! m census-fn))))

(defn watch-vitals!
  "With OpenTelemetry on: report the vitals (gensymbiosis.vitals) as gauges,
  read with `latest-fn` ({:worlds {id line} :jvm line})."
  [latest-fn]
  (when-let [m (:meter @state)]
    (swap! state update :gauges concat (watch-vitals-on! m latest-fn))))

(defn stop!
  "Flush and close OpenTelemetry, if it was on."
  []
  (doseq [g (:gauges @state)] (.close ^java.lang.AutoCloseable g))
  (when (:meter @state)
    (tel/remove-handler! :gensymbiosis/otel)
    (when-let [s (sdk)]
      (.close ^io.opentelemetry.sdk.OpenTelemetrySdk s)))
  (reset! state nil))

;; ---------------------------------------------------------------------------
;; Requests

(defn wrap-telemetry
  "Ring middleware: a span for each API request (by route), and request
  count and duration metrics when OpenTelemetry is on. The stdout handler
  skips these unless GENSYMBIOSIS_LOG_REQUESTS=true."
  [handler]
  (fn [request]
    (let [route  (or (some-> request :reitit.core/match :template) (:uri request))
          method (str/upper-case (name (:request-method request)))
          t0     (System/nanoTime)
          resp   (volatile! nil)
          ;; The trace's value is the status, not the response (which would
          ;; go into the log record whole, body and all).
          _      (tel/trace!
                  {:id     :http/request
                   :level  :info
                   :msg    (str method " " route)
                   :otel/span-kind :server
                   :otel/attrs {"http.request.method" method
                                "http.route" route}}
                  (:status (vreset! resp (handler request))))
          resp   @resp]
      (when-let [{:keys [requests duration]} (:http @state)]
        (let [attrs (-> (Attributes/builder)
                        (.put "http.request.method" ^String method)
                        (.put "http.route" ^String route)
                        (.put "http.response.status_code" (long (or (:status resp) 0)))
                        (.build))]
          (.add ^io.opentelemetry.api.metrics.LongCounter requests 1 attrs)
          (.record ^io.opentelemetry.api.metrics.DoubleHistogram duration
                   (/ (- (System/nanoTime) t0) 1e9) attrs)))
      resp)))

(ns gensymbiosis.telemetry-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [gensymbiosis.telemetry :as t]
            [jsonista.core :as json]
            [taoensso.telemere :as tel]))

(def signal
  (tel/with-signal (tel/log! {:level :warn :id ::spill :data {:world "marsh"}} "Spillover through a gate")))

(deftest settings-come-from-config-then-defaults
  (is (= :pretty (:format (t/settings {}))))
  (is (= :json (:format (t/settings {:telemetry {:format "JSON"}}))))
  (is (false? (:otel? (t/settings {:telemetry {:otel "no"}}))))
  (is (true? (:otel? (t/settings {:telemetry {:otel "true"}}))))
  (is (false? (t/color? :never)))
  (is (true? (t/color? :always))))

(deftest the-pretty-format-reads-like-a-log
  (let [plain ((t/pretty-fn false) signal)
        color ((t/pretty-fn true) signal)]
    (is (re-find #"^\d\d:\d\d:\d\d\.\d{3} WARN  gensymbiosis\.telemetry-test Spillover through a gate" plain))
    (is (str/includes? plain "{:world \"marsh\"}"))
    (is (not (str/includes? plain "\u001b[")) "no colour codes when colour is off")
    (is (str/includes? color "\u001b[") "colour codes when it's on")
    (is (str/ends-with? plain "\n"))))

(deftest errors-show-their-cause
  (let [s (tel/with-signal (tel/error! (ex-info "outer" {} (RuntimeException. "inner"))))
        out ((t/pretty-fn false) s)]
    (is (str/includes? out "clojure.lang.ExceptionInfo: outer"))
    (is (str/includes? out "caused by java.lang.RuntimeException: inner"))))

(deftest the-json-format-is-one-object-per-line
  (let [line (t/json-fn signal)
        m    (json/read-value line)]
    (is (= 1 (count (str/split-lines line))))
    (is (= "warn" (get m "level")))
    (is (= "Spillover through a gate" (get m "msg")))
    (is (= {"world" "marsh"} (get m "data")))
    (is (string? (get m "inst")))))

(deftest long-names-shrink-like-logback
  (is (= "o.e.j.s.h.ContextHandler" (t/short-ns "org.eclipse.jetty.server.handler.ContextHandler")))
  (is (= "gensymbiosis.system" (t/short-ns "gensymbiosis.system"))))

(deftest requests-get-a-span-and-pass-through
  (let [h (t/wrap-telemetry (fn [_] {:status 201 :body "ok"}))]
    (testing "the response is untouched"
      (is (= {:status 201 :body "ok"} (h {:request-method :get :uri "/api/life"}))))
    (testing "a signal goes out for the request"
      (let [s (tel/with-signal (h {:request-method :post :uri "/x/y"}))]
        (is (= :http/request (:id s)))
        (is (= "POST /x/y" (force (:msg_ s))))))))

(deftest a-missing-collector-is-mentioned-once
  (let [now  (atom 0)
        f    (t/quiet-unreachable #(deref now))
        fail {:ns "io.opentelemetry.exporter.otlp.internal.HttpExporter" :level :error
              :msg_ "Failed to export 92 metrics."
              :error (java.net.ConnectException. "Failed to connect to localhost/127.0.0.1:4318")}
        said (f fail)]
    (is (= :warn (:level said)))
    (is (str/includes? (:msg_ said) "localhost/127.0.0.1:4318"))
    (is (nil? (:error said)) "no stack trace")
    (is (nil? (f fail)) "the next one is dropped")
    (reset! now (* 11 60 1000))
    (is (some? (f fail)) "and it's mentioned again later")
    (is (nil? (f {:ns "io.opentelemetry.sdk.metrics.export.PeriodicMetricReader"
                  :level :warn :msg_ "Exporter failed"})))
    (testing "everything else passes through"
      (is (= signal (f signal)))
      (let [refused (dissoc fail :error)] (is (= refused (f refused))))
      (let [ours (assoc fail :ns "gensymbiosis.system")] (is (= ours (f ours)))))))

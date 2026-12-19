(ns gensymbiosis.vitals
  "How the server is keeping up, as one log line a minute for each world
  and one for the JVM. With GENSYMBIOSIS_LOG_FORMAT=json each line is a
  JSON object whose :id is :gensymbiosis.vitals/world or
  :gensymbiosis.vitals/jvm and whose :data holds the numbers, so CloudWatch
  Logs Insights can chart them (see the dashboard in infra/).

  A world's line (all times in ms, over the minute):
    env            the environment
    hosts viruses  how many robots and free viruses now
    ticks          ticks done (120 a minute is full speed at 500 ms)
    tick_avg tick_max            how long a tick took
    tick_retries   ticks thrown away and run again (another thread changed
                   the world while it ran: swap! retries)
    moves move_avg move_max move_retries   the same for battle steps
    send_avg send_max   sending the battlefield to the pages
    waits wait_avg wait_max   changes from other threads (migration, pilots,
                   gates) and how long they waited for the world's lock
    behind_max     the latest a tick started

  The JVM's line:
    cpu_pct        CPU time used over wall time, in percent of one core
    cpus           processors the JVM sees
    gc_ms gc_count garbage collection over the minute
    heap_mb heap_max_mb threads"
  (:require [gensymbiosis.world :as world]
            [taoensso.telemere :as tel])
  (:import (java.lang.management ManagementFactory GarbageCollectorMXBean)))

(set! *warn-on-reflection* true)

(def every-ms "How often the lines are written." 60000)

(defn- r1 [x] (when x (/ (Math/round (* 10.0 (double x))) 10.0)))

(defn world-data
  "One world's line, from what its thread noted (world/take-stats!) and its state."
  [env stats s]
  (let [kind (fn [k prefix]
               (let [{:keys [n total longest retries]} (get stats k)
                     n (or n 0)]
                 (cond-> {(keyword (str prefix "_avg")) (r1 (if (pos? n) (/ total n) 0.0))
                          (keyword (str prefix "_max")) (r1 (or longest 0.0))}
                   (not (#{:send :wait} k)) (assoc (keyword (str prefix "_retries")) (or retries 0)))))]
    (merge {:env    env
            :hosts  (count (:hosts s))
            :viruses (count (:viruses s))
            :ticks  (get-in stats [:tick :n] 0)
            :moves  (get-in stats [:move :n] 0)
            :waits  (get-in stats [:wait :n] 0)
            :behind_max (get stats :behind 0)}
           (kind :tick "tick")
           (kind :move "move")
           (kind :send "send")
           (kind :wait "wait"))))

(defn- jvm-now []
  (let [os  (ManagementFactory/getOperatingSystemMXBean)
        gcs (ManagementFactory/getGarbageCollectorMXBeans)
        mem (.getHeapMemoryUsage (ManagementFactory/getMemoryMXBean))]
    {:at       (System/nanoTime)
     :cpu-ns   (if (instance? com.sun.management.OperatingSystemMXBean os)
                 (.getProcessCpuTime ^com.sun.management.OperatingSystemMXBean os)
                 0)
     :gc-ms    (reduce + (map #(max 0 (.getCollectionTime ^GarbageCollectorMXBean %)) gcs))
     :gc-count (reduce + (map #(max 0 (.getCollectionCount ^GarbageCollectorMXBean %)) gcs))
     :heap     (.getUsed mem)
     :heap-max (.getMax mem)
     :threads  (.getThreadCount (ManagementFactory/getThreadMXBean))}))

(defn jvm-data
  "The JVM's line, between two samples (jvm-now)."
  [before after]
  (let [wall (max 1 (- (:at after) (:at before)))
        mb   #(Math/round (/ (double %) 1048576.0))]
    {:cpu_pct     (r1 (* 100.0 (/ (double (- (:cpu-ns after) (:cpu-ns before))) wall)))
     :cpus        (.availableProcessors (Runtime/getRuntime))
     :gc_ms       (- (:gc-ms after) (:gc-ms before))
     :gc_count    (- (:gc-count after) (:gc-count before))
     :heap_mb     (mb (:heap after))
     :heap_max_mb (mb (:heap-max after))
     :threads     (:threads after)}))

(defonce ^:private last-jvm (atom nil))

(defonce ^{:doc "The last lines written: {:worlds {env data} :jvm data}, for
  the OpenTelemetry gauges (gensymbiosis.telemetry/watch-vitals!)."}
  latest (atom {:worlds {} :jvm nil}))

(defn log!
  "Write the lines for `worlds` ({env world}) and the JVM, and start
  counting afresh."
  [worlds]
  (let [lines (into {} (for [[env w] worlds]
                         [env (world-data env (world/take-stats! w) (world/state w))]))]
    (doseq [[env d] lines]
      (tel/log! {:level :info :id ::world :data d} (str "Vitals of " env)))
    (swap! latest assoc :worlds lines))
  (let [now (jvm-now)
        [before] (reset-vals! last-jvm now)]
    (when before
      (let [d (jvm-data before now)]
        (tel/log! {:level :info :id ::jvm :data d} "Vitals of the JVM")
        (swap! latest assoc :jvm d)))))

# Logs, traces and metrics

Logging goes through [Telemere](https://github.com/taoensso/telemere).
Jetty's SLF4J lines and `clojure.tools.logging` calls are routed into it too,
so everything comes out of one place, on stdout, in one of two formats:

| Variable | Values | Default |
| --- | --- | --- |
| `GENSYMBIOSIS_LOG_FORMAT` | `pretty`: one readable line per event, coloured by level. `json`: one JSON object per line. | `pretty` (`json` in docker compose) |
| `GENSYMBIOSIS_LOG_COLOR` | `auto` (colour in a terminal, and not when `NO_COLOR` is set), `always`, `never` | `auto` |
| `GENSYMBIOSIS_LOG_REQUESTS` | `true` logs a line per HTTP request | `false` |
| `GENSYMBIOSIS_OTEL` | `true` also sends logs, traces and metrics over OpenTelemetry | `false` |

A pretty line reads `16:18:51.724 INFO  gensymbiosis.system gensymbiosis
listening on 0.0.0.0:8080`, with the event's data after it and the cause chain
under an error. The same keys can go under `:telemetry` in `config.edn`.

With `GENSYMBIOSIS_OTEL=true`, the standard OpenTelemetry variables apply:
`OTEL_EXPORTER_OTLP_ENDPOINT` (default `http://localhost:4318`),
`OTEL_SERVICE_NAME` (default `gensymbiosis`), `OTEL_EXPORTER_OTLP_PROTOCOL`
(default `http/protobuf` here), `OTEL_METRIC_EXPORT_INTERVAL`
(default 10000 ms here) and the rest. What goes out:

- **Traces:** a span per HTTP request, named by route (`GET /api/life`).
- **Metrics:** `gensymbiosis.http.requests` and `gensymbiosis.http.duration`
  by method, route and status, gauges per world for hosts, infected,
  recovered, viruses and tick, and the vitals below as gauges
  (`gensymbiosis.world.ticks`, `gensymbiosis.world.tick_max`,
  `gensymbiosis.jvm.cpu_pct` and the rest).
- **Logs:** every log line, as an OpenTelemetry log record.

If nothing is listening at the endpoint, the app runs as usual and drops the
telemetry. It says so in one line, at most every 10 minutes, and starts
sending by itself once the collector is up, so the order you start them in
doesn't matter.

To look at it locally, start Grafana's all-in-one OpenTelemetry image
([grafana/otel-lgtm](https://github.com/grafana/docker-otel-lgtm): Grafana,
Prometheus, Tempo, Loki and a collector in one container, meant for
development, not production):

```
docker compose --profile observe up -d lgtm
GENSYMBIOSIS_OTEL=true clojure -M:run
```

Then open http://localhost:3000 (admin / admin) and the **gensymbiosis**
dashboard: infected robots, hosts and viruses by world, requests per second
and p95 latency by route, and a **Keeping up** row from the vitals. Logs are
under Explore, Loki, and traces under Explore, Tempo. With
the app in compose too, `GENSYMBIOSIS_OTEL=true docker compose --profile app
--profile observe up -d --build` points it at the `lgtm` container.

**On AWS.** Nothing in the code changes, only the environment:

- On ECS, set `GENSYMBIOSIS_LOG_FORMAT=json` and use the `awslogs` log
  driver. Each line lands in CloudWatch Logs as JSON, so Logs Insights can
  filter on `level`, `ns` or any key in `data`.
- For traces and metrics, point `OTEL_EXPORTER_OTLP_ENDPOINT` at a collector.
  On one small machine that can be the same `grafana/otel-lgtm` container
  (behind a password, not on the open internet). In AWS's own tools, the
  usual route is the AWS Distro for OpenTelemetry (ADOT) collector as a
  sidecar, sending traces to X-Ray and metrics to CloudWatch or Amazon
  Managed Prometheus.

Two caveats. Telemere calls its OpenTelemetry handler experimental. And
the dashboard uses the metric names this collector version gives them in
Prometheus (`gensymbiosis_world_hosts`, `gensymbiosis_http_requests_total`,
`gensymbiosis_http_duration_seconds_bucket` and so on); another collector or
version can name them differently. CI checks that they arrive, that
Grafana's query for a panel returns them, and that request spans reach
Tempo.

## Vitals: is the server keeping up?

Each world runs on its own thread: a battle step every 100 ms and a tick
every 500 ms. When the machine can't keep up, a world falls behind and the
game slows down for everyone watching it. To see that, the server writes
one log line a minute for each world and one for the JVM
(`gensymbiosis.vitals`; its docstring lists every field):

- **ticks** and **moves**: how many ticks and battle steps the world did in
  the minute. 120 ticks is full speed.
- **tick_avg / tick_max**, **move_avg / move_max**, **send_avg /
  send_max**: how long a tick, a battle step and sending the battlefield to
  the pages took, in ms.
- **tick_retries / move_retries**: steps thrown away and run again. A step
  runs inside `swap!` on the world's state; if another thread changed the
  world meanwhile, `swap!` would run the whole step again. Other threads
  (migration, gates, a pilot's order) change a world with `world/alter!`,
  which waits for the world's lock while a step is running, so this should
  stay at 0. Anything else means some code changes a world without
  `alter!`.
- **waits, wait_avg / wait_max**: those changes from other threads, and how
  long they waited for the world's lock (at most about one step).
- **behind_max**: the latest a tick started, in ms.
- The JVM's line: **cpu_pct** (100 is one whole core), **cpus**, **gc_ms**,
  **heap_mb**, **threads**.

In JSON mode a line looks like
`{"id":"gensymbiosis.vitals/world","msg":"Vitals of home","data":{"env":"home","ticks":120,"tick_max":11.2,...}}`.
In Logs Insights:

```
filter id = "gensymbiosis.vitals/world"
| stats avg(data.ticks) as ticks, max(data.tick_max) as longest_tick by data.env
```

**On AWS** the stack makes a CloudWatch dashboard, `Gensymbiosis-keeping-up`
(the `DashboardUrl` output links to it): the service's CPU and memory, the
JVM's CPU and GC, a table of every world, and charts of Home, all from the
log group with Logs Insights, so there are no custom metrics to pay for.
Each refresh of a Logs Insights widget scans the log group for the
dashboard's time range; at this log volume that's a fraction of a cent.

## Looking inside the running server (ECS Exec)

The service has ECS Exec on, so you can open a shell in the running task.
You need the AWS CLI and the
[Session Manager plugin](https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager-working-with-install-plugin.html)
on your machine. The cluster and service names are the stack's outputs.

```
TASK=$(aws ecs list-tasks --cluster <ClusterName> --service-name <ServiceName> --query 'taskArns[0]' --output text)
aws ecs execute-command --cluster <ClusterName> --task "$TASK" --container app --interactive --command "/bin/bash"
```

The image is a plain JRE, so there's no `jcmd` or `jstack`. Java is process
1, and a `SIGQUIT` makes it print every thread's stack to stdout without
stopping:

```
aws ecs execute-command --cluster <ClusterName> --task "$TASK" --container app --interactive --command "kill -3 1"
```

The dump lands in the log group as plain text, one line per log event,
between the JSON lines. To pull it out, filter the log group for the minute
around it, for example in Logs Insights:
`filter @message like /^"|^\tat |^   java.lang.Thread.State/`.

## Profiling (JFR)

The vitals say *which* world is slow; a profile says *which code*. The JVM's
own Flight Recorder (JFR) samples every thread's stack every 10-20 ms, and
records garbage collection, allocation and lock waits, for a percent or
two of CPU while it runs and nothing otherwise.

Admins start one at **/auth/profiles** (the Profiles tile on /auth): pick
how many minutes (1-120), and the `.jfr` file appears in the list when it
ends, or when **Stop now and keep it** is pressed, ready to download. Files
go to `GENSYMBIOSIS_PROFILES_DIR` (`/data/profiles` on the deployed server,
on EFS; a temporary folder otherwise), and the last six are kept. A 30-minute
recording is around 100 MB, a quarter of that gzipped.

Reading one, with the JDK's `jfr` tool:

```
jfr view hot-methods FILE        # where the CPU goes, by method
jfr view allocation-by-class FILE
jfr view gc-pauses FILE
jfr summary FILE                 # which events, how many
```

or open it in [JDK Mission Control](https://adoptium.net/jmc/) for flame
graphs. Clojure code shows up as classes like
`gensymbiosis.battle$step_sized$fn__1234`, so the hot-methods view mostly
shows `clojure.lang` internals; grouping samples by the nearest
`gensymbiosis` frame on each stack says more.

Without the admin page (on the deployed server, through ECS Exec), the file
can be pulled out compressed:

```
aws ecs execute-command --cluster <ClusterName> --task "$TASK" --container app --interactive \
  --command "bash -c 'gzip -c /data/profiles/FILE | base64 -w0'" > FILE.gz.b64
```

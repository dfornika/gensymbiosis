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
  by method, route and status, and gauges per world for hosts, infected,
  recovered, viruses and tick.
- **Logs:** every log line, as an OpenTelemetry log record.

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
and p95 latency by route, and the logs. Traces are under Explore, Tempo. With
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

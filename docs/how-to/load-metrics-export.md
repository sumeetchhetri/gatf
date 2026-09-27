---
title: Stream load metrics
sidebar_position: 34
---

# Stream load metrics to Grafana, Prometheus or InfluxDB

While a load-engine test (a case with `perfConfig`) runs, GATF can push its metrics to your monitoring stack, so the load sits on the same dashboard as the system under test. Three protocols are built in, with no extra dependency:

| `type` | Protocol | Typical URL |
|---|---|---|
| `otlp` | OTLP metrics, HTTP/JSON (OpenTelemetry Collector, Grafana Alloy, any OTLP backend) | `http://collector:4318/v1/metrics` |
| `prometheus` | Prometheus remote-write 1.0 (protobuf + snappy; Prometheus with `--web.enable-remote-write-receiver`, Mimir, Thanos, VictoriaMetrics) | `http://prometheus:9090/api/v1/write` |
| `influx` | InfluxDB line protocol, nanosecond timestamps (v2 API or v1 `/write`) | `http://influx:8086/api/v2/write?org=acme&bucket=load&precision=ns` |

Export is off by default. Add a `loadMetrics` block with at least one exporter to turn it on:

```json title="gatf-config-metrics.json"
{
  "baseUrl": "http://localhost:8880",
  "testCaseDir": "tests",
  "outFilesDir": "out-load",
  "loadMetrics": {
    "intervalMs": 5000,
    "tags": { "team": "checkout" },
    "exporters": [
      { "type": "otlp", "url": "http://localhost:4318/v1/metrics" },
      { "type": "prometheus", "url": "http://localhost:9090/api/v1/write" },
      {
        "type": "influx",
        "url": "http://localhost:8086/api/v2/write?org=acme&bucket=load&precision=ns",
        "headers": { "Authorization": "env:INFLUX_AUTH" }
      }
    ]
  }
}
```

```bash
export INFLUX_AUTH="Token $INFLUX_TOKEN"
gatf test gatf-config-metrics.json
```

The same block in an XML config:

```xml title="gatf-config-metrics.xml"
<gatf-execute-config>
  <baseUrl>http://localhost:8880</baseUrl>
  <testCaseDir>tests</testCaseDir>
  <loadMetrics>
    <intervalMs>5000</intervalMs>
    <exporters>
      <exporters>
        <type>prometheus</type>
        <url>http://localhost:9090/api/v1/write</url>
      </exporters>
    </exporters>
  </loadMetrics>
</gatf-execute-config>
```

## What is pushed

The load engines report their throughput, latency and errors once, when they finish; while they run, GATF streams progress. A live view inside GATF can subscribe to the same stream in process.


Every interval while the engine runs: `gatf_load_running` (1), `gatf_load_active_users` (`perfConfig.connections`), `gatf_load_elapsed_seconds` and, with a `rate`, `gatf_load_target_rps`. When the engine finishes, the final values come from the same summary the report shows:

| Metric | Kind | From the summary |
|---|---|---|
| `gatf_load_requests_total` | counter | `total_requests` |
| `gatf_load_rps` | gauge | `rps` |
| `gatf_load_latency_ms` | summary: quantiles 0.5, 0.9, 0.99 and 1 (the maximum), count, sum | `lat_p50_ms`, `lat_p90_ms`, `lat_p99_ms`, `lat_max_ms`, `lat_avg_ms` |
| `gatf_load_latency_avg_ms` | gauge | `lat_avg_ms` |
| `gatf_load_errors_total{kind="transport"}` / `{kind="http"}` | counter | `transport_errors` / `non_2xx` |
| `gatf_load_metrics_dropped_total` | counter | snapshots the queue dropped |

A value the engine did not report is left out. Prometheus gets the summary as `gatf_load_latency_ms{quantile="0.99"}`, `gatf_load_latency_ms_sum` and `gatf_load_latency_ms_count`; InfluxDB gets one `gatf_load_latency_ms` line with `p50`, `p90`, `p99`, `max`, `count` and `sum` fields.

Every point carries the tags `run` (`runId`, else the `GATF_RUN_ID` environment variable, else an id made once per process), `scenario` (the case name), `endpoint` (method and path, for example `GET /api/users`), `target` (scheme, host and port), `tool` (the engine that ran), and your own `tags`. A second result from a compare environment also gets `result=1`.

## Failures and secrets

- An exporter that is down, slow, stalls mid-response or answers an error never fails the run; it holds up the exporters after it by at most `timeoutMs` per push. Each failure is counted; the first one, then every 20th, is logged with the exporter's name and host. The pushes and failures per exporter are added to the case's result as `metrics_export`.
- Pushes go through a bounded queue (`queueCapacity`, default 256 snapshots). When the queue is full or an exporter falls behind, snapshots are dropped and counted (`gatf_load_metrics_dropped_total`); the final snapshot always gets through. Each push, response included, is cut off after `timeoutMs`, so the end of a case waits at most `timeoutMs` per exporter plus half a second for the last push.
- Write credentials as `env:NAME` header values, or with a [secret reference](secrets.md) such as `Bearer ${secret:OTLP_TOKEN}` (env, file or Vault); they are resolved when the case starts and never logged or reported. Values of credential-like headers (`Authorization`, `*Token*`, `*Key*`, `Cookie`, ...) and of credential-like query parameters in an exporter URL are masked wherever they could appear. Tags never carry a URL's query string or user-info. Do not put secrets in `tags`.
- In a distributed run every node pushes its own share; set `runId` so they share one `run` tag.

All fields are in the [configuration reference](../reference/configuration.md#loadmetricsconfig).

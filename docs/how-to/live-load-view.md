---
title: Watch a load run live
sidebar_position: 51
---

# Watch a load run live in the web console

The **Execute** page of the web console (`gatf ui`, then `/app`) shows a **Live load** panel in API mode: charts of throughput, latency percentiles (p50, p90, p99, max), errors, error rate and active users, with your [SLO thresholds](slo-thresholds.md) drawn as dashed reference lines, and a table of each finished load case's numbers.

## Run it

Take the load case and config from [First load test](../guide/getting-started/first-load-test.md) and add thresholds to the config:

```json title="gatf-config-load.json"
{
  "baseUrl": "http://127.0.0.1:9080",
  "testCaseDir": "load",
  "outFilesDir": "out-load",
  "slo": { "thresholds": "p99 < 50ms; rps >= 1000; error_rate <= 1%" }
}
```

```bash
gatf ui 9080 .
```

1. Open `http://127.0.0.1:9080/app`, select `gatf-config-load.json` as the active config, and go to **Execute**.
2. Switch to **API**. The Live load panel appears and says `connected`.
3. Select `health-load.xml` and click **Run**.

While the case runs, the panel says `1 case(s) running` and the **Active users** chart follows the case's `connections`. When the case ends, throughput, latency and errors get their point, and the table shows `wperfk` with the requests, rps, average, p50/p90/p99/max latency and transport and HTTP errors. The lines `p99 < 50ms`, `rps >= 1000` and `error_rate <= 1%` sit on the latency, throughput and error-rate charts. Hover a chart to read the values at a point.

## What the numbers are

- The panel reads the same in-process metric stream as [load metrics export](load-metrics-export.md); nothing extra is measured. You do not need a `loadMetrics` block: an open panel turns sampling on for the cases that start while it is open (and for 60 seconds after you leave), so open it before you click **Run**.
- The load engine reports throughput, latency and errors when a case ends, so each finished case (each repetition, in a load-testing loop) adds one point. Active users and the target rate (`rate`) update at the sampling interval while the case runs (`loadMetrics.intervalMs`, 5 seconds by default).
- The table's numbers are the case summary's (`total_requests`, `rps`, `lat_*_ms`, `transport_errors`, `non_2xx`) unchanged; hover a cell for the exact value. A number the engine did not report (percentiles from the wrk family without `<latency>true</latency>`) is shown as `–`. The error rate is (transport + HTTP errors) / requests of that one case. The SLO gate pools `errors` and `error_rate` over every case of the run, so with several cases the `errors` and `error_rate` lines are a per-case guide, not the gate's verdict.
- A threshold scoped to some cases (`login*: p99 < 1s`) is drawn once a case whose `name` matches shows up. Give load cases a `name` when you scope thresholds: an unnamed case is shown as `METHOD /path`, while the SLO gate matches it as `METHOD url` as written in the case, so a scope for an unnamed case may not draw its line. `p95` has no series of its own (most engines report p90 and p99 only), but its line is drawn on the latency chart. If the thresholds do not parse, the panel says so and draws none; the run itself fails on them before any load starts.
- The final pass or fail is the report's [SLO section](slo-thresholds.md#outputs-and-exit-codes); the lines are a guide while the run goes.

## Behind the panel

The panel is fed by `GET /loadlive`, a Server-Sent Events stream with the same login and origin rules as every console route; see [Server REST API](../reference/rest-api.md#loadlive). A dropped connection resumes where it stopped while the page stays open; leaving the Execute page and coming back starts with an empty panel (the report has every case). Two runs of the same case that start within a second of each other count their users once.

---
title: "Module 3b: The live load view"
sidebar_label: "3b. Live load view"
sidebar_position: 5
---

# Module 3b: The live load view

**Track:** Load · **Time:** 40 minutes (lesson 20, lab 20) · **Lab:** [`live-load-view`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/live-load-view)

## Objectives

After this module you can:

- watch throughput, latency percentiles, errors and active users while a load case runs, in the web console;
- see your SLO thresholds as reference lines, including one scoped to a case by name;
- read the same live feed without a browser, from the console's `/loadlive` stream;
- tell what the live view shows from what decides the run (the SLO gate).

It builds on [module 3](load-and-slos.md): the same load case and thresholds, watched while they run.

## Lesson

### Where the live view is

`gatf ui` starts the web console. Its **Execute** page, in **API** mode, has a **Live load** panel: charts of throughput (requests per second), latency (p50, p90, p99, max), errors, error rate and active users, and a table with each finished load case's numbers. Your config's `slo.thresholds` are drawn on the charts as dashed lines.

```bash
gatf ui 9080 .
```

Open `http://127.0.0.1:9080/app`, pick the config, go to **Execute**, switch to **API**: the panel says `connected`. Select the load file and click **Run**. While the case runs the panel says `1 case(s) running`; when it ends, the throughput, latency and error charts get their point and the table gets a row.

The live view does not happen in `gatf test`. It is the console's view of a run you start from the console.

### What feeds it

The panel reads `GET /loadlive`, a Server-Sent Events stream. It starts with a `hello` event that carries the selected config's thresholds, parsed, then one event per sample of a running load case:

```text
event: hello
data: {"thresholds":[{"text":"p99 < 50ms","metric":"p99","kind":"latency","op":"<","limit":50.0,"limitText":"50ms"}, ...],"seq":0}

id: 1
data: {"seq":1,"phase":"running","scenario":"Products under load","tool":"wperfk","running":true,"users":10,"elapsedS":0.0,"results":[]}

id: 3
data: {"seq":3,"phase":"final","scenario":"Products under load","tool":"wperfk","running":false,"results":[{"requests":26103,"rps":5220.6,"p50Ms":1.74,"p90Ms":2.81,"p99Ms":4.58,"maxMs":21.4,"transportErrors":0,"httpErrors":0}]}
```

- `running` frames come at the sampling interval while the engine runs: active users, elapsed time and, for an open-model case, the target rate. The interval is `loadMetrics.intervalMs` (5 seconds by default), so a short case may show only one or two.
- The `final` frame is the case summary, unchanged: the same numbers as the report and `gatf-slo.json`.
- Sampling is on only while a view is connected (and for 60 seconds after), so open the panel, or the stream, before you click **Run**.

### Thresholds, scoped by name

A threshold without a prefix is drawn on every chart it applies to. `Products*: max < 1s` applies only to cases whose `name` matches `Products*`, and its line appears once such a case shows up. So give load cases a `name`: a scoped threshold can't find a case by its URL.

```json title="gatf-config.json"
{
  "baseUrl": "http://127.0.0.1:8090/",
  "testCaseDir": "load",
  "outFilesDir": "out",
  "loadMetrics": {
    "intervalMs": 1000
  },
  "slo": {
    "thresholds": "p99 < 50ms; error_rate <= 1%; rps >= 500; Products*: max < 1s"
  }
}
```

A `loadMetrics` block with no exporters pushes nothing anywhere; here it only sets the sampling interval to one second.

### The lines are a guide, the gate decides

The panel shows where a run is heading. Whether it passed is the report's SLO section, exactly as in module 3: `gatf-slo.json`, and exit code `3` from `gatf test` when a threshold is breached. If a threshold doesn't parse, the panel says so and draws nothing, and the run itself fails on it before any load starts.

One thing to know before you start: the console writes the config you run back to disk with every default filled in. Keep your config in version control, or work on a copy, so you can see what changed.

## Lab

Folder: `sample-project/training/live-load-view`. Start the [training shop](index.md#start-the-training-shop) and install the load engine once with `gatf tools install wperfk`.

1. From `start/`, run `gatf ui 9080 .` and open `http://127.0.0.1:9080/app`. Pick `gatf-config.json`, go to **Execute**, switch to **API**, select `products-load.xml` and click **Run**. The table gets a row, but no dashed lines appear: the config has no thresholds.
2. In `load/products-load.xml`, rename the case **Products under load**.
3. In `gatf-config.json`, add the `slo` block with the four thresholds above and a `loadMetrics` block with `"intervalMs": 1000`. Restart `gatf ui` and run again: the four lines appear, `Products*: max < 1s` on the latency chart.
4. Watch the same feed without the panel. In a second terminal, before you click **Run**:

   ```bash
   curl -N http://127.0.0.1:9080/loadlive
   ```

   Find the `hello` event with your thresholds, the `running` frames and the `final` frame with the case's numbers. Stop `curl` with Ctrl-C.
5. Run the same config with `gatf test`: it prints `SLO: 4 threshold(s) met`, and `out/gatf-slo.json` lists `Products*: max < 1s`.
6. Check your work: `java tools/training/TrainingLabs.java verify live-load-view`. It starts `gatf ui` itself, records `/loadlive` while it runs the case from the console, checks the feed, then runs `gatf test`.

As in module 3, `verify` runs against recorded wperfk output (about 5,200 requests per second, p99 4.58 ms), so the numbers are the same on every machine.

## Self-check

1. You open the Execute page after clicking **Run**. Why might the charts stay empty for this run?
2. Which frame carries the numbers that end up in the report?
3. `Products*: max < 1s` is in the config, but its line never appears. What is the likely cause?
4. Every line stays under its threshold, yet `gatf test` exits `3`. Can that happen, and where do you look?
5. Why does a 5 second case show only one or two `running` frames with the default settings?

### Answers

1. Sampling starts only for cases that begin while a view is connected; open the panel (or the stream) first.
2. The `final` frame: the case summary, with requests, rps, latency percentiles and errors.
3. No case is named to match `Products*` (an unnamed case shows as `GET /api/products` and is not matched by name).
4. Yes: the gate pools `errors` and `error_rate` over every load case of the run, while the lines are per case. `gatf-slo.json` has the verdict and the actual values.
5. Samples come every `loadMetrics.intervalMs`, 5 seconds by default; set it lower (at least 250 ms) for short cases.

## Next

[Module 7: Extending with plugins](extending-with-plugins.md) adds your own load engine, which the live view shows like any other. Going further: [watch a load run live](../how-to/live-load-view.md), [load metrics export](../how-to/load-metrics-export.md) for Prometheus, InfluxDB or OTLP, [SLO thresholds](../how-to/slo-thresholds.md).

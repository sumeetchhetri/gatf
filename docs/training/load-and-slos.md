---
title: "Module 3: Load and SLOs"
sidebar_label: "3. Load and SLOs"
sidebar_position: 4
---

# Module 3: Load and SLOs

**Track:** Load · **Time:** 50 minutes (lesson 30, lab 20) · **Lab:** [`load-slos`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/load-slos)

## Objectives

After this module you can:

- turn an API case into a load test with a `perfConfig` block;
- read the numbers a load engine reports;
- write SLO thresholds that make a load run pass or fail;
- tell a failed test (exit `1`) from a breached threshold (exit `3`).

## Lesson

### One case, many requests

An API case with a `perfConfig` block is handed to a load engine instead of being sent once:

```xml title="load/products-load.xml"
<TestCases>
  <TestCase>
    <name>Products under load</name>
    <url>api/products</url>
    <method>GET</method>
    <expectedResCode>200</expectedResCode>
    <perfConfig>
      <type>wperfk</type>
      <connections>10</connections>
      <threads>2</threads>
      <durationSeconds>5</durationSeconds>
      <latency>true</latency>
    </perfConfig>
  </TestCase>
</TestCases>
```

This keeps 10 connections busy on 2 threads for 5 seconds, as fast as the server answers. `latency` asks for the latency distribution (p50, p90, p99), which the thresholds below need. `<rate>500</rate>` would send a constant 500 requests per second instead: a closed model (fixed connections) finds the capacity, an open model (fixed rate) shows how latency behaves at a given load ([open-model load](../how-to/open-model-load.md)).

`wperfk` is the default engine: GATF downloads it on first use and checks its SHA-256 ([load tools](../load-tools.md)). `vegeta`, `autocannon`, `wrk` and `wrk2` are the other built-ins, and module 7 adds your own.

### Reading the numbers

The run's report and `index.data.json` hold the same keys for every engine: `total_requests`, `rps`, `lat_avg_ms`, `lat_p50_ms`, `lat_p90_ms`, `lat_p99_ms`, `lat_max_ms`, `transport_errors` and `non_2xx`. Look at p99 rather than the average: the average hides the slow requests users notice.

### SLO thresholds turn numbers into a gate

On its own a load case passes whatever the numbers are. An `slo` block in the config sets the limits:

```json title="gatf-config.json"
{
  "baseUrl": "http://127.0.0.1:8090/",
  "testCaseDir": "load",
  "outFilesDir": "out",
  "slo": {
    "thresholds": "p99 < 50ms; error_rate <= 1%; rps >= 500; Products*: max < 1s",
    "abortEarly": false
  }
}
```

Each threshold is `[case-glob:] metric op value`. Without a glob it covers every load case of the run; `Products*:` scopes one to the cases whose name matches. The metrics are the latency percentiles, `avg`, `max`, `error_rate`, `errors` and `rps` ([SLO thresholds](../how-to/slo-thresholds.md) has the full syntax and how several samples combine).

After the run GATF prints every threshold with its actual value and writes `gatf-slo.json` and `gatf-slo-junit.xml`:

```text
  SLO: 1 of 1 threshold(s) breached
    p99 < 2ms: actual 4.58ms (Products under load) FAIL
  Exit 3: SLO thresholds breached (see gatf-slo.json).
```

| Exit code | Means |
|---|---|
| `0` | every test passed and every threshold was met |
| `1` | a test failed (or the run aborted) |
| `3` | every test passed, but a threshold was breached |

CI treats `1` and `3` alike (the job fails), while a person reading the log knows whether the system is broken or slow.

## Lab

Folder: `sample-project/training/load-slos`. Start the [training shop](index.md#start-the-training-shop), and set up the load engine once with `gatf tools install wperfk`.

1. From `start/`, run `gatf test`: the case passes, but it sent one request.
2. Add the `perfConfig` block from the `TODO` (wperfk, 10 connections, 2 threads, 5 seconds, with the latency distribution) and run again. Find `rps` and `lat_p99_ms` in the report.
3. Add an `slo` block to `gatf-config.json` with four thresholds: p99 under 50 ms, an error rate of at most 1 %, at least 500 requests per second, and a `max` under 1 second for the `Products*` cases. Run: the summary ends with `SLO: 4 threshold(s) met` and the exit code is `0` (`echo $?`).
4. Create `gatf-config-breach.json`, a copy of the config whose only threshold is `p99 < 2ms`. Run `gatf test gatf-config-breach.json`: the test passes, the threshold is breached, and the exit code is `3`. Open `out/gatf-slo.json` and find the breach.
5. Check your work: `java tools/training/TrainingLabs.java verify load-slos`.

Your numbers depend on your machine. In CI, and in `verify`, the lab runs against the output wperfk recorded on a reference machine (p99 4.58 ms, about 5,200 requests per second), so the thresholds above behave the same everywhere. If your own run breaches `rps >= 500`, your machine is busy: that is what the gate is for.

## Self-check

1. What does `<latency>true</latency>` add, and which thresholds need it?
2. Why is `p99 < 50ms` a better gate than `avg < 50ms`?
3. A load run prints every test as passed and exits `3`. What happened?
4. What is the difference between `connections` and `rate`?
5. How do you apply a threshold to some load cases only?

### Answers

1. The latency distribution (p50, p90, p99); with the wrk family of engines, the percentile thresholds need it.
2. The average hides the slowest requests; p99 bounds what 99 % of requests see.
3. The tests passed but at least one SLO threshold was breached; `gatf-slo.json` lists it.
4. `connections` fixes how many requests are in flight (closed model); `rate` fixes how many start per second (open model).
5. Prefix it with a case-name glob: `Products*: max < 1s`.

## Next

[Module 7: Extending with plugins](extending-with-plugins.md) writes your own load engine. [Module 3b: The live load view](live-load-view.md) watches this run while it goes. Going further: [load testing](../how-to/load-testing.md) (concurrent users), [load metrics export](../how-to/load-metrics-export.md), [elastic workers](../how-to/elastic-workers.md).

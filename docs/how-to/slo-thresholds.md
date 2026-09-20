---
title: SLO thresholds
sidebar_position: 28
---

# Fail a load run on SLO thresholds

A load-engine test (a case with `perfConfig`, see [First load test](../guide/getting-started/first-load-test.md)) records latency, throughput and errors, but on its own it passes whatever the numbers are. An `slo` block in the executor config turns those numbers into a gate: when a threshold is breached, `gatf test` exits `3`, the breach is listed in the report, and CI gets JUnit and JSON output for it.

## Add thresholds

```json title="gatf-config-load.json"
{
  "baseUrl": "http://127.0.0.1:9080",
  "testCaseDir": "load",
  "outFilesDir": "out-load",
  "slo": {
    "thresholds": "p95 < 300ms; p99 < 1s; error_rate <= 1%; rps >= 200; Health*: max < 2s",
    "abortEarly": false
  }
}
```

```bash
gatf test gatf-config-load.json
```

When the numbers are within the thresholds, the summary ends with `SLO: 5 threshold(s) met` and the exit code is `0`. With a tight threshold, for example `p95 < 1ms`, the same run prints the breach and exits `3`:

```text
  1 passed (5.7s)

  SLO: 1 of 1 threshold(s) breached
    p95 < 1ms: actual 2.81ms (Health under load) FAIL
  Exit 3: SLO thresholds breached (see gatf-slo.json).
```

## Threshold syntax

Each threshold is `[case-glob:] metric op value[unit]`; separate them with `;`, `,` or new lines.

| Metric | Meaning | Units |
|---|---|---|
| `p50` (`median`), `p90`, `p95`, `p99`, `avg` (`mean`), `max` | latency | `ms` (default), `s`, `us` |
| `error_rate` | (transport errors + non-2xx/3xx responses) / requests | a fraction (`0.01`) or `%` (`1%`) |
| `errors` | transport errors + non-2xx/3xx responses | a count |
| `rps` (`throughput`) | requests per second | none, `rps` or `/s` |

Operators are `<`, `<=`, `>`, `>=`, or `lt`, `le`, `gt`, `ge`, which saves escaping `<` in an XML config (`<thresholds>p95 lt 300ms</thresholds>`). A threshold without a scope is global: it covers every load-engine case of the run. With a scope (`Health*: max < 2s`) it covers the cases whose `name` matches the glob (`*` and `?`; a name with `,` or `;` cannot be used, since those separate thresholds); a case without a name is matched as `METHOD url` without the query string. A threshold GATF cannot parse fails the run before any load starts.

## How several samples are combined

Every load-engine case (and, in a load-testing loop, every repetition of it) is one sample. Percentiles cannot be merged from summaries, so GATF combines samples conservatively:

- `p50`, `p90`, `p95`, `p99`, `max` and `rps`: every sample must meet the threshold, and the worst one is reported;
- `avg`: the request-weighted mean;
- `errors`: the sum, and `error_rate`: total errors over total requests.

`p95` comes from the engine when it reports one (vegeta does). wperfk, wrk, wrk2 and autocannon report `p90` and `p99` but no `p95`, so GATF uses `p90 <= p95 <= p99`: `p95 < 300ms` passes when `p99` is below 300 ms and fails when `p90` is already at or above it; in between, the linear estimate `p90 + 5/9 × (p99 − p90)` decides, and the result says `p95 estimated`. The wrk family reports percentiles only with `<latency>true</latency>` in `perfConfig`.

A metric that a load case's engine did not report breaches its threshold by default; set `"onMissing": "ignore"` to list it as not evaluated instead. A threshold that no load case matched (for example a `--grep` or shard slice without load cases) is listed as not evaluated and never fails the run.

## Stop early

With `"abortEarly": true`, once a threshold is lost for good, GATF starts no further load-engine case (each one is reported as skipped with the threshold that stopped it) and no further load-testing iteration. A breach is final for the per-sample metrics (`p50` to `max`, `rps`) and for `errors` with `<` or `<=`; `avg` and `error_rate` never abort a run, because later samples can bring them back.

## Outputs and exit codes

- `gatf-slo.json` and `gatf-slo-junit.xml` in the out folder: every threshold with its actual value, and one JUnit testcase per threshold (a breach is a `<failure>`). `--reporter` selects them like the other CI reports (`json`, `junit`, `none`).
- An **SLO** section in the run's report, with every threshold and its breaches.
- On GitHub Actions, one `::error` annotation per breach.

| Exit code | When |
|---|---|
| `0` | every test passed and every threshold was met |
| `1` | a test failed or the run aborted (breaches are still printed and written) |
| `3` | every test passed but an SLO threshold was breached |

Exit code `3` comes from `gatf test` (and `-executor`). In runs started from the web console or the Maven plugin, the breaches are in the report but do not fail the run. In a distributed load test, thresholds are evaluated on the coordinator's own load cases only.

Every field of the `slo` block is in the [configuration reference](../reference/configuration.md#sloconfig).

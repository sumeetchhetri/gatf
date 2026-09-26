---
title: Open-model load stages
sidebar_position: 32
---

# Open-model load stages

A plain `perfConfig` is a **closed model**: a fixed number of `connections` send requests as fast as the server answers, so a slow server gets less traffic. Real users don't wait for each other. An **open model** sets the *arrival rate* (requests per second) instead, and keeps sending at that rate however slow the server gets, which is how queues and timeouts show up.

Add `stages` to a case's `perfConfig`. The stages run in order. Without a `type`, a staged case runs on `wperfk`; `type` `none` still turns the load test off, stages included.

| `type` | What it does | Fields |
|---|---|---|
| `constant` | Holds `rate` for `durationSeconds` | `rate`, `durationSeconds` |
| `ramp` | Goes linearly from `from` to `rate` | `from` (default: the previous stage's rate, or 1), `rate`, `durationSeconds` |
| `step` | `steps` equal stairs from `from` to `rate` | `from`, `rate`, `steps` (default 4), `durationSeconds` |
| `spike` | Jumps straight to `rate`, usually for a few seconds | `rate`, `durationSeconds` |

Every field is listed in the [test case model](../reference/test-case-model.md#loadstage).

## Example: ramp, hold, spike

```json title="tests/checkout-stages.json"
[
  {
    "name": "GET /items under an open model",
    "method": "GET",
    "url": "/items",
    "perfConfig": {
      "type": "wperfk",
      "connections": 200,
      "stages": [
        { "type": "ramp", "durationSeconds": 30, "from": 10, "rate": 200 },
        { "type": "constant", "durationSeconds": 60, "rate": 200 },
        { "type": "spike", "durationSeconds": 10, "rate": 1000 }
      ]
    }
  }
]
```

```bash
gatf test gatf-config.json --grep "open model"
```

The same case in an XML test file:

```xml
<TestCases>
  <TestCase>
    <name>GET /items under an open model</name>
    <method>GET</method>
    <url>/items</url>
    <perfConfig>
      <type>wperfk</type>
      <connections>200</connections>
      <stages>
        <stage><type>ramp</type><durationSeconds>30</durationSeconds><from>10</from><rate>200</rate></stage>
        <stage><type>constant</type><durationSeconds>60</durationSeconds><rate>200</rate></stage>
        <stage><type>spike</type><durationSeconds>10</durationSeconds><rate>1000</rate></stage>
      </stages>
    </perfConfig>
  </TestCase>
</TestCases>
```

## How each engine runs it

GATF turns the stages into constant-rate runs of the engine, one after another. A `ramp` becomes up to 10 equal runs (at least 1 second each) at the ramp's rate at the middle of each run, so the planned request count matches a smooth ramp up to rounding each run's rate to a whole number (noticeable only on short, low-rate ramps; the summary's targets are the rounded plan). A `step` is one run per stair. Each run is a separate engine process, so very short runs (a ramp under 10 seconds gives 1-second runs) include the engine's start-up and are less exact than long ones.

| Engine | Each run gets |
|---|---|
| `wperfk` (default) | `-R <rate> -d <s>s --json` (the JSON summary is parsed) |
| `wrk2` | `-R <rate> -d <s>s` |
| `vegeta` | `-rate <rate> -duration <s>s` |
| `autocannon` | `--overallRate <rate> -d <s>` |

`wrk` has no arrival-rate mode, and a [plugin engine](plugins.md) has no rate mapping, so a case with `stages` on either fails with a message that says so; it never runs closed-loop instead. If the wperfk or wrk2 binary is missing, the usual [vegeta fallback](../load-tools.md) runs the same rates, and the report says so.

`connections` still caps how many requests can be in flight. Give the engine enough for the peak: about the peak rate times the slowest expected response time in seconds (1000/s at 200 ms needs 200).

## The summary

The case's report starts with one row per stage:

```text
Open-model stages on wperfk (achieved vs target arrival rate, tolerance 10 %)
stage type      seconds     target/s   achieved/s      pct  ok
1     ramp           30       105.00       104.10    99.1%  yes
2     constant       60       200.00       198.70    99.4%  yes
3     spike          10      1000.00       951.20    95.1%  yes
```

`target/s` is the planned average rate of the stage, `achieved/s` what the engine measured (wperfk `requests_per_sec`, vegeta's attack `rate`, wrk2 and autocannon requests per second), and `ok` is `yes` within 10 %. A stage marked `NO` means the load generator could not keep up (more `connections` or threads, or a bigger machine), not that the server failed. The engine output of every run follows the table. Each result row also carries `stage`, `stage_type`, `target_rps`, `achieved_rps` and the stage's `stage_target_rps`, `stage_achieved_rps`, `stage_achieved_pct` and `stage_rate_ok`, next to the usual latency and error keys. Missing a target does not fail the case on its own; a run that gets no responses at all, or stops on wperfk's `--bailout`, does. With [compare environments](compare-environments.md) on, each environment gets its own table and rows carry `env_index`.

Cookie, Authorization and API-key header values are masked in this report and in the case's curl command, where they appear after the header name.

## Load-test a recorded flow with its session

`gatf import flow network.har` (or **⚡ Load test this flow** in the Trace Viewer) keeps the recorded `Cookie` headers on every step, since the load engines have no cookie jar. Besides `<name>-load.xml` (one load case per step) it writes:

- `<name>-load.users.xml`: the same flow as plain API cases;
- `<name>-load.users.loadconfig`: the concurrent-users settings (users, duration).

Run `<name>-load.users.xml` on its own from the Execute view, or pass its settings on the command line, and that run replays the flow with those users. `--load-config` then runs only `<name>-load.users.xml` (when it is inside `testCaseDir`), so the per-step load cases are not replayed by every user. `gatf-config` is not changed:

```bash
gatf test gatf-config.json --load-config tests/checkout-load.users.loadconfig
```

The recorded cookies are stored in plain text in these test files, and `<name>-load.users.xml` is a normal test file, so a run of the whole suite replays the recorded flow once. Delete the `Cookie` headers (or the file) if that is not wanted. A `.loadconfig` may hold only `loadTestingEnabled`, `concurrentUserSimulationNum`, `loadTestingTime`, `concurrentUserRampUpTime` and `loadTestingReportSamples`.

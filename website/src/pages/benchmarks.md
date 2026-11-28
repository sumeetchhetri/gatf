---
title: Benchmarks
description: GATF next to Playwright, newman and k6 on one machine against one app, with the method and how to rerun it.
---

# Benchmarks

GATF runs next to the tool you might use instead for the same job:

- **UI:** GATF (seleasy) and Playwright.
- **API:** GATF and Postman's newman.
- **Load:** GATF with wperfk, its default engine, and k6.

Both tools in a pair run the same steps against the same small app, on the same machine, one after the other. The table shows only what was measured. A tool that could not run on the machine has a row that says why, and no number.

## Method

The bench is `tools/bench/run.sh compare` in the GATF repository. It starts one fixture app (Node's `http` module, on `127.0.0.1`) and generates every suite from one spec, so both tools send the same requests and check the same things.

| Suite | What each tool does | Metric |
|---|---|---|
| UI | 5 tests in a row, headless Chrome, one browser at a time, trace and video off. Each test signs in, waits for the welcome text, adds 3 items to a list and checks the counter. | Wall clock of the whole command, from start to exit |
| API | 500 requests in a row: GET `/api/items/<n>` and POST `/api/items`, alternating. Each request checks its status code and two JSON values. | Wall clock of the whole command, from start to exit |
| Load | GET `/api/health` for 15 seconds from 10 connections (wperfk, 2 threads) or 10 VUs (k6), as fast as the app answers, with no rate limit | Each tool's own figures: requests per second, p50 and p99 latency |

Each tool runs once without timing (the warm-up), then 5 timed runs. The table gives the median, the fastest and slowest runs, and how many runs were valid. A run counts only if all its checks passed and, for load, it had no errors and no non-2xx responses. Wall clock includes starting the tool (a JVM for GATF, Node for Playwright and newman), so short suites mostly measure start-up.

Each tool runs the way its users run it by default, so the pairs differ in these ways:

- **Start-up and reports.** Wall clock includes starting the tool (a JVM for GATF, Node for Playwright and newman), so short suites mostly measure start-up. GATF also writes its usual reports (HTML, JUnit, JSON and others) inside that time; newman writes one JSON report and Playwright one JSON report.
- **Browser per test.** By default each seleasy script opens its own browser (`open chrome`); Playwright starts one browser and gives each test a new context. The **GATF (browserContexts: worker)** row runs GATF the Playwright way: one browser, a fresh context per script.
- **Value checks.** GATF compares JSON values as text (`1` matches `"1"`); newman's `eql` also checks the type. A wrong value, status or missing field fails on both.
- **Chrome.** With `BENCH_CHROME` set, both tools start that binary; without it, Playwright uses the installed Google Chrome and GATF the Chrome that Selenium Manager finds.

## Results

<!-- bench:table:start -->

**this machine.** Run 2026-11-28T09:51:32Z · 5 timed runs per tool after one untimed warm-up · medians.

**Machine:** Apple M5 Max × 18 · 48 GB · Darwin 27.2.0 arm64

**Versions:** GATF 6.0 · Java openjdk 25 · Node v25.2.1 · Chrome Google Chrome 158.0.8127.37 · Playwright 1.65.1 · newman 6.2.3 · k6 k6 v2.4.0 (commit/devel, go1.27.4, darwin/arm64) · wperfk 0.1-alpha [kqueue]

**Workload:** UI: 5 tests (sign in, add 3 items, check the counter), headless Chrome, serial, trace off; API: 500 requests (half GET with 2 value checks, half POST with 2 value checks), serial; Load: GET /api/health, 10 connections / VUs, 15 s, no rate limit; all against one Node fixture app on 127.0.0.1, on the same machine as the tools

| Suite | Tool | Metric | Median | Min – max | Valid runs | Note |
|---|---|---|---|---|---|---|
| UI, 5 tests | GATF | wall clock, whole run | 7854.2 ms | 7732.3 ms – 8017.9 ms | 5/5 |  |
| UI, 5 tests | GATF (browserContexts: worker) | wall clock, whole run | 5239.8 ms | 5191.8 ms – 5329.7 ms | 5/5 |  |
| UI, 5 tests | Playwright | wall clock, whole run | 2312.1 ms | 2214.9 ms – 2362.2 ms | 5/5 |  |
| API, 500 requests | GATF | wall clock, whole run | 1121.9 ms | 989.4 ms – 1136.8 ms | 5/5 |  |
| API, 500 requests | newman | wall clock, whole run | 5382.4 ms | 5315.3 ms – 5467.3 ms | 5/5 |  |
| Load, 10 connections × 15 s | GATF (wperfk) | throughput | 146027.8 req/s | 145449.4 req/s – 147334.6 req/s | 5/5 |  |
| Load, 10 connections × 15 s | GATF (wperfk) | latency p50 | 0.1 ms | 0.1 ms – 0.1 ms | 5/5 |  |
| Load, 10 connections × 15 s | GATF (wperfk) | latency p99 | 0.1 ms | 0.1 ms – 0.1 ms | 5/5 |  |
| Load, 10 connections × 15 s | k6 | throughput | 100158.2 req/s | 92432.9 req/s – 103958.9 req/s | 5/5 |  |
| Load, 10 connections × 15 s | k6 | latency p50 | 0.1 ms | 0.1 ms – 0.1 ms | 5/5 |  |
| Load, 10 connections × 15 s | k6 | latency p99 | 0.2 ms | 0.2 ms – 0.2 ms | 5/5 |  |

<!-- bench:table:end -->

The load generator, the tools and the app share the machine's CPUs, so load figures show what that machine can do, not the tools' ceiling. Numbers from different machines are not comparable.

## Reproduce

You need a shaded GATF jar, JDK 21, Node 20 or later, Google Chrome, and `k6` on `PATH`. The bench installs Playwright and newman itself, at pinned versions, into the git-ignored `tools/bench/out/.tools`.

```bash
mvn -q -pl alldep-jar -am package -DskipTests
tools/bench/run.sh compare --label "my laptop"
```

The summary goes to `tools/bench/out/<timestamp>/compare/summary.md`, with `summary.json` and one log per run beside it. Run a single suite with `tools/bench/run.sh compare api`, or check the harness in under a minute with `--quick` (its numbers are not meant for comparison). The options and environment variables are in [Benchmark, tune and stop the server](/docs/next/how-to/benchmark-and-tune#compare-gatf-with-other-tools).

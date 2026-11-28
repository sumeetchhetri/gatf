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

**container, indicative.** Run 2026-11-27T07:24:59Z · 5 timed runs per tool after one untimed warm-up · medians.

**Machine:** Intel(R) Xeon(R) Processor @ 2.30GHz × 2 · 8 GB · Linux 6.18.44-fc-v880 x64

**Versions:** GATF 6.0 · Java openjdk 21.0.13.1 · Node v22.23.5 · Chrome Google Chrome for Testing 153.0.8010.12 · Playwright 1.65.1 · newman 6.2.3 · k6 n/a · wperfk 0.1-alpha [epoll]

**Workload:** UI: 5 tests (sign in, add 3 items, check the counter), headless Chrome, serial, trace off; API: 500 requests (half GET with 2 value checks, half POST with 2 value checks), serial; Load: GET /api/health, 10 connections / VUs, 15 s, no rate limit; all against one Node fixture app on 127.0.0.1, on the same machine as the tools

| Suite | Tool | Metric | Median | Min – max | Valid runs | Note |
|---|---|---|---|---|---|---|
| UI, 5 tests | GATF | wall clock, whole run | — | — | 0/5 | warm-up failed: exit 1, 0/5 passed: chromedriver 147.0.7727.24 does not match Chrome 153.0.8010.12; set BENCH_CHROMEDRIVER to a matching driver |
| UI, 5 tests | Playwright | wall clock, whole run | 3208.9 ms | 3058.7 ms – 3300 ms | 5/5 |  |
| API, 500 requests | GATF | wall clock, whole run | 2618 ms | 2569.6 ms – 2789.9 ms | 5/5 |  |
| API, 500 requests | newman | wall clock, whole run | 5882.6 ms | 5698.5 ms – 6114 ms | 5/5 |  |
| Load, 10 connections × 15 s | GATF (wperfk) | throughput | 33938.1 req/s | 33081.6 req/s – 34669 req/s | 5/5 |  |
| Load, 10 connections × 15 s | GATF (wperfk) | latency p50 | 0.3 ms | 0.3 ms – 0.3 ms | 5/5 |  |
| Load, 10 connections × 15 s | GATF (wperfk) | latency p99 | 0.6 ms | 0.6 ms – 0.6 ms | 5/5 |  |
| Load, 10 connections × 15 s | k6 | throughput | — | — | 0/5 | k6 not found (k6); install it or set BENCH_K6 |

<!-- bench:table:end -->

The load generator, the tools and the app share the machine's CPUs, so load figures show what that machine can do, not the tools' ceiling. Numbers from different machines are not comparable.

## Reproduce

You need a shaded GATF jar, JDK 21, Node 20 or later, Google Chrome, and `k6` on `PATH`. The bench installs Playwright and newman itself, at pinned versions, into the git-ignored `tools/bench/out/.tools`.

```bash
mvn -q -pl alldep-jar -am package -DskipTests
tools/bench/run.sh compare --label "my laptop"
```

The summary goes to `tools/bench/out/<timestamp>/compare/summary.md`, with `summary.json` and one log per run beside it. Run a single suite with `tools/bench/run.sh compare api`, or check the harness in under a minute with `--quick` (its numbers are not meant for comparison). The options and environment variables are in [Benchmark, tune and stop the server](/docs/next/how-to/benchmark-and-tune#compare-gatf-with-other-tools).

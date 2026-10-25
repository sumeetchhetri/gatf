---
title: Benchmark, tune and stop the server
sidebar_position: 56
---

# Benchmark, tune and stop the server

GATF ships a repeatable benchmark in `tools/bench`. Use it to compare two builds on the same machine, or to check that a long-running server stays healthy. The runtime settings below control HTTP timeouts and how the server stops.

## Run the benchmark

Build the shaded jar, then run every scenario:

```bash
mvn -q -pl alldep-jar -am package -DskipTests
tools/bench/run.sh
```

Each scenario runs in its own JVM, does one untimed warm-up and prints the median of its timed repetitions. JSON results go to `tools/bench/out/<timestamp>/`:

| Scenario | What it measures |
|---|---|
| `api` | 5,000 API cases against an in-process fixture service, one run |
| `ecj` | Transpiling and compiling 200 seleasy scripts from the codegen corpus |
| `report` | The API report (HTML and `.data.json`) for 10,000 results |
| `trace` | The trace zip of a run with 200,000 timeline events |
| `soak` | 50 API runs in one JVM: heap after GC and leftover pool threads after each run |
| `soak-sel` | 20 seleasy runs of two parallel scripts (no browser needed): leftover pool threads |

Pass scenario names to run a subset, `--jar <file>` to bench another build and `--quick` for a smoke check of the harness. The console side of a large report has its own script:

```bash
npm --prefix frontend ci
node tools/bench/spa-bench.mjs 10000
```

To compare builds, run `tools/bench/run.sh --jar old.jar --out out/old` and `tools/bench/run.sh --jar new.jar --out out/new` on the same idle machine and compare the medians. Numbers from different machines are not comparable. In `soak`, look at `slopeKbPerRunSecondHalf` (heap growth per run once caches are warm) and `leftoverPoolThreads` (should stay `0`).

## Runtime settings

These are JVM system properties: pass them to `java`, or set them in `JAVA_TOOL_OPTIONS`.

| Property | Default | Effect |
|---|---|---|
| `gatf.http.maxTimeoutMs` | `600000` | Request timeout for API cases, the `curl` and mail plugins and seleasy downloads when none is configured. Set `httpRequestTimeout` in the config for a tighter limit per suite. |
| `gatf.http.dispatch` | *(unset)* | API requests run as blocking calls on virtual threads. `async` restores the JDK's `sendAsync`, which starts one platform thread per request on hosts with one or two CPUs. |
| `gatf.ui.shutdownGraceSeconds` | `10` | How long the server lets in-flight requests finish when it stops. |
| `gatf.ui.maxThreads` | `200` | Request threads of the web console server (at least 6). |
| `gatf.ui.virtualThreads` | `false` | `true` runs console requests on virtual threads. |
| `gatf.ui.idleTimeoutMs` | `300000` | How long an idle console connection stays open. |
| `gatf.ui.drainMaxBytes` | `16777216` | How much of an unread request body the server reads and discards so the connection can be reused; a larger body closes the connection. |

On a host with one or two CPUs, `-Djava.util.concurrent.ForkJoinPool.common.parallelism=2` also helps other libraries that use `CompletableFuture` without an executor.

## Stop the server

The web console (`gatf ui`) stops gracefully when you delete the `gatf.ctrl` file it creates in its folder, and on `SIGTERM` (Ctrl-C, `docker stop`). It stops the schedules first (no new scheduled run starts, and a scheduled run in progress is interrupted), then lets in-flight requests finish for up to `gatf.ui.shutdownGraceSeconds` before it closes the listener. An open debugger stream in the console keeps the listener busy for the whole grace period, so lower the setting if your container manager kills the process sooner:

```bash
rm gatf.ctrl
```

---
title: Record, keep and read traces
sidebar_position: 67
---

# Record, keep and read traces

A trace is a full recording of one UI script run, so you can see exactly what happened in it. A failed CI run is the usual case. It holds each step with its timing, screenshots and DOM snapshots before and after each action, the network traffic with bodies, console output, performance metrics and, if you ask for them, a CPU profile, JS/CSS coverage and a video. Everything is in one `*-trace.zip` that the Trace Viewer opens in the browser; nothing is uploaded anywhere.

The [Traces concept page](../guide/concepts/traces.md) gives the overview. This page is the practical guide: which settings to pick, what each costs, where the files go and how to read them.

## Pick a trace mode

```json title="gatf-config.json"
{
  "isSeleniumExecutor": true,
  "seleniumScripts": ["checkout.sel"],
  "traceMode": "retain-on-failure",
  "traceDomSnapshots": "full"
}
```

| `traceMode` | Records | Keeps | Good for |
|---|---|---|---|
| `off` | nothing | nothing | load runs, quick local runs |
| `retain-on-failure` | every script | failed scripts only | CI: cheap on disk, full evidence when it matters |
| `on-first-retry` | only in the first retry round (`seleniumScriptRetryCount` > 0) | those traces | CI with retries: no tracing cost unless a script fails once |
| `on` | every script | every script | coverage and test-impact runs, debugging locally |

`gatf test --trace <mode>` overrides the config for one run. An unknown value is rejected when the config loads. Without `traceMode`, the older `enableTrace: true` means `on`.

Traces are recorded for functional runs only: not for load runs, and not when several simulated users run the same script.

## Choose what goes in

| Setting | Default | Records | Cost |
|---|---|---|---|
| `traceNetwork` | on | every request and response as HAR 1.2, with bodies up to `traceMaxBodyKb` (512 KB) each and `traceMaxTotalMb` (64 MB) in all | moderate |
| `traceConsole` | on | console messages and page errors | low |
| `traceSnapshots` | on | a screenshot and the page HTML at checkpoints | low |
| `traceDomSnapshots` | off | DOM snapshots before and after every action: `lite` (HTML only) or `full` (styled, with stylesheets), up to `traceDomSnapshotMaxMb` (32 MB) | moderate to high |
| `traceMetrics` | on | performance and memory samples every `traceMetricsIntervalMs` | low |
| `traceWebVitals` | on | FCP, LCP, TTFB, DOMContentLoaded and load from the Performance Timeline | low |
| `traceCpu` | off | a CPU sampling profile (`cpu.cpuprofile`) | high |
| `traceCoverage` | off | JS and CSS coverage (`coverage.json`) | high |
| `traceVideo` | off | a screencast video (`video.mp4`) | highest |

A capture that is too slow or too large steps down by itself (`full` → `lite` → `off` for DOM snapshots), and the trace's `metadata.json` says why.

Passwords are masked in DOM snapshots. Scripts, event handlers and `javascript:` URLs are removed when a snapshot is taken. Values that came from `${secret:…}` references are masked as `***` everywhere in the trace.

## Browsers

Traces are streamed over the browser's DevTools protocol (CDP), over WebDriver BiDi, or both (see [CDP, BiDi and hybrid](cdp-bidi-hybrid.md)):

| Browser | What is recorded |
|---|---|
| Chrome, Edge | everything |
| Firefox | network, console, screenshots, DOM snapshots and events over BiDi; response bodies when the browser accepts BiDi data collectors; no CPU profile, coverage or video |
| Safari | what its BiDi socket offers; without one, no trace |
| On a Selenium Grid | as above when the Grid advertises `se:cdp` (CDP) or a BiDi socket |

A feature a browser cannot serve is switched off for that run and listed in the report, the console and the trace, instead of failing the script.

## Where the files go

For each traced script:

- `<report name>-trace.zip` next to the script's report in the output folder;
- `<report name>-failure.png`, the screenshot of the failed step, for failed scripts;
- both paths printed under the failure in the console, attached to the test in `gatf-junit.xml` (the `[[ATTACHMENT|path]]` convention Jenkins and GitLab show) and listed in `gatf-results.json`.

A trace has this layout, which tools can read directly:

| File | Holds |
|---|---|
| `metadata.json` | browser, protocol, versions, limits, what was switched off and why |
| `events.ndjson` | every step: start, end, outcome, line in the script |
| `network.har` | HAR 1.2; bodies in `resources/<sha1>` |
| `console.ndjson` | console messages |
| `snapshots.ndjson`, `snapshots/` | DOM snapshots and screenshots |
| `performance.json`, `memory.json` | metrics and web vitals |
| `cpu.cpuprofile` | CPU profile (opens in Chrome DevTools too) |
| `coverage.json` | JS and CSS coverage |
| `video.mp4` | the screencast |

## Read a trace

Open the web console (`gatf ui`):
- from **Reports**: open the run, then **Open in Trace Viewer** on the script; or
- **◫ Trace Viewer**, then drop the zip on the page.

The viewer has a timeline with every step, synced with the video if there is one. Pick a step to see:

- **DOM**: the page before and after the action, styled, with the action's element outlined. It is rebuilt in a sandbox, with no scripts and no network. Images and fonts come from the trace's network bodies, so keep `traceNetwork` on for full fidelity.
- **Events**: the steps with their timing and result.
- **Network**: requests around that moment, with headers, timing and bodies.
- **Console**: messages and errors.
- **Performance**: web vitals, metrics and memory over time.
- **Coverage** and **CPU**: when they were recorded.

Two tools work on the DOM view:

- **⌖ Pick locator**: hover an element to see its best locator (test id, role, label, then id, name or CSS), click to keep it, and **Send to editor**. A locator is offered only when it matches exactly one element in that snapshot. See [Locators](locators.md).
- **🩹 Heal failed step**: asks the AI healer for a fix to the failing step (needs `traceDomSnapshots: full` and the `ai` config). See [AI healer and planner](ai-healer-and-planner.md).

The **Checks** part of a script's report shows what was checked against the trace: [performance budgets, security findings](budgets-and-security-checks.md) and [accessibility results](visual-and-accessibility-checks.md).

## Distributed runs

In a distributed run, each worker sends its trace zips back to the coordinator over the run's authenticated channel. The coordinator checks each one (size, SHA-256, zip header) and stores it under `<out>/dist-traces/<run>/<node>/`. `<out>/distributed-traces.html` (and `.json`) lists them, with an **open** link into the Trace Viewer. `gatf merge-reports` carries the links into the merged report.

Two limits apply: `-Dgatf.dist.trace.maxBytes` (default 256 MiB per trace; `0` turns the transfer off) and `-Dgatf.dist.trace.maxCount` (default 2000).

## Troubleshooting

- **No trace was written**: the browser offered neither CDP nor a BiDi socket (Safari without BiDi, or a Grid without `se:cdp`), or the run is a load run. The run log says which.
- **Images missing in the DOM view**: `traceNetwork` was off, or bodies were over `traceMaxBodyKb`/`traceMaxTotalMb`. Raise the limits for that run.
- **Traces are too big**: use `retain-on-failure`, turn `traceDomSnapshots` down to `lite`, or turn off `traceVideo` and `traceCpu`.
- **A run is slow with tracing on**: `traceCoverage`, `traceCpu` and `traceVideo` are the expensive ones; keep them for the runs that need them.

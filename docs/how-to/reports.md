---
title: Read reports
sidebar_position: 25
---

# Read reports

Every run writes a folder under `outFilesDir` (named by a run id) plus `gatf-results.json` and `gatf-junit.xml` for the latest run. The web console (`gatf ui`) lists runs in **Reports**.

- **HTML report per run**: pass/fail summary charts and, for API tests, the full request and response of each case with its `curl` equivalent (copy it, run it, or import it back). **Play** re-runs a case; **Replay** re-sends a captured request.
- **UI run summary** (Reports › a selenium run): counts for **subtests**, **scripts** and **checks** (each `pass "…"` or `warn "…"` checkpoint), each split into passed, failed, degraded and not run (skipped, or a script that never started), plus the pass rate of the subtests that ran and the duration. The counts filter the tables, and every script shows its own counts. A subtest that was `@call`ed but never reached, because an earlier step failed, counts as not run.
  - **Degraded.** A subtest that passed but fired a `warn "…"` checkpoint is **degraded**: it did its job, but something it checked was not right. It shows **DEGRADED**, has its own count and filter, and does not count as passed in the pass rate (7 passed and 1 degraded rate 87.5 %). A script with a degraded subtest, or a `warn` outside any subtest ("warned outside any subtest"), is degraded too. A failure always wins: a subtest or script that failed is failed, whatever it warned. See [Degraded tests in CI](#degraded-tests-in-ci) for what a degraded test does to the exit code and the CI files.
  - **Each table row** has the subtest name in its own column, and its checkpoints and errors in **Checks and errors**, one line each with a `PASS` or `WARN` tag.
- **UI runs** also get PDF and CSV run reports beside the HTML one (`…-RP-<timestamp>.pdf` and `.csv`): one results table per script, plus an error page per failure with the stack trace and screenshot. In the table the first row of a script is `(whole script)`, a `pass "…"` / warn reads `<subtest> › check: <message>` (SUCCESS or WARNING), and **Status** is SUCCESS, FAILED, DEGRADED or UNKNOWN (not run); FAILED and WARNING rows link to their error page. The older HTML summary page (`…-selenium-index.html`) has a DEGRADED count and filter too; its PASS and WARNING checkpoint rows are listed under their subtest but not counted. The CSV keeps the same eight columns.
- **Load reports**: latency percentiles and samples over time; distributed runs per node.
- **Run insights** (Reports › Latest CLI run › Insights, and every merged report): a timeline per worker, the slowest tests and files, flaky tests, filters, an attachments gallery (screenshots, visual diffs, traces, checks) and **Raise defect** on failed tests.
- **Trends**: every CLI run's results are kept in `<out>/history/` (the newest 50; `-Dgatf.history.keep=N`). Reports › Trends charts the last 10 runs and ranks the least stable tests; `GET /api/history?limit=N` returns the same data.
- **Coverage**: a run's **Coverage** button merges its traces' JS coverage and visited pages with the newest crawl map and lists untested routes and scripts.

For CI, `gatf-results.json` is the easiest to process. Each test has `suite`, `name`, `title`, `status` (`passed`, `failed`, `degraded`, `flaky` or `skipped`), `attempts`, `durationMs`, `worker`, `error`, `warnings` (a degraded test's `warn` messages), `tags` and `attachments`:

```json title="out/gatf-results.json"
{
  "dir": "/home/you/hello-gatf/out",
  "summary": {"total": 1, "passed": 0, "failed": 1, "degraded": 0, "flaky": 0, "skipped": 0, "softFailures": 0, "durationMs": 696, "workers": 1, "shard": null},
  "tests": [
    {"suite": "health.xml", "name": "Health check", "title": "health.xml › Health check", "status": "failed", "attempts": 1, "durationMs": 76, "startMs": 531, "worker": 0, "error": "Expected Node value for version is null", "softFailures": 0, "warnings": [], "tags": [], "attachments": []}
  ]
}
```

## Degraded tests in CI

A `warn "…"` checkpoint (or a `fail` that lets the script go on) does not stop its subtest. When the subtest otherwise passes it is **degraded**, and so is a script that warned outside any subtest. Checkpoints are not tests of their own: they belong to their subtest (or script) in every report.

| Where | A degraded test | With `--fail-on-degraded` |
|---|---|---|
| Exit code of `gatf test` | `0` (not a failure) | `1` |
| Console | a yellow `!` line with each `warn: …` under it, and `n degraded` in the summary | the same, and it counts towards the failure |
| `gatf-junit.xml` | a passing testcase with the property `gatf.status=degraded` and the warnings in `<system-out>` | `<failure type="degraded">` with the warnings |
| `gatf-results.json` | `"status": "degraded"`, `warnings`, and `summary.degraded` | the same |
| GitHub Actions | a `::warning` annotation | an `::error` annotation |
| Pass rate (web console) | not passed | not passed |
| Retries (`--retries`) | not re-run | not re-run |

`-Dgatf.failOnDegraded=true` does what the flag does, for runs that take no flags (the Maven plugin, `-executor`), and it reaches the child runs of `--watch` and `--matrix`. `gatf merge-reports` keeps the most severe status of a test across shards: failed, then degraded, then flaky, then passed.

Sharded runs are joined with `gatf merge-reports` ([shards](filter-and-shard.md#shard-across-machines)). Test-case documents and traceability: [Test documents](test-documents.md).

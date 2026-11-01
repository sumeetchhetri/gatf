---
title: Read reports
sidebar_position: 25
---

# Read reports

Every run writes a folder under `outFilesDir` (named by a run id) plus `gatf-results.json` and `gatf-junit.xml` for the latest run. The web console (`gatf ui`) lists runs in **Reports**.

- **HTML report per run**: pass/fail summary charts and, for API tests, the full request and response of each case with its `curl` equivalent (copy it, run it, or import it back). **Play** re-runs a case; **Replay** re-sends a captured request.
- **UI run summary** (Reports › a selenium run): counts for **subtests**, **scripts** and **checks** (each `pass "…"` inside a subtest), each split into passed, failed and not run (skipped, or a script that never started), plus the pass rate of the subtests that ran and the duration. The counts filter the tables, and every script shows its own counts. A subtest that was `@call`ed but never reached, because an earlier step failed, counts as not run.
  - **Warnings count as failures.** A subtest that passed but fired a `warn "…"` checkpoint (a forced failure that lets the script go on) counts as **failed** and shows **WARNED**; the counts say how many failures were warnings (`1 failed (1 warned)`), the pass rate drops, and its script counts as failed. A `warn` outside any subtest fails the script ("warned outside any subtest").
  - **Each table row** has the subtest name in its own column, and its checkpoints and errors in **Checks and errors**, one line each with a `PASS` or `WARN` tag.
- **UI runs** also get PDF and CSV run reports beside the HTML one (`…-RP-<timestamp>.pdf` and `.csv`): one results table per script, plus an error page per failure with the stack trace and screenshot. In the table the first row of a script is `(whole script)`, a `pass "…"` / warn reads `<subtest> › check: <message>` (SUCCESS or WARNING), and **Status** is SUCCESS, FAILED or UNKNOWN (not run); only a FAILED row links to its error page. The CSV keeps the same eight columns.
- **Load reports**: latency percentiles and samples over time; distributed runs per node.
- **Run insights** (Reports › Latest CLI run › Insights, and every merged report): a timeline per worker, the slowest tests and files, flaky tests, filters, an attachments gallery (screenshots, visual diffs, traces, checks) and **Raise defect** on failed tests.
- **Trends**: every CLI run's results are kept in `<out>/history/` (the newest 50; `-Dgatf.history.keep=N`). Reports › Trends charts the last 10 runs and ranks the least stable tests; `GET /api/history?limit=N` returns the same data.
- **Coverage**: a run's **Coverage** button merges its traces' JS coverage and visited pages with the newest crawl map and lists untested routes and scripts.

For CI, `gatf-results.json` is the easiest to process. Each test has `suite`, `name`, `title`, `status`, `attempts`, `durationMs`, `worker`, `error`, `tags` and `attachments`:

```json title="out/gatf-results.json"
{
  "dir": "/home/you/hello-gatf/out",
  "summary": {"total": 1, "passed": 0, "failed": 1, "flaky": 0, "skipped": 0, "softFailures": 0, "durationMs": 696, "workers": 1, "shard": null},
  "tests": [
    {"suite": "health.xml", "name": "Health check", "title": "health.xml › Health check", "status": "failed", "attempts": 1, "durationMs": 76, "startMs": 531, "worker": 0, "error": "Expected Node value for version is null", "softFailures": 0, "tags": [], "attachments": []}
  ]
}
```

Sharded runs are joined with `gatf merge-reports` ([shards](filter-and-shard.md#shard-across-machines)). Test-case documents and traceability: [Test documents](test-documents.md).

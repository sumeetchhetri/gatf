---
title: Coverage and test-impact selection
sidebar_position: 66
---

# Coverage and test-impact selection

GATF can record which JavaScript and CSS each UI test ran, and which pages it visited. From that it answers two questions:

- **What does the suite not test?** Pages the crawler found but no test visited, and application scripts no test ran.
- **Which tests does this change affect?** `gatf test --changed main...HEAD` runs only the UI scripts a git change can reach, and skips the rest.

Both work from the traces of a normal run, with nothing to instrument in the application.

## 1. Record coverage in a run

Coverage comes from the browser (V8's precise coverage, over CDP), so it needs Chrome or Edge, or a `hybrid` session on a Grid that exposes CDP. Turn it on together with tracing:

```json title="gatf-config.json"
{
  "isSeleniumExecutor": true,
  "seleniumScripts": ["ui/checkout.sel", "ui/orders.sel", "ui/profile.sel"],
  "traceMode": "on",
  "traceCoverage": true,
  "traceNetwork": true
}
```

- `traceMode: on` keeps every test's trace. With `retain-on-failure`, passing tests' traces are deleted, so their coverage is lost too.
- `traceNetwork` (on by default) captures the script bodies and source maps that test-impact selection reads.
- Coverage adds overhead, so many teams record it in a nightly run and use that run for `--changed` during the day.

Each test's trace now has a `coverage.json`. When the run is read for coverage, GATF merges every trace into one **coverage index** for the run folder (cached as `coverage-index.json`).

## 2. See what is untested

In the web console, open **Reports**, pick the run and press **Coverage**. The page has three parts:

| Part | Shows |
|---|---|
| **Untested routes** | Pages in the newest crawl map that no test in this run visited, with the crawler's priority. Pick another crawl map from the list at the top. |
| **Scripts** | Each application script and stylesheet: coverage state, bytes used, total bytes, functions run, and how many tests ran it |
| **Tests** | Each test: its coverage state, how many traces, routes and scripts it contributed |

The crawl map is the `<name>-coverage.json` file a crawl saves beside the tests (see [Record and crawl](record-and-crawl.md)). Without one, the routes part says so and the rest still works.

The same index feeds the planner: `gatf plan <name>-coverage.json --coverage-run <run folder>` marks the routes the run already visited, so the plan focuses on the gaps (see [AI healer, planner and generator](ai-healer-and-planner.md)).

## 3. Run only the tests a change affects

```bash
gatf test gatf-config.json --changed main...HEAD
```

GATF reads the diff of the git range, maps every changed file to the application scripts it ends up in, and compares that with the code each test ran in the coverage run. Tests the change cannot reach are excluded; the rest run as usual. When no script is affected it runs nothing and exits 0.

| Option | Use |
|---|---|
| `--changed <range>` | The git range, e.g. `main...HEAD`, `HEAD~1`, `origin/main...feature` |
| `--coverage-run <dir>` | The run folder to take coverage from. Default: the newest run folder in the output directory |
| `--source-maps <dir>` | Where the build's external `.map` files are, when they are not served with the app |
| `--explain` | Print each script with a **run** or **skip** verdict and the reason, and run nothing |

Start with `--explain` to see the decisions:

```bash
gatf test gatf-config.json --changed main...HEAD --explain
```

```text
Test impact of main...HEAD (base 3f2a9c1), coverage run out/2026-11-25-0200
  run   ui/checkout.sel - <how src/cart/total.ts reaches the code this test ran>
  skip  ui/profile.sel - the change is outside the code this test ran
  run   ui/orders.sel - the script itself changed
  how the change mapped:
    <one line per changed file>
  2 of 3 script(s) selected (--explain: nothing was run)
```

When the selector decides to run everything, the list is replaced by `running every test:` and one line per reason.

### When it runs everything

Test-impact selection only skips a test when it can prove the change does not reach it. In every doubtful case it runs everything and says why, for example:

- no coverage index for the run, or one written by an older GATF;
- the coverage run is older than the base commit of the range;
- a CSS file changed (CSS coverage cannot prove a rule was unused);
- a changed file maps to no script the app served;
- a script was served without a readable source map, and no file at the base commit has exactly its content.

And it always runs a test that:

- changed itself (its `.sel` file is in the diff);
- failed, or has no recorded outcome, in the coverage run;
- has incomplete coverage (no `coverage.json` in its trace);
- is not in the coverage index at all.

A test is skipped only when every changed file maps to scripts, and the changed lines (through the source map) fall entirely inside code that test never ran, without hoisting declarations into code it did run.

### Limits

- **UI suites only.** On an API config, `--changed` runs everything and says why (`an API suite: the coverage index covers UI scripts only`).
- **Not with `--watch`**, which has its own change detection.
- **Chromium coverage.** Firefox and Safari runs record no `coverage.json`, so their tests always run.
- **Server-side code** is invisible to browser coverage: a change to an API the page calls is mapped to no script, which runs everything.

## In CI

A common setup:

1. A nightly job runs the full suite with `traceMode: on` and `traceCoverage: true`, and keeps the run folder as an artifact.
2. Pull-request jobs restore that folder and run `gatf test --changed origin/main...HEAD --coverage-run <restored folder>`.
3. The pull-request job is green when the affected tests pass; the nightly job still runs everything.

See [Run in CI](run-in-ci.md) and the [CLI reference](../reference/cli.md#gatf-test).

---
title: Select, parallelise and shard tests
sidebar_position: 6
---

# Select, parallelise and shard tests

## Select

| Flag | Runs |
|---|---|
| `--tag smoke` (`-t`) | tests tagged `@smoke`: in an API case's name or description, or in the `//` comment lines at the top of a `.sel` file |
| `--grep RE` (`-g`) | tests whose title matches: `<file> › <name>` for API cases, the script path for UI scripts |
| `--grep-invert RE` | everything except matching titles (applied after `--grep` and `--tag`) |

`--grep` and `--tag` can be repeated and are combined with OR. A selected API case brings its `relatedTestName` dependencies with it; for chains that capture variables, tag every case of the chain. When nothing matches, the run stops with `No API tests match …` or `No UI scripts match …` and exit code `1`.

```bash
gatf test --tag smoke
gatf test --grep 'users\.xml' --grep-invert 'slow'
```

## Re-run only what failed

`gatf test --last-failed` runs only the tests that failed in the previous run. It reads that run's `gatf-results.json` in the output folder, or the report you pass with `--from` (a `gatf-results.json` or a JUnit file such as `gatf-junit.xml`):

```bash
gatf test                        # 2 of 4 API cases fail
gatf test --last-failed          # runs just those 2
gatf test --last-failed --from ci-artifacts/gatf-junit.xml
```

```text
Re-running 2 failed tests (2 API cases) from /home/you/project/out/gatf-results.json

Running GATF API tests, filter: --last-failed (2 tests)
  ok  1 shop.xml › orders (120ms)
  ok  2 shop.xml › cart (5ms)

  2 passed (748ms)
  Re-run results merged into the earlier report: /home/you/project/out/gatf-results.json
```

- API cases are matched by file and name, UI scripts by path. A failed case's `relatedTestName` dependencies come with it.
- A UI script re-runs whole, unless the config has `browserContexts: subtest` (each subtest in its own browser context, see [browser contexts](browser-contexts.md)). Then only the failed subtests, and the ones that never ran after the failure, are called. The others are reported as skipped, `not re-run (--last-failed)`; hooks and `func`s still run. `-Dgatf.lastFailed.subtests=false` re-runs whole scripts even then.
- Flaky tests passed on a retry and are not re-run. Neither are warned tests, unless you add `--last-failed=warned`.
- `gatf-results.json` keeps the whole suite: each re-run test replaces its earlier entry and is marked `"rerun": true`, and the summary is recounted. It is written even with `--reporter none`. `gatf-junit.xml` holds only the re-run tests. The exit code is the re-run's.
- Without `--env` (or `GATF_ENV`), the re-run uses the environment profile of the earlier run.
- Nothing failed: it prints `no failed tests in <report>` and exits `0`. No report, or one it cannot read: exit `2`.
- `--grep` and `--tag` narrow the re-run further. `--watch`, `--matrix`, `--changed` and `--focus` can't be combined with it.

In the web console, **Re-run failed** on the Reports view, and on the Execute view after a run ends, makes the same selection from the output folder's `gatf-results.json`. Execute-view runs write that file too. The MCP `run` tool takes `lastFailed: true`.

## Run in parallel

`--workers N` (`-j N`, or `N%` of the CPU cores) overrides `numConcurrentExecutions` for one run. UI scripts run file-parallel on that many workers; with `browserContexts: worker` each worker reuses one browser ([browser contexts](browser-contexts.md)).

## Shard across machines

`--shard i/n` runs slice `i` of `n` (1-based). Files are split by a hash of their path, so every machine computes the same split. Merge the slices' output folders afterwards:

```bash
gatf test --shard 1/2 && cp -r out out-1     # machine 1
gatf test --shard 2/2 && cp -r out out-2     # machine 2
gatf merge-reports out-1 out-2 -o out/merged  # after collecting both folders on one machine
```

```text
Merged 2 report dir(s) into /home/you/project/out/merged
  4 tests: 4 passed, 0 failed, 0 flaky, 0 skipped
```

The merged folder has `gatf-results.json`, `gatf-junit.xml`, an `index.html` the console opens, and each shard's reports under `shard-<i>-of-<n>/`. A shard that gets no files runs nothing and exits `0`, but writes no results, so `merge-reports` refuses its folder: leave such folders out of the merge.

## Only what a change touches

`gatf test --changed main...HEAD` runs only the UI scripts a git change can reach, using the JS coverage recorded by an earlier traced run (`traceCoverage` on). When it cannot decide safely it runs everything and says why; `--explain` prints the decision per script and runs nothing. Details: [CLI reference](../reference/cli.md#gatf-test).

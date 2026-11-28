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

`--grep` and `--tag` can be repeated and are combined with OR. A selected API case brings its `relatedTestName` dependencies with it; for chains that capture variables, tag every case of the chain. When nothing matches, the run stops with `No API tests match …` or `No UI scripts match …` and exit code `2` ("nothing ran"; it was `1` before 6.0).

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
- Nothing failed: it prints `no failed tests in <report>` and exits `0`. No report, or one it cannot read: exit `2`. A failed test the report names that is no longer in the suite (renamed or deleted) is not run; when none of them is left, the run exits `2`.
- `--grep` and `--tag` narrow the re-run further. `--watch`, `--matrix`, `--changed` and `--focus` can't be combined with it.

In the web console, **Re-run failed** on the Reports view, and on the Execute view after a run ends, makes the same selection from the output folder's `gatf-results.json`. Execute-view runs write that file too. The MCP `run` tool takes `lastFailed: true`.

## Run in parallel

`--workers N` (`-j N`, or `N%` of the CPU cores) overrides `numConcurrentExecutions` for one run. UI scripts run file-parallel on that many workers; with `browserContexts: worker` each worker reuses one browser ([browser contexts](browser-contexts.md)).

## Shuffle the order

`--shuffle` runs the tests in a random order, so a test that only passes after another one shows up. The seed is printed, and `--shuffle <seed>` replays the same order:

```bash
gatf test --shuffle          # Shuffle seed 4821 (replay this order with --shuffle 4821)
gatf test --shuffle 4821     # the same order again
```

A number right after `--shuffle` is read as the seed, so put a config file whose name is only digits before `--shuffle`, or write the seed as `--shuffle=4821`.

What moves: UI scripts and API test files. What stays: the `@call` lines inside a script and the cases inside a file run in the order they are written (a later call or case may depend on an earlier one); the auth case runs first; cases with an explicit `sequence` keep their order and run after the others; a `relatedTestName` dependency still runs with its case; and a config that sets `isOrderByFileName` or `orderedFiles` keeps its API order. With `--grep` or `--shard`, what is left keeps its relative order (cases with duplicate names in one file aside), and `gatf-results.json` records the seed as `summary.shuffleSeed`.

## Keep tests apart with locks

Within one run, tests that share a lock name never run at the same time, on any worker, browser context, simulated user or distributed node of that run (separate `gatf test` processes, such as `--shard` slices on different machines, don't see each other's locks). In a `.sel` file, put `@lock` at script level (the whole script holds it) or directly in a subtest (only that subtest holds it):

```sel
open chrome
@lock account
goto "https://example.com/account"
@call "change plan"
subtest "change plan"
{
    @lock billing-api
    click id@"plan"
}
```

On an API case, list the names in `locks`:

```json
[{ "name": "reset-account", "url": "/account/reset", "method": "POST", "expectedResCode": 200, "locks": ["account"] }]
```

A test waits for its locks before it starts (the console says `[lock] … is waiting for lock 'account'`). Several names are taken in name order, and a subtest may only add names that sort after the script's (script `account`, then subtest `billing-api` is fine; script `shared-account`, then subtest `billing` would fail the subtest with `nested locks must be taken in name order`; put both on the script instead), so locks never deadlock. The single-script run from the web console and the debugger apply subtest locks but not script-level ones, and running one API case on its own from the web console ignores its `locks`. Lock names are checked when the suite loads: an invalid one stops the run before any request, even in a case that `--grep` would leave out. On a distributed run the coordinator grants each lock as a lease: a node that disconnects gives its locks back at once, and one that hangs loses them after `-Dgatf.lock.leaseSeconds` (60 by default) without renewal, after which another test may run while the hung one is still going.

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

The merged folder has `gatf-results.json`, `gatf-junit.xml`, an `index.html` the console opens, and each shard's reports under `shard-<i>-of-<n>/`. A script whose browser did not start stays a JUnit error after the merge (`errors="…"` on its suite, apart from `failures`), and a shuffled run's seed is kept as `summary.shuffleSeed` when every shard used the same one; otherwise `summary.shuffleSeeds` lists each shard's seed by shard name. A shard that gets no files runs nothing and exits `0`, but writes no results, so `merge-reports` refuses its folder: leave such folders out of the merge.

## Only what a change touches

`gatf test --changed main...HEAD` runs only the UI scripts a git change can reach, using the JS coverage recorded by an earlier traced run (`traceCoverage` on). When it cannot decide safely it runs everything and says why; `--explain` prints the decision per script and runs nothing. Details: [CLI reference](../reference/cli.md#gatf-test).

---
title: "Module 6: CI integration"
sidebar_label: "6. CI integration"
sidebar_position: 12
---

# Module 6: CI integration

**Track:** CI · **Time:** 55 minutes (lesson 30, lab 25) · **Lab:** [`ci-integration`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/ci-integration)

## Objectives

After this module you can:

- gate a pipeline on GATF's exit codes;
- choose which reports a run writes and where CI finds them;
- split a suite into a fast smoke stage and a sharded full stage;
- write a GitHub Actions workflow that runs GATF and keeps its results.

## Lesson

### The contract with CI

Any CI system can run GATF: it is one command with an exit code.

| Exit code | Means |
|---|---|
| `0` | every test passed (or was flaky and passed on retry) |
| `1` | a test failed, the run aborted, nothing matched the selection, or the command line was invalid |
| `3` | the tests passed but an SLO threshold was breached ([module 3](load-and-slos.md)) |

`--reporter` picks the reports: `junit` (`gatf-junit.xml`, which Jenkins, GitLab and most CI systems display), `json` (`gatf-results.json`), `github` (an `::error` annotation per failure on GitHub Actions) and `docs` ([test documents](../how-to/test-documents.md)). The default is `junit,json,github`.

### Stages: smoke first, then everything

Tag the few tests that prove the system is up and its main journey works, and run them first:

```bash
java -jar gatf.jar test gatf-config.json --tag smoke --reporter junit,json,github
```

When the smoke stage passes, the full suite runs. A long suite splits across machines with `--shard i/n`; every machine computes the same split from the file paths, and `gatf merge-reports` joins the results ([select and shard tests](../how-to/filter-and-shard.md)).

### A GitHub Actions workflow

```yaml
name: GATF

on:
  pull_request:
  push:
    branches: [main]

jobs:
  smoke:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '21' }
      - run: curl -fsSL -o gatf.jar https://github.com/sumeetchhetri/gatf/releases/download/6.0.0/gatf-alldep-6.0.0.jar
      - run: java -jar gatf.jar test gatf-config.json --tag smoke --reporter junit,json,github
      - uses: actions/upload-artifact@v4
        if: always()
        with:
          name: gatf-smoke
          path: |
            out/
            logs/
```

- The job downloads the release jar; it needs only Java 21.
- `if: always()` uploads the results when the tests fail too, which is when you need them.
- Secrets come from the CI system's secret store as environment variables (`env: TRAINING_PARTNER_KEY: ...`) and are read with `${secret:NAME}` ([module 4](workflow-and-data.md)). Keep the artifact private anyway: reports hold request and response bodies.
- For UI suites, add a Selenium service container and `SELENIUM_REMOTE_URL` ([Run in CI](../how-to/run-in-ci.md)).

## Lab

Folder: `sample-project/training/ci-integration`. Start the [training shop](index.md#start-the-training-shop).

1. From `start/`, run `gatf test`: 5 passed. Now run `gatf test --tag smoke`: it stops with `Run aborted: No API tests match --tag @smoke` and exit code `1` (`echo $?`), because nothing is tagged.
2. Tag the smoke tests: **Health check**, **List products** and **Log in** (add ` @smoke` to their names). Run `gatf test --tag smoke --reporter junit,json`: 3 passed. Open `out/gatf-junit.xml` and find the three test cases.
3. Write `ci/github-actions.yml`: a `smoke` job as above, and a `full` job that needs it and runs the whole suite in two shards (`strategy.matrix.shard: [1, 2]`, `--shard ${{ matrix.shard }}/2`), each uploading its `out/` folder.
4. Optional: push the project to a GitHub repository of your own (move the file to `.github/workflows/`) and point `baseUrl` at a copy of the training shop the runner can reach. Watch a failure show as an annotation on the pull request.
5. Check your work: `java tools/training/TrainingLabs.java verify ci-integration`. It runs the smoke selection and the full suite, and checks that your workflow tags, reports, uploads with `if: always()` and shards.

The solution is in `solution/`.

## Self-check

1. A run exits `3`. Should the pipeline fail?
2. Why upload `out/` with `if: always()`?
3. `gatf test --tag smoke` runs no test at all. What is the exit code, and why is that the right choice?
4. How does each shard know which files are its own?
5. Where should a CI job get the partner key from?

### Answers

1. Yes, if the SLOs are part of your definition of done: the tests passed, but a threshold was breached.
2. The results matter most when the run fails, and a step that fails skips the steps after it unless they run `always()`.
3. `1`: a selection that matches nothing is almost always a mistake (a renamed tag), and a green run that tested nothing would hide it.
4. From a hash of each file's path: every machine computes the same split without talking to the others.
5. From the CI system's secret store, as an environment variable that the tests read with `${secret:NAME}`.

## Next

[Module 6b: Notifications](notifications.md) covers the runs nobody watches. Going further: [reports](../how-to/reports.md), [watch a filtered suite](../how-to/watch-a-filtered-suite.md), [elastic workers](../how-to/elastic-workers.md).

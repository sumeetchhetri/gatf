---
title: Capstone project
sidebar_position: 15
---

# Capstone project: a quality gate for the training shop

**Time:** 2 to 3 hours · **Lab:** [`capstone`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/capstone) · **Builds on:** modules 1 to 4 and 6; module 2 for the UI part

You are the first tester on the training shop's team. Build the suite and the pipeline that decide whether a change can ship. There is no step-by-step list: the brief says what "done" means, and the start folder holds only an empty config.

## The brief

**API suite** (`gatf-config.json`, tests under `tests/`):

1. A health check and a check that the suite talks to the right environment (`api/whereami` reports the region the profile expects).
2. The order journey: log in, place an order for 3 pens, check its total (3.75), cancel it, and check that it is gone (404). Captured values only: no hard-coded token or order id.
3. The business rule: a sold-out product (the Backpack, `p3`) cannot be ordered (409).
4. The partner stock call, with the partner key as a secret. The key must not appear in any output.
5. Two profiles, `dev` (the default, region `eu`) and `staging` (region `us`, the `/staging/` copy of the API).
6. A `@smoke` selection of 4 tests that proves the shop is up and the journey starts: health, environment, log in, place an order.

**Load gate** (`gatf-config-load.json`, case under `load/`): `GET api/products` under load with wperfk, gated by p99 under 50 ms, an error rate of at most 1 % and at least 500 requests per second.

**UI journey** (`gatf-config-ui.json`, script under `ui/`): sign in and buy two things in the shop, with semantic locators only and strict locators on.

**Pipeline** (`ci/github-actions.yml`): a smoke stage against staging; then, in parallel, the full API suite against staging and the UI journey; then the load gate. Every stage keeps its results, and the partner key comes from the CI secret store.

## Done means

`java tools/training/TrainingLabs.java verify capstone` passes. It runs:

| Run | Expects |
|---|---|
| `gatf test` | 9 tests pass, and the partner key is in no output |
| `gatf test --env staging --tag smoke` | 4 tests pass against staging; the workflow runs the smoke tests against staging, tags, the load and the UI configs, and reads the key from the secret store |
| `gatf test gatf-config-load.json` | the load case passes and every SLO threshold is met |
| `gatf test gatf-config-ui.json` | the UI journey passes (only when a browser is available) |

Then review your own work against these questions, or swap with a colleague:

- Would every test fail if the feature it covers broke? Break the shop's behaviour in your head, one endpoint at a time.
- Can the suite run twice in a row, and in any order of files?
- If the pipeline fails at 3 a.m., does the first failure line say what broke?

A reference solution is in `solution/`. It is one good answer, not the only one.

## Stretch goals

- Run the full API stage in two shards and merge the reports ([select and shard tests](../how-to/filter-and-shard.md)).
- Add an open-model load case at a fixed rate and compare its p99 with the closed model's ([open-model load](../how-to/open-model-load.md)).
- Record a trace of the UI journey and attach it to the pipeline's artifacts.
- Import the API suite into a [test management tool](../how-to/test-management-exports.md), or export the UI journey to Playwright ([export scripts](../how-to/export-scripts.md)).

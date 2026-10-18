---
title: "Module 4b: Data matrices"
sidebar_label: "4b. Data matrices"
sidebar_position: 7
---

# Module 4b: Data matrices

**Track:** Workflow and data · **Time:** 45 minutes (lesson 20, lab 25) · **Lab:** [`data-matrices`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/data-matrices)

## Objectives

After this module you can:

- run one suite over every combination of environment profiles and data rows with `gatf test --matrix`;
- choose between every combination (`cartesian`) and paired rows (`zip`) to keep a matrix small;
- read a matrix run's results per row, and tell a data problem from an environment problem.

It builds on [module 4](workflow-and-data.md): profiles and data rows, now combined in one run.

## Lesson

### One suite, many rows

`gatf test --matrix <spec>` runs the same suite once per **matrix row**. A row is a combination of an [environment profile](../how-to/environment-profiles.md), a browser (for UI suites) and a data row. Each row runs in its own `gatf test` process, so a failing row never stops the others, and the rows are merged into one report.

```json title="matrix.json"
{
  "mode": "cartesian",
  "profiles": ["dev", "staging"],
  "data": { "file": "tests/data/products.csv", "header": true, "idColumn": "productId" }
}
```

With two profiles and three data rows this is 2 × 3 = 6 rows. Each data value becomes a variable for its row (`${productId}`, `${name}`), next to the profile's own variables (`${region}`). Paths in the spec are relative to the folder you run from.

```csv title="tests/data/products.csv"
productId,name
p1,Notebook
p2,Pen
p3,Backpack
```

The suite uses the variables like any other:

```xml title="tests/catalog.xml"
<TestCases>
  <TestCase>
    <name>The product row matches the catalog</name>
    <url>api/products/${productId}</url>
    <method>GET</method>
    <expectedResCode>200</expectedResCode>
    <expectedNodes>
      <string>$.name,==,${name}</string>
    </expectedNodes>
  </TestCase>
</TestCases>
```

```bash
gatf test gatf-config.json --matrix matrix.json
gatf test gatf-config.json --matrix "profiles=dev,staging"   # profiles only, no file needed
```

A profiles axis runs each row with `--env <profile>`, so `--env` can't be combined with it; neither can `--watch`.

### Keeping a matrix small

Matrices grow fast: three profiles, two browsers and twenty users are 120 rows, each a full run. Two tools keep that in check:

- **`"mode": "zip"`** pairs the axes by position instead of combining them: profile 1 with data row 1, profile 2 with data row 2. The axes must have the same length (a one-value axis applies to every row). Use it for a smoke matrix that touches each profile and each kind of data once.
- **`maxRows`** (default 256) refuses to expand past a limit, so a typo in a data file can't start a thousand runs.

```json title="matrix-smoke.json"
{
  "mode": "zip",
  "profiles": ["dev", "staging"],
  "data": {
    "rows": [
      { "productId": "p1", "name": "Notebook" },
      { "productId": "p2", "name": "Pen" }
    ],
    "idColumn": "productId"
  }
}
```

Two rows: `dev` with `p1`, `staging` with `p2`. There are no exclusion lists or pairwise selection: when you need a hand-picked set of combinations, list them as data rows (a `profile`-like column in the data works too, as an ordinary variable).

### Reading the results per row

A row's id is its values joined with dots: `staging.p3` (with `idColumn`; without it, the row number). The summary lists every row:

```text
Matrix: 6 row(s) run; 12 tests: 10 passed, 2 failed, 0 flaky, 0 skipped
  ok     dev/row p1  -> matrix/row-dev.p1
  ok     dev/row p2  -> matrix/row-dev.p2
  FAILED dev/row p3  -> matrix/row-dev.p3
  ok     staging/row p1  -> matrix/row-staging.p1
  ok     staging/row p2  -> matrix/row-staging.p2
  FAILED staging/row p3  -> matrix/row-staging.p3
```

- `out/matrix/row-<id>/` has each row's own reports and logs.
- `out/gatf-results.json` has every test with its `matrixRow`, `profile` and `row`, and `summary.matrix` lists the rows and their exit codes. Apart from the `idColumn` value, data values are never written there, except inside the message of a failed assertion (for example `$.name (== <Rucksack>), but was:<Backpack>`).
- `out/gatf-junit.xml` has one suite per row and file, named like `[staging/row p3] catalog.xml`.

Read the failures as a grid. A row that fails in **every** profile points at the data (or at a bug that every environment shares). A profile that fails for **every** data row points at that environment. Here `p3` fails in both profiles: the data is wrong, not staging.

The exit code is `0` when every row passed, `3` when the rows passed but one breached an [SLO](load-and-slos.md), and `1` otherwise.

## Lab

Folder: `sample-project/training/data-matrices`. Start the [training shop](index.md#start-the-training-shop).

1. From `start/`, look at `gatf-config.json` (two profiles, `dev` and `staging`, each with its `region`) and `tests/catalog.xml`: it uses `${productId}` and `${name}`, which only a matrix supplies.
2. Create `matrix.json`: `cartesian`, profiles `dev` and `staging`, data from `tests/data/products.csv` with its header row and `productId` as the id column. Run `gatf test gatf-config.json --matrix matrix.json`: 6 rows, 12 tests.
3. Two rows fail. Find them in the summary and in `out/gatf-results.json` (search for `"failed"`). Decide whether the data or an environment is wrong, and fix it. Run again: 12 tests pass.
4. Create `matrix-smoke.json`: `zip`, the same two profiles, and two inline data rows (`p1` Notebook, `p2` Pen) with `productId` as the id column. Run it: 2 rows, `dev.p1` and `staging.p2`, 4 tests.
5. Check your work: `java tools/training/TrainingLabs.java verify data-matrices`.

The solution is in `solution/`.

## Self-check

1. Two profiles, two browsers and a data file of five rows, in `cartesian` mode: how many rows run?
2. The same axes in `zip` mode: what happens?
3. One profile fails for every data row. What does that suggest?
4. Why can't you combine `--matrix "profiles=dev,staging"` with `--env staging`?
5. Where do you find the logs of one failing row?

### Answers

1. 2 × 2 × 5 = 20.
2. The run stops before any row: `zip` needs axes of the same length (or of length one).
3. The environment behind that profile (its URL, data or configuration), not the test data.
4. Each row already runs with `--env <profile>`; the profiles axis replaces `--env`.
5. Under `out/matrix/row-<id>/`, for example `out/matrix/row-staging.p3/`.

## Next

[Module 4c: Database testing](database-testing.md) checks what a run left in the data store. Going further: [data-matrix runs](../how-to/data-matrix-runs.md) (browsers, sharding, merged reports), [environment profiles](../how-to/environment-profiles.md), [data providers](../guide/concepts/data-providers.md).

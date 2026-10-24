---
title: Run a suite over a matrix of profiles, browsers and data rows
sidebar_position: 47
---

# Run a suite over a matrix of profiles, browsers and data rows

`gatf test --matrix` runs the same suite once per matrix row: an [environment profile](environment-profiles.md), a browser from `seleniumDriverConfigs`, a data row, or any combination. Each row runs in its own `gatf test` process, so a failing or crashing row never stops the others, and the rows are merged into one report.

```json title="matrix.json"
{
  "mode": "cartesian",
  "profiles": ["dev", "staging", "prod"],
  "browsers": ["chrome", "firefox"],
  "data": { "file": "data/users.csv", "header": true, "idColumn": "user" }
}
```

```bash
gatf test gatf-config.json --matrix matrix.json
gatf test gatf-config.json --matrix "profiles=dev,staging,prod;browsers=chrome,firefox"   # no file needed
```

The first command runs 3 × 2 × (rows in `users.csv`) rows; the second runs 6.

## The spec

| Key | Meaning |
|---|---|
| `mode` | `cartesian` (default): every combination, profiles outermost, data innermost. `zip`: the axes are paired by position; they must have the same length, and a one-value axis applies to every row. `pairwise`: every pair of values from any two axes runs at least once, in far fewer rows (see [Pairwise](#pairwise)). |
| `profiles` | Profile names declared in the config's `profiles`. Each row runs with `--env <profile>`, so `--env` can't be combined with this axis. |
| `browsers` | `seleniumDriverConfigs` names (UI configs only). Each row keeps only that driver config. |
| `axes` | Named axes, `{"os": ["linux", "windows"], "locale": ["en", "de"]}`: up to 8, of up to 64 values each, between browsers and data in the row order. Each value becomes a global variable for its row (`${os}`) and a piece of its id (`os-linux`). An axis can't share a name with a data column, `profile`, `browser`, `row`, `matrixRow` or `matrixLabel`. |
| `data` | `{"rows": [{...}, ...]}` inline, `{"file": "x.csv", "header": true, "columns": [...], "separator": ","}`, or `{"provider": "name"}` for a config data provider whose rows are known before the run (inline values or a csv file, fewer than 500 rows). Each value becomes a global variable (`${user}`) for that row. |
| `idColumn` | The data column that keys a row (`alice`). Without it, a row is keyed by its number (`row 2`). Values must be unique, ignoring case. |
| `exclude` | `[{"browser": "safari", "os": "linux"}, ...]`: a row that matches **every** key of any entry is dropped, in every mode. A key is `profile`, `browser`, a named axis or a data column; a value is a name or a list of names (any of them), compared ignoring case. A key or value that names nothing in the matrix is an error. |
| `require` | Same shape as `exclude`: when given, a row is kept only if it matches every key of at least one entry. `exclude` wins over `require`. |
| `seed` | The pairwise seed (a whole number, default 1): the same spec and seed always give the same rows, in the same order. |
| `maxRows` | Refuse to expand past this many rows (default 256, at most 4096). |
| `rowTimeoutMinutes` | Stop a row's process, and the drivers and browsers it started, after this many minutes; the row fails (exit code 124) and the next row starts. Default 0: no limit. |

The inline form takes `profiles`, `browsers`, `mode`, `seed` and `maxRows`, separated by `;`; `axes`, `exclude`, `require` and data need a spec file. Every row also gets the variables `matrixRow` (its id) and `matrixLabel`; a data column with one of those names doesn't replace them.

## Pairwise

Most failures need only two values to meet: a browser with an OS, a locale with a payment method. `"mode": "pairwise"` runs every pair of values from every two axes at least once (profiles, browsers, each named axis and the data rows are the axes), so the run grows with the two largest axes instead of with every axis.

```json title="matrix-pairwise.json"
{
  "mode": "pairwise",
  "browsers": ["chrome", "firefox", "safari"],
  "axes": { "os": ["linux", "windows", "mac"], "locale": ["en", "de", "ja"] },
  "exclude": [ { "browser": "safari", "os": ["linux", "windows"] } ],
  "data": { "file": "data/users.csv", "header": true, "idColumn": "user" }
}
```

With three users, every combination is 3 × 3 × 3 × 3 = 81 rows, 18 of them excluded; pairwise runs 12 and says so:

```text
Matrix run: 12 row(s), pairwise (cartesian 81, seed 1), browsers chrome,firefox,safari, os linux,windows,mac, locale en,de,ja, 3 data row(s) from data file users.csv
```

- Pairs that `exclude` or `require` rule out are not needed; every other pair is covered, and no row breaks a rule.
- The rows depend only on the spec and `seed`, so every shard and every machine expands the same rows. Another `seed` gives another set that also covers every pair.
- `summary.matrix` in `gatf-results.json` adds `cartesian` (every combination) and `seed`; with `exclude` / `require` in `cartesian` or `zip` mode it adds `cartesian` and `excluded`, and the console line says `(cartesian 18, 3 excluded)`.
- Pairwise catches pair problems, not the rare bug that needs three values at once. Keep a `cartesian` run, or `require`, for the combinations that matter most.

A spec without `axes`, `exclude`, `require` and `pairwise` expands exactly as before.

## Output

- `out/matrix/row-<id>/`: the row's own reports, traces and screenshots. The id is the row's values joined with dots (`staging.chrome.alice`), cleaned so it is a valid file name on Windows and macOS. A value that had to change gets a short hash suffix.
- `out/gatf-results.json`: every test record carries `matrixRow`, the **stable row id** (the same on every machine and in every shard, whatever the order of the values in the spec), plus `profile`, `browser`, `axes` (named axis → value) and `row` for the axes the matrix has. `summary.matrix` lists the rows with their exit codes. Apart from the `idColumn` key, data values are never written to these files.
- `out/gatf-junit.xml`: one suite per row and file, named `[staging/chrome/row 2] <suite>`, with a `gatf.matrix.row` property.
- `out/index.html`: the console's merged view, with one line per row.

A row whose process wrote no results (for example a profile whose config fails to load) is recorded as one failed test that says so, in the JSON and the JUnit file. A shard that receives no rows writes an empty report, so `gatf merge-reports` never picks up an older one. The exit code is 0 when every row passed, 3 when the rows passed but one breached an [SLO](slo-thresholds.md), and 1 otherwise.

## Shard a matrix

With `--shard i/n`, whole rows are dealt to shards by their stable id, so every machine computes the same split. Join the shards with `gatf merge-reports`; records stay apart by `matrixRow`.

```bash
gatf test --matrix matrix.json --shard 1/2    # machine 1
gatf test --matrix matrix.json --shard 2/2    # machine 2
gatf merge-reports m1/out m2/out -o merged
```

## Document a matrix run

`gatf docs --results out/gatf-results.json` adds a column per matrix row to the run matrix. Add `--data-rows expand` to write one test case per row, each with its own status: records that carry `matrixRow` are matched to cases by their row label (`staging/chrome/row 2`). See [test-case documents](test-documents.md).

Rows run one after another. `--watch` can't be combined with `--matrix`. A `#sql` / `#mongo` or custom data provider only has rows at run time, so it can't be a matrix axis: export the rows to a csv file instead.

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
| `mode` | `cartesian` (default): every combination, profiles outermost, data innermost. `zip`: the axes are paired by position; they must have the same length, and a one-value axis applies to every row. |
| `profiles` | Profile names declared in the config's `profiles`. Each row runs with `--env <profile>`, so `--env` can't be combined with this axis. |
| `browsers` | `seleniumDriverConfigs` names (UI configs only). Each row keeps only that driver config. |
| `data` | `{"rows": [{...}, ...]}` inline, `{"file": "x.csv", "header": true, "columns": [...], "separator": ","}`, or `{"provider": "name"}` for a config data provider whose rows are known before the run (inline values or a csv file, fewer than 500 rows). Each value becomes a global variable (`${user}`) for that row. |
| `idColumn` | The data column that keys a row (`alice`). Without it, a row is keyed by its number (`row 2`). Values must be unique, ignoring case. |
| `maxRows` | Refuse to expand past this many rows (default 256, at most 4096). |
| `rowTimeoutMinutes` | Stop a row's process, and the drivers and browsers it started, after this many minutes; the row fails (exit code 124) and the next row starts. Default 0: no limit. |

The inline form takes `profiles`, `browsers`, `mode` and `maxRows`, separated by `;`. Every row also gets the variables `matrixRow` (its id) and `matrixLabel`; a data column with one of those names doesn't replace them.

## Output

- `out/matrix/row-<id>/`: the row's own reports, traces and screenshots. The id is the row's values joined with dots (`staging.chrome.alice`), cleaned so it is a valid file name on Windows and macOS. A value that had to change gets a short hash suffix.
- `out/gatf-results.json`: every test record carries `matrixRow`, the **stable row id** (the same on every machine and in every shard, whatever the order of the values in the spec), plus `profile`, `browser` and `row` for the axes the matrix has. `summary.matrix` lists the rows with their exit codes. Apart from the `idColumn` key, data values are never written to these files.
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

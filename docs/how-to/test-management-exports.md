---
title: Traceability views and test-management exports
sidebar_position: 44
---

# Traceability views, test-management exports and skeletons

`gatf docs` (see [Test documents and traceability](test-documents.md)) also writes the matrices as a page and JSON, exports the test cases to TestRail, Xray, Zephyr Scale or Azure Test Plans, and turns manual test cases back into seleasy skeletons.

## Stable IDs

Every case gets an ID derived from its source file and name (`TC-1A2B3C4D`), not from its position: reordering cases or adding new ones never renumbers the others, so a re-export never duplicates cases in a test-management tool. Two API cases with the same name in one file get `-2`, `-3` in file order. An `@id:LOGIN-7` tag in a case's name, description or comment sets the ID yourself. `--ids sequential` gives the old `TC-0001` numbering.

## Matrices

Besides the **Traceability** (requirement × test × last result) and **Coverage** sheets, the xlsx has:

- **Unlinked Tests**: test cases linked to no requirement;
- **Run Matrix**: test × browser (and, once data-matrix runs land, profile and data row) with the last status, when the run results have more than one variant.

The same figures go to `gatf-traceability.html` (a standalone page for a CI artifact) and `gatf-traceability.json`, which the console's **Traceability** view reads. `--no-views` skips both.

## Data-driven cases

A `#file`, `#provider`, `#sql` or `#mongo` loop makes its case parameterised: the rows go in the **Test Data** column when they are known before the run (a config provider with inline values or a csv file, or a `#file` csv). `--data-rows expand` writes one case per row instead. SQL and MongoDB rows only exist at run time; the case notes the query. With the results of a [matrix run](data-matrix-runs.md), `--data-rows expand` also writes one case per matrix row.

## Exports

```bash
gatf docs --export testrail,xray,zephyr,azure --tm-ids tool-ids.csv
```

| Tool | File | Import with |
|---|---|---|
| TestRail | `gatf-testrail.csv` | Import from CSV, template *Test Case (Steps)*, row layout *Test cases use multiple rows* |
| Xray | `gatf-xray.csv` (`;`-separated), `gatf-xray.json` | Test Case Importer (CSV or JSON) |
| Zephyr Scale | `gatf-zephyr-scale.csv` | Import test cases from CSV |
| Azure Test Plans | `gatf-azure-test-plans.csv` | Import test cases (CSV); add `--azure-area-path` to set the Area Path |

Each step is a row with its expected result; every case carries its GATF ID (TestRail column, Xray / Zephyr label). `--tm-ids` reads `gatf_id,tool_id` pairs and fills the tool's own ID column (TestRail `ID`, Xray `Issue Key` / `update_key`, Azure `ID`), so importing again updates those cases. Zephyr Scale's CSV import has no key column: match re-imported cases by the `gatf-<ID>` label. Credential headers, query parameters and body fields are written as `****`.

## Manual cases → seleasy skeleton

```bash
gatf docs --to-sel manual-cases.xlsx -o tests/ui
```

The sheet needs the Test Cases columns (`Title`, `Test Steps`, `Expected Result`, and optionally `Test Case ID`, `Module`, `Tags`, `Requirements`, `Priority`, `Preconditions`, `Description`); one-step-per-row layouts from TestRail or Zephyr exports work too. Each module becomes a script with one subtest per case:

```sel
open chrome
// @id:TC-1A2B3C4D @REQ-1 @P1
subtest "Login works"
{
    // Step 1: Open the login page
    warn "TODO Open the login page"
    // Expected: The dashboard opens
    warn "TODO check: The dashboard opens"
}
@call "Login works"
```

Replace each `warn "TODO …"` with real commands; until then the script runs with warnings, and `gatf docs` reads the TODOs back as the steps and checks they stand for, keeping the ID. `--ai` asks the config's AI provider (see [AI healer, planner and generator](ai-healer-and-planner.md)) for one statement per step; only navigation, element actions, waits and assertions are kept, re-written from their parsed parts, and marked for review.

`--strict` makes `gatf docs` exit 2 when a script statement has no plain-words text or a script has a structure error, so a CI job can keep the documents complete.

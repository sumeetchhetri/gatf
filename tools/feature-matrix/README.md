# tools/feature-matrix

The feature matrix and its gate (Δ186). JDK only, like `tools/gen-docs`: a single-file program with no build and no classpath.

```bash
java tools/feature-matrix/FeatureMatrix.java generate   # rewrite docs/reference/feature-matrix.md
java tools/feature-matrix/FeatureMatrix.java check      # what FeatureMatrixDriftTest runs; exit 1 with a list of problems
java tools/feature-matrix/FeatureMatrix.java gaps       # unmapped features, one id per line
java tools/feature-matrix/FeatureMatrix.java suggest    # candidate tests for unmapped features (text evidence; review before use)
java tools/feature-matrix/FeatureMatrix.java summary <jacoco.xml> <coverage-summary.json>   # Markdown for the CI step summary
```

## The inventory

| Kind | Id | Read from |
|---|---|---|
| `command` | `command:<keyword>` (`command:goto`, `command:wait for`) | `docs/seleasy/commands.json` |
| `cli` | `cli:<command>` (`cli:test`, `cli:-configtool`, `cli:ui`) | `docs/reference/cli.md` (launcher and jar command tables) |
| `flag` | `flag:<command>:<flag>` (`flag:test:--grep`) | `docs/reference/cli.md` (each `### gatf <command>` flag table) |
| `config` | `config:<Type>.<field>` (`config:GatfExecutorConfig.baseUrl`) | `docs/reference/configuration.md` (every type's field table) |
| `rest` | `rest:<route>` and `rest:<route>#<value>` (`rest:/api#health`, `rest:/record#start`) | `docs/reference/rest-api.md` (routes, then each route's sub-resource / `action` / `configType` / `pluginType` values) |
| `route` | `route:#/<view>` (`route:#/reports`) | the `HASH` map in `frontend/src/Shell.tsx` |
| `importer` | `importer:<type>` | `Importers.TYPES` |
| `exporter` | `exporter:<id>` | `Exporters` registrations and each exporter's id |
| `plugin` | `plugin:<name>`, `plugin:sdk` | `PluginCatalog.BUILTIN`, and the plugin SDK (`PluginRegistry`) |

The `docs/reference` pages are generated from the sources by `tools/gen-docs` and kept current by `DocsDriftTest`, so a new config field, flag or route reaches the matrix when you regenerate the docs. `FeatureMatrixDriftTest` also compares the commands, importers, exporters and plugins with the runtime registries.

## Mapping a feature to its tests

Add a fragment `map.d/<NNN>.json` for your card (one file per card, so parallel cards never edit the same file):

```json
{
  "features": [
    { "id": "command:graphql", "kind": "command", "tests": ["GraphQlStepTest", "alldep-jar/src/test/resources/codegen-corpus/tests/26-graphql.sel"] },
    { "id": "--endpoint", "kind": "flag", "tests": ["ImportCliTest#graphqlEndpointFlag"] },
    { "id": "protocol:graphql-subscriptions", "kind": "protocol", "declared": true, "tests": ["e2e/tests/app-graphql.spec.ts"] }
  ]
}
```

- `id` is the full id, or a bare name plus `kind` (`"id": "goto", "kind": "command"`). Common kind aliases are accepted (`seleasy-command`, `cli-flag`, `config-field`, `endpoint`, `spa-route`, …). A known kind with an id that is not in the inventory fails, so typos surface.
- A feature the inventory cannot see (a protocol, a report view) takes its own kind plus `"declared": true`. It is listed under "Declared by cards" and must have tests. An unknown kind without `declared` fails, so a typo such as `comand` surfaces.
- A test is a repository path (forward slashes, no `.` or `..` segments) to a test file, or a file name that is unique among them, with or without extension (`CommandTest`, `seleasyComplete.test.ts`). Test files are: `*Test.java`, `*IT.java` and `*.sel` under `alldep-jar/src/test/`; `*Test.java`/`*IT.java` under `plugin/src/test/`; `frontend/src/**/*.test.ts(x)`; `e2e/tests/*`; `vscode-extension/test/*.test.mjs`; `tools/smoke/test-*.mjs` and `*.sh`; `dogfood/tests/*.sel`; `sample-project/**/*.sel` (the codegen goldens transpile the corpus and project scripts). `#member` after it must occur in that file as a whole word (a test method name, say).
- `map.json` holds the Δ186 seed (rows found by `suggest` and reviewed by hand). Rows for one id in several files are merged.

## The gap allowlist

`allowlist.json` lists the features that had no test when the gate was added. `allowlist-seed.txt` is a frozen copy of that day's list (its sha256 is `FeatureMatrix.SEED_SHA256`; never regenerate it). The check fails when:

- a feature has no test and is not on the allowlist (so every new feature needs a test in the same change);
- an allowlist entry is not in the seed (closing one gap cannot free a slot for a new untested feature);
- an allowlisted feature now has a test, or no longer exists (delete its line: the list only shrinks);
- the list is longer than `FeatureMatrix.ALLOWLIST_CEILING` (lower the ceiling together with the list; never raise it);
- `docs/reference/feature-matrix.md` is out of date (run `generate`).

Declared features never go on the allowlist.

**Parallel cards.** Each card adds its own `map.d/<NNN>.json`, so map rows never conflict. Closing a gap deletes one line of `allowlist.json` (distinct lines merge cleanly). The generated page's counts change with every card, so after merging several cards run `generate` once and commit the page, as with `commands.json`.

## Coverage gates (same card)

- Backend: the root `pom.xml` JaCoCo `check` holds the bundle floor `gatf.coverage.line.min` plus one line floor per package at the level measured on 2026-11-16 (whole percent, rounded down). Branch coverage is in the report (`alldep-jar/target/site/jacoco/`). Only ever raise a floor.
- Frontend: `frontend/vitest.config.ts` coverage thresholds at the measured levels, with `json-summary`, `html` and `lcov` reports in `frontend/coverage/`.
- CI (`ci-build.yml`) uploads `backend-coverage` and `frontend-coverage` artifacts and writes the `summary` table to the run page.

---
title: Watch a filtered suite
sidebar_position: 28
---

# Watch a filtered suite

`gatf test --watch` re-runs the changed scripts and the last failures every time you save. Give it your usual `--tag` or `--grep` and every re-run stays inside that filter:

```bash
gatf test --tag smoke --watch
```

Saving `tests/ui/login.sel` then re-runs `login.sel` only if it is tagged `@smoke`; saving a `@smoke` script re-runs that script, not every `@smoke` test. Enter re-runs the whole `@smoke` suite with the failures first, `f` only the failures, `q` quits.

## How the filters combine

Each re-run is a child `gatf test` with your arguments plus `--focus` patterns for the changed files and the failures:

| Filter | Combined with |
|---|---|
| `--grep`, `--tag` | each other: OR |
| `--focus` | the `--grep`/`--tag` group: AND |
| `--grep-invert` | everything: always excludes |

You can use `--focus` yourself, for example to narrow a tagged run to one folder:

```bash
gatf test --tag smoke --focus 'tests/ui/checkout/'
```

`--focus` cannot be given together with `--watch`, which sets it for each re-run.

A change to a file the last run did not know as a suite (a library script, the config, a properties file) runs the whole filtered suite, failures first.

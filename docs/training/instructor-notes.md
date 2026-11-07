---
title: Instructor notes
sidebar_position: 16
---

# Instructor notes

How to run the course for a group, and how the labs are kept working.

## Formats

| Format | Covers |
|---|---|
| One day | Modules 1, 2, 4 and 6, with the capstone's API suite as the afternoon exercise |
| Two days | Day 1: modules 1 to 4. Day 2: modules 5 to 7 and the capstone |
| Three days | The two days, then a third for the "b" and "c" modules (3b, 4b, 4c, 5b, 5c, 6b), each after the main module of its track |
| Self-paced | Any order after module 1; learners check each lab with `verify` |

Each module is a 30 minute lesson followed by its 20 to 40 minute lab. Demo the lesson's snippets live against the training shop rather than from slides: they use the shop's real endpoints and pages. Keep the self-check for the end of the lab; the answers are on the page, so ask learners to answer before they scroll.

## Before the session

- Check every machine: `gatf version`, `java -version` (21), and Chrome for modules 2, 5, 5b and 5c. Tesseract (with `eng.traineddata`) is optional, for the OCR part of module 5b.
- Run `gatf tools install wperfk` on every machine for module 3: on a locked-down network the download can fail, and the lab then needs the engine copied by hand ([offline install](../load-tools.md#offline--air-gapped-install)).
- Run all the labs once on the room's network from the repository folder: `java tools/training/TrainingLabs.java check --ui --jar ~/.gatf/versions/6.0.0/lib/gatf.jar`. It starts its own training shop, runs every solution and every start state, and prints one line per lab.
- Have the partner key ready for module 4: the training shop's default is `partner-key-7f3a9c`. Set `TRAINING_PARTNER_KEY` before `serve` to use your own. Module 6b's webhook inbox takes `TRAINING_HOOK_TOKEN` the same way (default `hook-token-51c2e8`).
- Modules 3b and 6b run the web console (`gatf ui`): give each learner their own port if they share a machine. The console writes the config it runs back with every default filled in, so learners should keep their work in git.

## Common problems

| Symptom | Cause and fix |
|---|---|
| Every API test fails with `ConnectException` | The training shop is not running, or runs on another port: start `serve`, or change `baseUrl` |
| A UI script fails with `Browser did not start` | Chrome did not start: see `logs/gatf.log`. A driver that does not match the installed Chrome, or Chrome running as root without `--no-sandbox`, are the usual causes ([troubleshooting](../guide/troubleshooting.md#a-ui-script-fails-with-browser-did-not-start)) |
| Module 3 numbers differ wildly between learners | Expected: they depend on each machine. `verify` uses recorded engine output, so the lab's check is the same for everyone |
| Module 4 run stops with `Secret refs could not be resolved` | `TRAINING_PARTNER_KEY` is not set in that terminal |
| Module 5 fails at `0 invoices` on a second run | The training shop keeps its invoices: `curl -X POST http://127.0.0.1:8090/api/reset`, or restart `serve` (module 5c too) |
| Module 5b says `best match 0.6..., below the threshold` | The template was not cut from this screen (or the browser zooms): save it again with `imgsave` from the legend page |
| Module 5c's `email receive` fails with `Connection refused` | The config's `mailSimulator` is missing or disabled, or ports 3025/3143 are taken by another program |
| Module 6b's run fails but no message arrives | `gatf-notify.json` is not in the folder `gatf ui` serves, the server was not restarted, or `TRAINING_HOOK_TOKEN` is not set for the server (the inbox answers 401): the server log says which |
| Module 7 says `Unknown perfConfig.type 'sequential'` | The jar has no `META-INF/services` entry, or it is not under `tests/plugins/` |
| `verify` says "no GATF jar" | Pass `--jar` or set `GATF_JAR` to `lib/gatf.jar` in the install folder |

## How the labs stay green

Each lab folder holds `lab.json`, which says what "done" means:

```json title="lab.json"
{
  "title": "Foundations: API test cases",
  "page": "docs/training/foundations-api.md",
  "status": "ready",
  "runs": [
    { "config": "gatf-config.json", "exit": 0, "passed": 5, "failed": 0 },
    { "config": "gatf-config.json", "args": ["--tag", "smoke"], "exit": 0, "passed": 2, "failed": 0 }
  ]
}
```

A run can also list `absent` strings that must not appear in `out/` or `logs/` (`$NAME` means the value of the environment variable `NAME` as the run sees it, such as `$TRAINING_PARTNER_KEY`; console runs also scan the schedule history and the files they record), `contains` checks on files after the run, `env` for that run only, and `"needs": ["browser"]` or `["ocr"]`. A lab with `"engine": "fixture"` runs its load cases against recorded wperfk output. A run with `"console"` drives `gatf ui` instead of `gatf test`: `"execute"` runs `files` from the Execute view (with `"watch": true` it records the `/loadlive` feed to `loadlive.txt`), and `"schedule"` clicks **Run now** on `schedule`, checks the run's `status` and records what the shop's webhook inbox received in `hooks.json`.

`tools/training/TrainingLabs.java check` runs every lab's solution, which must meet every run, and its start state, which must not: a start state that already passes would leave the learner nothing to do. CI runs it in two places:

- `TrainingLabsIT` in the Maven build runs the labs that need no browser, and checks that a deliberately broken solution fails the check;
- the **Training labs** workflow (`.github/workflows/training-labs.yml`) runs every lab, including the browser ones, on each change to the labs, the training pages or GATF itself. Runs that need Tesseract run only with `check --ocr`.

`TrainingCurriculumTest` checks that every module page has its objectives, lesson, lab and self-check sections, that every lab has a page and every page's lab exists, and that every lab script transpiles.

## Adding or changing a lab

1. Write the solution first and run it: `java tools/training/TrainingLabs.java check --only <module> --keep` keeps the work folders for inspection.
2. Derive `start/` from it by removing the parts the learner writes, leaving a `TODO` comment for each. `check` fails if `start/` already passes.
3. Point every URL at `http://127.0.0.1:8090`: the runner rewrites it to its own training shop.
4. Update the module page, keeping its sections, and the table on the [training overview](index.md).

A module that is planned but not written yet can have its page and a lab folder with `"status": "stub"`: its page and README say `TODO(stub)`, and `check` lists and skips it until the lab is written.

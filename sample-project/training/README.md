# GATF training labs

The labs of the [GATF training course](https://sumeetchhetri.github.io/gatf/docs/next/training) (pages in
[`docs/training`](../../docs/training/index.md)). Every lab tests the **training shop**, a small API and two pages
served by one JDK-only file:

```bash
java tools/training/TrainingLabs.java serve          # from the repository folder: http://127.0.0.1:8090
```

Each lab folder has `start/` (where you work, with `TODO` comments), `solution/` (one way to finish it) and
`lab.json` (what "done" means). Check your own work from the repository folder:

```bash
java tools/training/TrainingLabs.java verify foundations-api --jar <path to gatf.jar>
```

| Lab | Module |
|---|---|
| `foundations-api` | 1. API test cases |
| `ui-seleasy` | 2. UI tests with seleasy (Chrome) |
| `load-slos` | 3. Load and SLOs |
| `live-load-view` | 3b. Live load view (web console) |
| `workflow-data` | 4. Workflows, data, profiles and secrets |
| `data-matrices` | 4b. Data matrices |
| `database-testing` | 4c. Database testing |
| `rpa-desktop` | 5. RPA and desktop apps (Chrome) |
| `image-ocr` | 5b. Image and OCR locators (Chrome; Tesseract for the OCR part) |
| `documents` | 5c. Excel, PDF and email steps (Chrome) |
| `ci-integration` | 6. CI integration |
| `notifications` | 6b. Notifications (web console) |
| `extending-plugins` | 7. Extending with plugins |
| `capstone` | Capstone project |

## In CI

`java tools/training/TrainingLabs.java check [--ui]` runs every solution (it must meet every run in `lab.json`) and
every start state (it must not), against its own training shop on a free port. `TrainingLabsIT` runs it in the Maven
build without the browser labs, and `.github/workflows/training-labs.yml` runs all of them. `TrainingCurriculumTest`
checks that every lab has its page and every lab script transpiles.

`lab.json`:

| Key | Meaning |
|---|---|
| `title`, `page` | the lab's name and its page under `docs/training/` |
| `status` | `ready`, or `stub` for a lab still to be written (listed and skipped) |
| `needs` | `["browser"]`: run only with `--ui` (`verify` always runs it) |
| `engine` | `"fixture"`: load cases run against recorded wperfk output (`--real-engines` for the real one) |
| `env` | extra environment variables for every run |
| `runs[]` | `config`, `args`, the expected `exit`, `passed` and `failed`; `absent`: strings that must not appear in `out/` or `logs/` (`$NAME` means the value of the environment variable `NAME` as the run sees it, such as `$TRAINING_PARTNER_KEY`; console runs also scan `gatf-schedules-history.jsonl` and the files they record); `contains`: file → strings it must contain after the run; `env`: extra environment variables for this run; `needs` per run (`browser`, or `ocr` for runs that need Tesseract: only with `--ocr`) |
| `runs[].console` | instead of `gatf test`, start `gatf ui` on a free port: `"execute"` runs `files` from the Execute view (with `"watch": true`, the `/loadlive` feed is saved to `loadlive.txt`); `"schedule"` fires `schedule` with Run now, compares the run's `status` and saves the history to `history.json` and what the training shop's webhook inbox received to `hooks.json`. Counts are checked only when given |

Every URL in a lab is `http://127.0.0.1:8090`; the runner rewrites it to its own training shop. A `plugin-src/`
folder is compiled against GATF and packaged into `<testCaseDir>/plugins/training-plugin.jar` before the runs.

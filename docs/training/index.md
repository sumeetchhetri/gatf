---
title: Training
sidebar_label: Overview
sidebar_position: 1
---

# GATF training

A hands-on course in seven tracks, from a first API test to writing your own plugin. Every module has objectives, a 30 to 60 minute lesson, a lab with a starting state and a solution, and a self-check quiz. A capstone project ties the tracks together, and the [instructor notes](instructor-notes.md) cover running the course for a group.

The labs are in the repository under [`sample-project/training`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training). They all test the same small application, the **training shop**, which ships with GATF's sources. CI runs every lab solution against the shop on every change, so the lessons and labs stay in step with GATF.

## Tracks

| Track | Module | Time | Lab |
|---|---|---|---|
| Foundations | [1. API test cases](foundations-api.md) | 50 min | `foundations-api` |
| UI | [2. UI tests with seleasy](ui-with-seleasy.md) | 60 min | `ui-seleasy` |
| Load | [3. Load and SLOs](load-and-slos.md) | 50 min | `load-slos` |
| Load | [3b. The live load view](live-load-view.md) | 40 min | `live-load-view` |
| Workflow and data | [4. Workflows, data, profiles and secrets](workflow-and-data.md) | 60 min | `workflow-data` |
| Workflow and data | [4b. Data matrices](data-matrices.md) | 55 min | `data-matrices` |
| Workflow and data | [4c. Database testing](database-testing.md) | 60 min | `database-testing` |
| RPA | [5. RPA and desktop apps](rpa-and-desktop.md) | 60 min | `rpa-desktop` |
| RPA | [5b. Image and OCR locators](image-and-ocr.md) | 45 min | `image-ocr` |
| RPA | [5c. Excel, PDF and email steps](documents.md) | 50 min | `documents` |
| CI | [6. CI integration](ci-integration.md) | 55 min | `ci-integration` |
| CI | [6b. Notifications](notifications.md) | 45 min | `notifications` |
| Extending | [7. Extending with plugins](extending-with-plugins.md) | 70 min | `extending-plugins` |
| All | [Capstone project](capstone.md) | 2 to 3 hours | `capstone` |

Modules 1 to 7 take about seven hours: each has a 30 minute lesson and a 20 to 40 minute lab. The six "b" and "c" modules add about five hours; each builds on the main module of its track (3b on 3, 4b and 4c on 4, 5b and 5c on 5, 6b on 6). Module 1 comes first; after it, the tracks are independent, except that module 7 builds on the load engine from module 3.

## Before you start

You need:

- GATF installed and on your `PATH` ([Install](../guide/getting-started/install.md)): check with `gatf version`. It brings Java 21, which the training shop also uses.
- A copy of the repository, for the labs and the training shop: `git clone https://github.com/sumeetchhetri/gatf.git`, or download it as a ZIP from GitHub.
- For modules 2, 5, 5b and 5c: Chrome. GATF's Selenium Manager finds or downloads a matching driver ([First UI test](../guide/getting-started/first-ui-test.md)).
- Optional, for the OCR part of module 5b: Tesseract with its English language data (`eng.traineddata`).

Work through [Getting started](../guide/getting-started/index.md) first if GATF is new to you: module 1 assumes you have run one test.

## Start the training shop

From the repository folder, in a terminal you keep open for the whole course:

```bash
java tools/training/TrainingLabs.java serve
```

```text
training shop on http://127.0.0.1:8090  (API http://127.0.0.1:8090/api/health, shop http://127.0.0.1:8090/shop/, back office http://127.0.0.1:8090/backoffice/)
```

It is one Java file with no dependencies. It serves:

| URL | What |
|---|---|
| `/api/health`, `/api/products`, `/api/products/ID` | public JSON API |
| `POST /api/login` | user `trainee`, password `gatf-training`; returns a bearer token |
| `/api/orders`, `/api/orders/ID` | orders (create, read, delete); needs the token |
| `/api/partner/stock` | needs the header `X-Api-Key` with the partner key (module 4) |
| `/dev/api/…`, `/staging/api/…` | the same API as two "environments"; `/api/whereami` says which one answered |
| `/shop/` | the shop page: sign in, add to cart, check out (module 2) |
| `/backoffice/` | an invoices form and table (modules 5 and 5c) |
| `/kiosk/`, `/kiosk/legend` | a kiosk painted on a canvas, and its icons as images (module 5b) |
| `/search/…` | a search store (an Elasticsearch-style subset) holding every order in an `orders` index (module 4c) |
| `/api/hooks/NAME` | a webhook inbox: `POST` with `Authorization: Bearer hook-token-51c2e8` records the body, `GET` lists them (module 6b) |
| `POST /api/reset` | forgets every order, invoice, stored document and webhook message; reset between runs of a lab that counts them |

Every lab expects the shop at `http://127.0.0.1:8090`. To use another port, run `serve 8091` and change the URL in the lab's config.

## How a lab works

Each lab folder has:

- `start/`: where you work. It runs, but it is incomplete: the `TODO` comments say what to add.
- `solution/`: one way to finish it. Look at it after you have tried.
- `lab.json`: what "done" means: for each run, the exit code and how many tests pass.

Run your work with `gatf test` from the `start` folder, as in any GATF project. When you think you are done, let the lab check it:

```bash
java tools/training/TrainingLabs.java verify foundations-api --jar ~/.gatf/versions/6.0.0/lib/gatf.jar
```

```text
well done: foundations-api meets every check (2 run(s))
```

`verify` copies your `start` folder, starts its own training shop on a free port (with empty data), runs the lab's checks and prints what is still missing. `--jar` is the GATF jar: `lib/gatf.jar` in the install folder (on Windows, under `%LOCALAPPDATA%\gatf`), or set `GATF_JAR` once. `java tools/training/TrainingLabs.java list` lists the labs. The load labs check against recorded engine output through a small shell script, so on Windows run `verify` for modules 3, 3b, 7 and the capstone from WSL or Git Bash. For modules 3b and 6b, `verify` starts `gatf ui` itself, on a free port.

## Next

Start with [module 1: API test cases](foundations-api.md).

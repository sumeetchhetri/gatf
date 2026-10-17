# GATF end-to-end tests

Two e2e layers, both requiring a browser (so they run on a workstation / PR CI, not the push build):

## 1. `/app` SPA e2e — Playwright (this directory)
Drives the embedded React console against a **live GATF server** seeded with `sample-project`.

```bash
# once: build the shaded jar + install the browser
mvn -q -pl alldep-jar -am package -DskipTests
cd e2e && npm ci && npm run install-browser
# run
npm test
```

`playwright.config.ts`'s `webServer` launches `start-gatf-server.sh`, which resolves the shaded jar,
copies `sample-project` to a scratch dir, and starts `GatfConfigToolUtil -configtool <port> 127.0.0.1 .`
(serving `/app`). Playwright waits for `/app/`, runs the specs, then tears the server down.

The specs run one file at a time (`workers: 1`), always: they all share one server, one scratch project and one
executor. Without `CI`, Playwright reuses a GATF server already listening on the port; the bug-fix specs clear their
own leftover fixtures first, so re-running on a reused server works.

Specs: `app-smoke` (shell + primary-tab navigation), `app-testfiles` (the `/testcasefiles` → SPA path),
`app-editor` (open a `.sel` in the CodeMirror editor), `app-config` (edit + save the executor config),
`app-execute` (the Execute controls render). These 6 run by default.

### Grid workflows (`app-workflow-grid`, T4c)
Three heavier specs — saving a `.sel` (server-side transpile+compile parse-validation), running a
selenium script to a terminal state, and opening the online debugger — need the server-side toolchain /
a Selenium Grid. They **skip** unless `GATF_SELENIUM_GRID` is set (the launcher maps it to
`SELENIUM_REMOTE_URL` for the GATF server only — Playwright reserves `SELENIUM_REMOTE_URL` to route its
*own* browser through a Grid, so don't set that one):

```bash
export GATF_SELENIUM_GRID=http://localhost:4444   # e.g. selenium/standalone-chrome
cd e2e && npm test
```

Or with a **local** headless Chrome instead of a Grid (Δ163n), give a chromedriver that matches the installed Chrome; the
launcher adds `--headless=new --no-sandbox --disable-dev-shm-usage` to the scratch config's chrome driver arguments:

```bash
GATF_E2E_CHROMEDRIVER=/path/to/chromedriver [GATF_E2E_CHROME_BINARY=/path/to/chrome] npm test
```

`GATF_E2E_JAR=/path/to/gatf-alldep-jar.jar` runs the suite against a given build (e.g. the previous release, to show a
new spec fails there). `app-bugfixes-163n` holds one spec per bug fixed in Δ163n (Test Files list/tree/URL state,
error markers, rename, upload, editor cursor, debugger restart); its debugger spec needs a Grid or a local chromedriver.
`app-bugfixes-163p` holds one spec per editor bug fixed in Δ163p (viewport layout at 1280 px and phone width, one toolbar
row, collapsed folders, tooltips, the folder chevron, seleasy errors, saving after an error), and `app-heal-watch-163p`
runs Heal (fail, heal, accept, re-run green) and Watch (save re-runs) from the editor; it needs a Grid or a local
chromedriver and uses `tests/fixtures/heal-page.html`, sent to the browser as a `data:` URL (a `file://` URL does not exist inside a Grid or Docker browser).

Δ202 adds a smoke per SPA route (`app-routes-202`: every `#/` route by deep link and from the nav, `#/viewer`,
`?report=`, an unknown hash, back/forward, with no page error and no 5xx), the Trace Viewer
(`app-trace-viewer-202`, on the checked-in `frontend/src/trace/fixtures/dom-v2.trace.zip`), import and export
(`app-import-export-202`: save a cURL import and open it in Test Files; the test-case workbook download), and a load
run (`app-load-run-202`: picks `gatf-config-load.xml`, starts `sample-project/load-server` on port 8880 and runs
`tests/load/load-suite.xml` for its 30 s; skipped when 8880 is taken).

## 2. Recorder e2e — `tools/smoke/trace-e2e.sh` (Selenium-facing)
Runs the full recorder suite against a real Selenium Grid over a live click, then validates the
produced `trace.zip` with `tools/smoke/validate-trace.mjs` (node). This is the run that de-risks the
CDP/BiDi-facing recorder code (screencast, Profiler/Performance, per-action hook) + the `se:cdp`
acquisition path.

```bash
SELENIUM_REMOTE_URL=http://localhost:4444 JAVA_HOME=/path/to/jdk tools/smoke/trace-e2e.sh --build
# BiDi transport instead of CDP: add TRACE_PROTOCOL=bidi
# browserProtocol per run: --protocol cdp|hybrid|auto|bidi|noop-cdp; cdp, hybrid and auto must pass 15/15,
# bidi and noop-cdp report the CDP-only checks (cpu, coverage, video) as skipped. TRACE_SEL=<file.sel> runs another script.
```

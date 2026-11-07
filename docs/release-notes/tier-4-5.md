# GATF 6.0.0 release notes (Tier 4 + 5, Δ164–Δ221)

Tiers 4 and 5 widen GATF where Playwright doesn't compete:
- API protocols beyond REST;
- SLO-gated and elastic load;
- unattended runs;
- database testing across SQL, NoSQL, search and key-value stores;
- desktop RPA;
- documents and screen-region locators.

They also lay the quality foundation:
- a feature matrix with coverage gates;
- backend, frontend and e2e test waves;
- security, importer, exporter and performance audits;
- generated reference docs with a drift gate;
- the website and a training curriculum.

The browser layer is now BiDi-first and independent of the Chrome version. The web console runs on Jetty 12 with HTTP/2.

Most features are **opt-in**: an existing config runs as before unless you switch a feature on. The exceptions are under [Behaviour changes](#behaviour-changes). Read that section before you upgrade.

---

## New features and how to switch them on

### API protocols
- **GraphQL** as a first-class step and case type. See [GraphQL](../how-to/graphql.md).
- **gRPC** through server reflection, on grpc-okhttp, with no `.proto` files needed. See [gRPC](../how-to/grpc.md).
- **WebSocket and SSE** steps. See [WebSocket / SSE](../how-to/websocket-sse.md).
- **OpenAPI drift report:** compare a spec with live responses. See [OpenAPI drift](../how-to/openapi-drift.md).

### Load
- **Open-model scenarios** (arrival rate, ramps) on the perf-engine SPI, with wperfk first. See [Open-model load](../how-to/open-model-load.md).
- **SLO thresholds that fail the run** (`gatf-slo.json`). See [SLO thresholds](../how-to/slo-thresholds.md).
- **Live metrics export** to OTLP, Prometheus remote-write and InfluxDB. See [Load metrics export](../how-to/load-metrics-export.md).
- **Live load view** in the web console. See [Live load view](../how-to/live-load-view.md).
- **Elastic load workers** on Docker or Kubernetes. See [Elastic workers](../how-to/elastic-workers.md).

### Workflow, data and unattended runs
- **Environment profiles** (`--profile`). See [Environment profiles](../how-to/environment-profiles.md).
- **Secret references** (`${secret:…}`) resolved at run time and masked everywhere: logs, reports, traces and console. See [Secrets](../how-to/secrets.md).
- **Data-matrix runs** (`gatf test --matrix`):
  - `cartesian`, `zip` and **`pairwise`** modes;
  - `exclude` / `require` rules;
  - named `axes` and a `seed`.

  See [Data-matrix runs](../how-to/data-matrix-runs.md).
- **Schedules and triggers** for `gatf ui`, opt-in through `gatf-schedules.json`. See [Schedules and triggers](../how-to/schedules-and-triggers.md).
- **Notifications** (email, Slack, Teams, webhook) when a scheduled run ends. See [Notifications](../how-to/notifications.md).

### Database testing
- **The `DbProvider` SPI:**
  - SQL over JDBC, MongoDB, Cassandra/ScyllaDB, Redis, **Valkey**, Elasticsearch/OpenSearch, ClickHouse, DynamoDB and Neo4j (read-only queries);
  - values are always bound;
  - assertion connections are read-only.
- **Database assertions** in API, UI and pure-DB cases (`dbAssertions`, `caseType: "db"`). See [Database assertions](../how-to/database-assertions.md).
- **Fixtures** on every store: `db seed`, `snapshot`, `diff`, `restore` and `teardown`.
  - Redis/Valkey TTLs are restored (`compareTtl` to diff them).
  - Neo4j relationships between keyed labels are tracked.
  - Search indices a seed created are dropped on teardown.

  See [Database testing](../how-to/database-testing.md) and [Search and NoSQL stores](../how-to/search-and-nosql-stores.md).
- **Data-source panel** in the web console.

### UI, RPA and documents
- **Desktop automation** with Appium Windows and Mac2. See [Desktop apps](../how-to/desktop-apps.md).
- **`image@` / `ocr@` screen-region locators**. See [Image and OCR locators](../how-to/image-and-ocr-locators.md).
- **Document steps:** Excel, PDF tables and email. See [Document steps](../how-to/document-steps.md).
- **seleasy:**
  - `sleep ${t}`;
  - `var` with numbers, booleans and objects;
  - every parse error has a line and a column;
  - an unknown keyword gets a "did you mean" hint.

### Browser layer
- **`browserProtocol: cdp | bidi | hybrid | auto`**, default `auto`. Hybrid serves everything CDP served, at CDP's fidelity; BiDi takes over when a browser has no usable CDP. See [CDP, BiDi and hybrid](../how-to/cdp-bidi-hybrid.md).
- **No Selenium CDP bindings:** GATF speaks CDP by method name over the session's DevTools socket.
  - A new Chrome or Edge works without a GATF release.
  - A method Chrome drops turns off one feature, with a warning.
  - Degraded features are listed in the trace, the report and the console.
- **CPU profile and coverage work on Edge Grids**, and follow the current tab.
- **Weekly Chrome-dev CI job** (`cdp-dev-channel.yml`): an early warning of CDP changes.

### Quality, docs and tooling
- **Feature matrix with coverage gates** (`docs/reference/feature-matrix.md`). The gap allowlist only shrinks: it is at 238.
- **Generated reference:** config, CLI, seleasy and the REST API, with `DocsDriftTest`.
- **The website**, with versioned docs and local search.
- **Training curriculum:** 14 labs, checked in CI.
- **`gatf docs`:** test-case sheets and a traceability matrix. See [Test documents](../how-to/test-documents.md).
- **Exporter audit:**
  - every seleasy command has an export decision;
  - exported Playwright code type-checks in CI;
  - three exported specs run.

### Web console server
- **Jetty 12 replaces Grizzly.**
  - HTTP/1.1 and HTTP/2 (h2c) on one port.
  - HTTPS with HTTP/2 when `GATF_UI_TLS_KEYSTORE` is set; see [Share the web console](../how-to/share-the-web-console.md).
  - New tuning properties are in [Benchmark and tune](../how-to/benchmark-and-tune.md).

---

## Behaviour changes

These apply without any new setting.

**Assertions and API cases**
- **`expectedNodes` with an operator compares the value** (Δ187b). It used to check only that the node existed. The opt-out is `assertLegacyExistsOnly` / `-Dgatf.assert.legacyExistsOnly=true`. See [Response assertions](../how-to/response-assertions.md).
- **Every HTTP call has a timeout:** 10 minutes by default, `-Dgatf.http.maxTimeoutMs` (Δ204).
- **Data-source errors fail the step**, with a masked message (Δ184).
  - A failing pre-execution hook fails its case.
  - `dsq` on an unknown source fails.
  - Hooks that affect 0 rows succeed.
  - Mongo nested values print as JSON.

**Reports and exit code**
- **A `warn` checkpoint makes its subtest degraded, not failed.** Checkpoints are no longer tests of their own. A subtest or script that passed but fired a `warn` is **degraded** in every report (console, JUnit, JSON, GitHub annotations, PDF / CSV, HTML, web console) and does not fail the run: a suite whose only problem was a `warn` used to exit 1 and was re-run by `--retries`. `gatf test --fail-on-degraded` (or `-Dgatf.failOnDegraded=true`) makes it fail. See [Degraded tests in CI](../how-to/reports.md#degraded-tests-in-ci).

**seleasy**
- **`sleep`:** a literal that isn't a whole number of milliseconds is a parse error. It used to become `sleep(0)`. `sleep ${t}` waits for the value (Δ207).
- **`var x 123` / `true` / `new Date()`** now compile (`Objects.toString`). A single-quoted value keeps backslashes literally (Δ203).
- **`goto` URLs with quotes** navigate as written. Subtest names with `"` or `\` compile (Δ203).
- **Cut-short statements are parse errors** that say what is missing: `http`, `mail`, `id@`, `?`, `??`, `:?`, `else if '`. They used to fail with a JDK index error.
- **Every parse error carries a column.**

**Browser**
- **Default `browserProtocol: auto`** (Δ212).
  - Chrome, Edge and Firefox sessions ask for a BiDi socket. GATF retries once without it if a Grid or cloud refuses.
  - `lognw` and new-tab lines now print. Over CDP they never fired.
  - `traceProtocol` is unset by default.
  - Firefox gets console logging, network logging, netapix and upload over BiDi.
  - `browserProtocol: cdp` restores the old behaviour.
- **Selenium's "Unable to find CDP implementation" warning is off.** `-Dgatf.cdp.versionWarning=warn` brings it back.
- **A CDP feature that degraded comes back on the next run** in the same server JVM.

**Data and fixtures**
- **MongoDB collection names are case-sensitive** in fixtures. Δ201 folded them.
- **JDBC/Cassandra case-variant table pairs** (`Users,users`) fail when the step runs, not at parse time. Exact duplicates are still parse errors.

**Web console and security**
- **Cross-origin browser requests and non-local `Host` headers on a loopback bind get `403`** (Δ188).
  - There is no `Access-Control-Allow-Origin: *` any more; use `GATF_UI_CORS_ORIGINS`.
  - `GATF_UI_HOST=0.0.0.0` without `auth.props` needs the access token.
- **XML parsing loads no external DTDs** (Δ188).
- **Server changes with Jetty** (Δ220):
  - error pages are minimal HTML, with no stack trace;
  - query parameters decode as UTF-8;
  - ambiguous URIs (`%2F`, `//`, `\`) get `400`;
  - an Upgrade the server doesn't perform gets `Connection: close`.

**Importers, docs, plugins**
- **Imported credentials become `${variables}`** with empty values. Playwright output changed in several forms (Δ189).
- **`gatf docs` IDs are stable hashes** (`TC-1A2B3C4D`); `--ids sequential` restores the old ones. It also writes the unlinked-tests and traceability views (Δ190).
- **Plugins:** a plugin named like a built-in logs a WARN; `#` lines in `plugins.txt` are comments.
- **`--watch` with a filter** re-runs only the changed scripts (Δ181).

**Catalog**
- **`commands.json` lists 156 keywords:**
  - `^` and `curl:` were never statements;
  - `]`, `>>>` and `end code` now name their real classes.

**Dependencies**
- **Bumped:** Selenium 4.54 (modules, not `selenium-java`), Jackson 2.18.12, log4j 2.25.5, guava 33.8.0, zt-zip 1.18.3, vite 8 and vitest 5.
- **Removed:** Jackson 1.x, Grizzly, javax.servlet and groovy-servlet.
- **The SPA now targets Safari 16.4+.**

---

## Codegen goldens

Every golden's local `open chrome` line now goes through `__localDriver__` (the BiDi retry, Δ212). `05-variables-code` changed on its four bare `var` lines (Δ203). New corpus scripts: `26-desktop-apps` to `32-db-fixtures`.

## Upgrade notes

1. **Re-generate your own codegen goldens** once (`-Dgatf.golden.update=true`) and review the diff. Expect the driver line.
2. **Suites that relied on exists-only `expectedNodes`:** fix them, or set `assertLegacyExistsOnly` while you do.
3. **A console behind a proxy or on another origin:** pass `Host` through, and set `GATF_UI_CORS_ORIGINS` / `GATF_UI_ALLOWED_HOSTS` as needed.
4. **Grids or clouds that refuse `webSocketUrl`:** GATF retries without it, with one warning. Set `browserProtocol: cdp` to skip the retry.
5. **Upgrade distributed nodes and coordinator together.** The parse-error class moved (`GatfSelCodeParseError`), and degraded-feature maps travel with results.
6. **Mongo fixtures that named collections in a different case** from the database: correct the names.
7. **Re-import Playwright suites** imported before Δ189.
8. **CI that relied on a `warn` failing the run:** add `--fail-on-degraded` to `gatf test`, or set `-Dgatf.failOnDegraded=true`.

## Not yet verified live

These are recorded as open, and none blocks an upgrade:
- the `cdp-dev-channel.yml` workflow on GitHub (its label and issue flow);
- real cloud providers for the CDP auth handshake;
- `gatf.ui.virtualThreads=true` under e2e;
- Safari and device-cloud runs with `browserProtocol: auto`;
- the `-Pdb-it` suite in CI (the sessions ran it locally);
- `HttpStoresIT`, whose Elasticsearch image registry was blocked in the build containers.

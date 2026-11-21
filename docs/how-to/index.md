---
title: How-to guides
sidebar_position: 1
---

# How-to guides

One task per page, with examples you can copy, the options that matter, and what to do when something goes wrong.

## API

- [Chain API calls into a workflow](api-workflows.md)
- [Assert response values](response-assertions.md): compare JSON, XML, header and cookie values
- [Import API tests from OpenAPI, cURL or HAR](import-api-tests.md)
- [Test GraphQL APIs](graphql.md)
- [Compare two environments](compare-environments.md)
- [Test gRPC services](grpc.md)
- [Test WebSocket and server-sent events endpoints](websocket-sse.md)
- [OpenAPI drift report](openapi-drift.md)
- [Data-driven tests](../guide/concepts/data-providers.md)
- [Query databases safely](database-data-sources.md): bind parameters, hooks, masking
- [Assert database rows](database-assertions.md): row and column checks after an API call or UI action, polling, pure DB cases
- [Query search, analytics and key-value stores](search-and-nosql-stores.md): Elasticsearch, OpenSearch, ClickHouse, DynamoDB, Neo4j

## Load

- [Load testing](load-testing.md): load engines, concurrent users, flow to load, distributed agents
- [SLO thresholds](slo-thresholds.md): fail a load run on latency, error-rate and throughput limits
- [Stream load metrics](load-metrics-export.md): OTLP, Prometheus remote-write, InfluxDB
- [Elastic load workers](elastic-workers.md): start Docker or Kubernetes workers for one distributed run

## UI

- [Waits, auto-wait and assertions](waits-and-assertions.md): actionability, web-first and soft assertions, opting out
- [Locators that survive UI changes](locators.md): role, label and test-id locators, strict mode, picking locators
- [Mock network requests](network-mocking.md): fulfil, abort, add headers, replay a HAR
- [Log in once and reuse the session](auth-state.md)
- [Emulate devices and control time](emulation-and-clock.md)
- [Visual regression and accessibility checks](visual-and-accessibility-checks.md)
- [Organise UI suites: subtests, hooks, markers, retries](organise-ui-suites.md)
- [Isolate tests with browser contexts](browser-contexts.md)
- [Mobile apps and device clouds](mobile-and-device-clouds.md)
- [Desktop apps (Windows and macOS)](desktop-apps.md)
- [OCR, QR codes, PDF and files](files-ocr-pdf.md)
- [Check emails and callbacks with the simulators](mail-and-http-simulators.md)
- [Performance budgets and security checks](budgets-and-security-checks.md)
- [Record scripts and crawl an application](record-and-crawl.md)
- [Debug scripts](debug-scripts.md)
- [Browser switches and a custom Chrome binary](browser-switches-and-binary.md): quoted `arguments`, `GATF_CHROME_BINARY`
- [AI healer, planner and generator](ai-healer-and-planner.md)

## Running and reporting

- [Select, parallelise and shard tests](filter-and-shard.md)
- [Watch a filtered suite](watch-a-filtered-suite.md)
- [Run one suite against several environments](environment-profiles.md)
- [Run a suite over a matrix of profiles, browsers and data rows](data-matrix-runs.md)
- [Run in CI](run-in-ci.md)
- [Run suites on a schedule or from a trigger](schedules-and-triggers.md)
- [Get notified when a scheduled run fails or recovers](notifications.md): email, Slack, Teams, webhook
- [Read reports](reports.md)
- [Record, keep and read traces](traces.md): trace modes, what to record, the Trace Viewer, distributed traces
- [Coverage and test-impact selection](coverage-and-test-impact.md): untested pages, `gatf test --changed`
- [Test-case documents and traceability](test-documents.md)
- [Use secrets from env, files or Vault](secrets.md)
- [Traceability views, test-management exports and skeletons](test-management-exports.md)
- [Benchmark, tune and stop the server](benchmark-and-tune.md)

## Tooling and extension

- [Export seleasy scripts to Playwright or Selenium](export-scripts.md)
- [Use GATF from a coding agent (MCP)](mcp-server.md)
- [Extend GATF with plugins](plugins.md)
- [Plugin names and reloading](plugin-names-and-reloading.md)
- [The seleasy VS Code extension](vscode-extension.md)
- [Safari and WebKit](safari-and-webkit.md)
- [Share the web console safely](share-the-web-console.md)

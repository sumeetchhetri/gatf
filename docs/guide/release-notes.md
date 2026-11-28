---
title: Release notes
sidebar_position: 6
---

# Release notes

## GATF 6.0

The current release. Downloads are on the [6.0 release page](https://github.com/sumeetchhetri/gatf/releases/tag/6.0).

Tiers 4 and 5 (Δ164–Δ221) add API protocols (GraphQL, gRPC, WebSocket/SSE), SLO-gated, open-model and elastic load, environment profiles, secrets, data matrices, schedules and notifications, database testing on SQL, NoSQL, search and key-value stores, desktop automation, documents and screen-region locators, a BiDi-first browser layer that works with new Chrome versions without a release, and an HTTP/2 web console server. New features, behaviour changes and upgrade notes are in the [Tier 4 + 5 release notes](../release-notes/tier-4-5.md).

### 6.0: behaviour changes to check first

- **`sleep` checks its argument.** `sleep ${delay}` now waits for the variable's value, read when the step runs; it used to compile to `sleep 0`. A literal that is not a whole number of milliseconds (`sleep 1e3`, `sleep -5`, `sleep soon`, or a value too large for a long) is now a parse error with its line and column, where it also became `sleep 0`. A variable whose value is not a whole number fails the step. See [`sleep`](../seleasy/REFERENCE.md#sleep-for-milliseconds).
- **`expectedNodes` comparisons now compare.** A plain-path entry with an operator (`name,==,alice`, `count,>,0`, `id,regex,…`) used to check only that the node existed, so a wrong expected value passed. It now compares the value, for JSON, gRPC, XML, SOAP and form-text responses, with every operator. Suites that passed can fail. Also fixed with it: `isnull`, `isnotnull`, `isblank` and `isnotblank` now read the node (before, `isnull` always passed and `isnotnull` always failed); `<`, `>`, `<=` and `>=` compare numbers numerically and use the sign of a string comparison (before, `"a" < "c"` failed); a value keeps its commas (`csv,==,a,b`); a bare `#responseHeader[name]` or `#responseCookie[name]` checks that it exists; `==` and `!=` compare numbers as numbers (`1.5` equals `1.50`); header, cookie and operator entries are checked on responses without a body (a 204 or no `Content-Type`), which used to pass whatever they said; a form-text response with a single pair or a value containing `=` is read; `path,==` with no value and `path,isnull,x` fail as malformed. Opt out while you fix suites: `"assertLegacyExistsOnly": true` in the config, or `-Dgatf.assert.legacyExistsOnly=true`. See [Assert response values](../how-to/response-assertions.md).
- **Warnings make a test warned, not failed.** A subtest or script that passed but fired a `warn` checkpoint is now **warned**, in every report: the web console, the console summary, `gatf-junit.xml`, `gatf-results.json`, GitHub annotations, the PDF / CSV run report and the older HTML summary. Checkpoints are no longer counted as tests of their own. Before, each `pass` checkpoint counted as a passed test and each `warn` as a **failed** one, so a suite whose only problem was a `warn` exited 1 and was re-run by `--retries`; it now exits 0. Add `gatf test --fail-on-warned` (or `-Dgatf.failOnWarned=true`) to keep such runs failing. A warned test does not count as passed in the pass rate. See [Warned tests in CI](../how-to/reports.md#warned-tests-in-ci).
- **A failure inside an `if` block fails the script.** In an `if` / `?` / `else if` / `:?` block, an assertion error in the body (a mismatched `alert` / `confirm` text, a database assertion, a `#j` assertion, a check that throws `AssertionError`) used to end the block silently: the rest of the block was skipped, no `else` branch ran, and the script went on green. It now fails the script, in the console, `gatf-junit.xml` and `gatf-results.json`, exactly as the same line outside the `if` does. Only the condition's own lookup decides which branch runs. `??~` soft assertions in a block stay soft. Scripts that passed can fail. See [Assertions inside an if](../how-to/waits-and-assertions.md#assertions-inside-an-if).

- **Behaviour change (Δ240c): a filter that matches nothing exits 2.** `gatf test --grep` / `--tag` (and `-executor` / `-selenium` runs given a filter) that select no test, or a `--last-failed` whose failed tests are all gone from the suite, now exit `2` ("nothing ran") with one line naming the filter, instead of `1`. A shard that gets no files (more shards than files) still exits `0`, and so does `--last-failed` when nothing failed; each prints a line saying why nothing ran. See [Run in CI](../how-to/run-in-ci.md).
- **Behaviour change (Δ240c): config paths resolve against the config's folder.** On the command line an unset or relative `testCasesBasePath` / `outFilesBasePath` (and so `testCaseDir` and `outFilesDir`) now resolve against the config file's folder, not the working directory, so `gatf test /abs/path/gatf-config.json` works from any folder (it aborted with "Testcase directory not found"). A config given by a relative path whose `testCaseDir` exists only under the working directory keeps using it, with a one-line note. `gatf test --matrix` whose rows all match nothing exits `2` too. See [Configuration](../configuration.md).

- **API cases that used to vanish now run (Δ240e).** A case with inline `repeatScenarios` and no `repeatScenarioProviderName` was in no report (the executor failed on it and only logged it); it now runs once per row, with `logicalValidations` checked per row, so a suite can show new failures. A `relatedTestName` case run once per parent row is now one test in the console, `gatf-junit.xml` and `gatf-results.json`, failed when any row failed; it used to read as a flaky pass when a failing row came first.

### Δ231

- **`logicalValidations` fail the case on more paths.** A false expression used to pass a case whose response had no body (a 204 or no `Content-Type`); it now fails it, as it already failed other cases. A data-provider case whose first row failed and a later row passed was reported as a flaky pass in the console summary, `gatf-junit.xml` and `gatf-results.json`; it is now one failed test (each row's own report is unchanged). The failure names the expression and the value of each variable in it (secrets masked): `Logical Validation failed for ($role == "admin") with $role = "viewer"`. See [Check variables with `logicalValidations`](../how-to/response-assertions.md#check-variables-with-logicalvalidations).

### 6.0: fixes

- **seleasy, relative locators:** `relative tag@… <direction> <anchor>` now works with every action and with a property check: `click relative tag@input rightof label@Email` used to fail with "No selector condition specified", and `?? relative … click` or `?? relative … text ='x'` silently dropped the click or the check. See [Locators](../how-to/locators.md#relative-locators).
- **Web console, tables:** column labels line up with their values (number columns were right-aligned under left-aligned labels; some tables centred their labels).
- **Web console, UI run summary:** subtest names and their checkpoint / error messages are in separate columns. See [Reports](../how-to/reports.md).
- **Web console, Test Files:** resting the pointer on the file list widens it over the editor until long names fit; the editor keeps its size.
- **Web console, debugger:** *Restart subtest* works while the script runs: the current step finishes, then the subtest replays from its first statement and pauses there. Before, it failed with `IncompatibleThreadStateException` whenever the script was running after Continue or Step. Step buttons are enabled only while the script is actually paused, and *Suspend* now shows the line the script is on, so you can step from it.

### Δ238

- **Dependencies:** every bundled library is on its newest stable version or the newest release of its major version, which fixes the open advisories in the PostgreSQL driver (42.7.15), Appium `java-client` (10.1.1), Jakarta Mail and BouncyCastle (1.87). The jar no longer carries a second, older copy of BouncyCastle, PDFBox is 2.0.37, and the ECJ compiler that compiles seleasy scripts is 3.46. Saxon 9.1 (2009, only in JBoss's deprecated repository) is no longer bundled. SOAP requests built from a WSDL are now serialised by the JDK's XML transformer. The content is the same, but the whitespace and the XML declaration differ. Versions kept back on purpose, with the reason, are in [Security](../security.md#dependency-updates).

### Δ234

- **Degraded is now Warned.** A test that passed but fired a `warn` checkpoint is reported as **warned** everywhere: `WARNED` in the console, `gatf.status=warned` and `<failure type="warned">` in `gatf-junit.xml`, `"status": "warned"` and `summary.warned` in `gatf-results.json`, `GATF warned:` GitHub annotations, the web console and the older HTML pages; the REST field `suiteStats.degradedTestCount` is now `warnedTestCount`. The flag is `--fail-on-warned` (`-Dgatf.failOnWarned=true`); `--fail-on-degraded` and `-Dgatf.failOnDegraded` still work but are deprecated. "Degraded" now means only CDP features switched off in a run. See [Warned tests in CI](../how-to/reports.md#warned-tests-in-ci).

### Δ230

- **CLI, UI runs whose browser cannot start:** a bad Chrome binary, an unreachable Grid or a driver that crashes at `open` now fails that script with `Browser did not start: <cause>` (FAILED in the console, a JUnit `<error type="BrowserStartFailure">`, `failed` in `gatf-results.json`) and the run exits `1`. Before, the script was not recorded and the run printed `No tests were executed.` (exit `0` in 5.0.0, `1` since 5.0.1). **Behaviour change:** a run that finishes without executing any test now exits `2` instead of `1`. See [Troubleshooting](troubleshooting.md#a-ui-script-fails-with-browser-did-not-start).
- **CLI, `-validate-sel`:** exits `1` on `FAILURE` and `0` on `SUCCESS` (fixed in 5.0.1; now covered by a CLI test).

### Δ232

- **Data providers are enabled unless they say `"enabled": false`.** A provider with no `enabled` key (JSON) or `<enabled>` element (XML) used to be disabled, so its cases ran once without rows; it is now enabled, and the web console's provider form shows it checked. A provider with `"enabled": false` stays off, and a case that uses it (`repeatScenarioProviderName`, a provider validation, the `$_DPA_` template accessor, or a seleasy `#provider` loop) now fails with `provider <name> is disabled` instead of running without its rows. To keep a provider off, set `"enabled": false`: a provider that had no `enabled` key is now loaded at start-up, so one whose file or database is gone now stops the run until you fix it or switch it off. See [Data providers](concepts/data-providers.md).

### Δ233
- **Local Chrome, Edge and Firefox switches:** a driver config's `arguments` reach the browser as separate switches, and a quoted value (`--user-agent="GATF agent"`) stays one switch. `open edge` now applies its `arguments` (they were dropped). `GATF_CHROME_BINARY` / `-Dgatf.chrome.binary` applies to every local Chrome, the debugger and the recorder included, and never to a device cloud. See [Browser switches and a custom Chrome binary](../how-to/browser-switches-and-binary.md).

### Δ235

- **Re-run failed tests:** `gatf test --last-failed` runs only the tests that failed in the previous run (`--from <gatf-results.json|gatf-junit.xml>` for another report, `--last-failed=warned` to include warned tests), down to the failed subtests when `browserContexts: subtest` isolates them, and marks them `"rerun": true` in the merged `gatf-results.json`. Nothing failed exits 0; no readable report exits 2. The web console's Execute and Reports views have a **Re-run failed** button and the MCP `run` tool a `lastFailed` argument. Behaviour change: an Execute-view run now also writes `gatf-results.json` and `gatf-junit.xml` to the output folder, as a CLI run does. See [Re-run only what failed](../how-to/filter-and-shard.md#re-run-only-what-failed).

### Δ236

- **Shuffled runs and test locks (new, opt-in).** `gatf test --shuffle [seed]` runs UI scripts and API test files in a seeded random order (the `@call`s inside a script and the cases inside a file keep their order, Δ240d) and prints the seed (also `summary.shuffleSeed` in `gatf-results.json`); `--shuffle <seed>` replays it. `@lock <name>` in seleasy (script or subtest level) and `"locks": ["name"]` on API cases keep tests that share a name from running at the same time within a run, across workers, browser contexts, simulated users and distributed nodes (the coordinator grants leases; a distributed node and its coordinator must both run 6.0 to use locks). Runs without these flags behave as before. See [Shuffle the order](../how-to/filter-and-shard.md#shuffle-the-order) and [Keep tests apart with locks](../how-to/filter-and-shard.md#keep-tests-apart-with-locks).

### Δ237

- **Export, relative locators:** `gatf export selenium-java` now exports `relative tag@… above|below|leftof|rightof|near <anchor>` with every verb, `??` and `if`, as Selenium's `RelativeLocator` from the anchor's first match (a plain or semantic anchor), where it wrote a TODO line. The Playwright export still writes a TODO, now saying that Playwright has no equivalent. See [Export scripts](../how-to/export-scripts.md).

### Δ239

- **Benchmarks:** `tools/bench/run.sh compare` runs GATF next to Playwright (UI), newman (API) and k6 (load) against one app on the same machine and writes a summary with the machine, the versions and the medians of 5 runs. The method and the numbers are on the website's [Benchmarks](pathname:///benchmarks) page; see [Compare GATF with other tools](../how-to/benchmark-and-tune.md#compare-gatf-with-other-tools).

### Δ240

- **seleasy, negated if chains (behaviour change):** an `ifnot` / `?!` / `else ifnot` / `:?!` block now ends the chain when it runs: the `else` / `else if` branches after it are skipped, as they are after an `if` block that ran. Before, `ifnot id@x { … } else { … }` ran both blocks when `x` was absent and neither when it was present, and a negated `else if` let the branches after it run too. Also: `gatf import curl|postman` now applies `--filter` (only `har` and `flow` did), and `continue` outside a loop says "Continue is allowed only within a loop block" (it said "Break").

### Δ240b

- **Web console address:** `http://127.0.0.1:9080/app` (no trailing slash) now redirects to `/app/`, keeping any query such as `?token=…`; it answered `404`. The 5.0.0 known issue "`#readfile` does not compile" is gone: `#readfile` and `readfile` both compile (fixed in 6.0).

### Δ229

- **Release numbers have two parts.** This release is **6.0**, and the next ones are 7.0 and 8.0; a patch release, if one is ever needed, is 6.0.1. The assets are `gatf-alldep-6.0.jar`, `gatf.zip` and `seleasy-6.0.vsix`, an install goes to `~/.gatf/versions/6.0`, and `gatf version` prints `gatf 6.0`. The VS Code extension's own version needs three parts (VS Code requires it), so the Extensions view lists 6.0 with a trailing `.0`. See [Install](getting-started/install.md).

### Δ240d

- **Behaviour change: a failure inside a positive `if` block fails the script** (see the first list above). The body of `if`, `?`, `else if` and `:?` now runs after its condition is checked, not inside the condition's error handler. Negated blocks (`ifnot`, `?!`, `else ifnot`, `:?!`) already behaved this way.
- **seleasy, nested ifs:** ifs nested four deep or more, with an `else if` / `else ifnot` at an inner level (`if a { ifnot b { ifnot c { if d {} else {} } else {} } else ifnot e {} else {} } else {}`), failed to compile (`___ifcnt___3 cannot be resolved`). They compile at any depth.
- **seleasy, scroll keys:** `scrollup`, `scrolldown`, `scrollpageup` and `scrollpagedown` press **and release** their key. They pressed it only, so the key stayed down for the rest of the script.
- **seleasy, relative locators:** the direction is case-insensitive (`Above`, `RIGHTOF`). `FindCommand` accepted any case but the runtime matched lower case only, so `Above` silently acted on the anchor itself.
- **seleasy, parse errors:** a parse error raised with no statement and no line now reports `Error parsing command: <reason>`, where it was a `NullPointerException`.
- **`--shuffle`:** only files move (UI scripts and API test files); the `@call` statements in a script and the cases in an API file keep their written order, because a later one may depend on an earlier one. The seed line and `--shuffle <seed>` replay are unchanged. See [Shuffle the order](../how-to/filter-and-shard.md#shuffle-the-order).
- **seleasy, `if` with a robot line first:** a `robot` or scroll-key line as the first statement of an `if` / `else if` body replaced the condition: the element was never looked up and the key was pressed twice. The condition is now checked and the key pressed once, in the body.

### Δ240g

- **UI runs, `browserContexts: worker` reuses the browser:** identical scripts now share their worker's browser. Before, every script after the first launched a new one (`replacing a worker browser: this script asks for another browser or other options`), because the key the browser was pooled under was taken after the launch, when Selenium had already written the browser binary it found into the options. On the Δ239 bench shape, 5 scripts make 1 launch where they made 5. See [Browser contexts](../how-to/browser-contexts.md#things-to-know).
- **UI runs, retries after a miss:** a search that has not found its element yet, or found it not visible yet, tries again after 100 ms and then every 200 ms, where it waited the full sleep granularity (1 s) between tries; `??+` waiting for an element to go and transient-provider lookups poll the same way. Every time limit keeps its length, now measured in wall time from the first miss (time paused in the debugger or spent retrying a found element's web-first check does not count), so a locator that takes over a second per try, such as `image@` or `ocr@`, gets fewer tries within it; `sleep` and `??N` keep their meaning. A check that becomes true 50 ms after a miss now passes about 0.1 s later instead of about 1 s later. See [Explicit waits](../how-to/waits-and-assertions.md#explicit-waits).

### Δ240c

- **Web console, config files:** opening a project, switching configs or reloading the Config view no longer rewrites `gatf-config.json` (or the selected config, or `gatf-generator.xml`) with every default filled in; the defaults are applied in memory and only **Save** writes the file. A project with no config still gets one created.
- **CLI, config paths:** an absolute config path is read (it was ignored, so the run used built-in defaults); relative `testCaseDir` / `outFilesDir` resolve against the config file's folder for `gatf test`, `-executor`, `-selenium` and `-validate-sel`.
- **CLI, `-validate-sel <name> <config> <workdir>`:** a bare script name is read from the given workdir; it was always read from `/workdir`, which stays the default when no workdir is given.
- **CLI, exit codes:** `--grep` / `--tag` / a stale `--last-failed` that select no test exit `2`; an empty `--shard` and `--last-failed` with nothing failed exit `0` (see the behaviour changes above).

### Δ240e

- **Behaviour change:** inline `repeatScenarios` cases run, and `relatedTestName` cases run per parent row are one test each (see the first list). An executor that fails, or a repeated (`numberOfExecutions`) run whose first run produced no report, now fails the case with the reason (`the case could not be executed: …`) instead of leaving it out of every report. A case with `repeatScenarioProviderName` no longer collects its provider's rows again on every repeated run (`repeatSuiteExecutionNum`, simulated users): each run uses the rows once.
- **`authDataProvider`:** a provider with `"enabled": false` fails the login case with `provider <name> is disabled` (it failed with `IndexOutOfBoundsException`), and an enabled one without rows says `authDataProvider <name> has no rows`. See [Data providers](concepts/data-providers.md).
- **`gatf import --filter`** now applies to `openapi`, `swagger` and `jmeter` (a regex find on the full URL, counted as `filtered`) and to `playwright` (on the test title); it was ignored for those four. A filter that matches nothing is an error. See [Import API tests](../how-to/import-api-tests.md).
- **`gatf merge-reports`:** a script whose browser did not start stays a JUnit error in the merged `gatf-junit.xml` (an `errors` attribute, as in each shard's own file; it was counted under `failures`), and `summary.shuffleSeed` is kept when every shard used the same seed (`summary.shuffleSeeds` lists them when they differ). See [Filter and shard](../how-to/filter-and-shard.md).
- **Web console, Reports:** re-running a case that fails before it is sent (no suite run yet, no login case) no longer leaves later re-runs waiting for good.

### Δ240f

- **Notification emails keep their results.** A scheduled run that wrote `gatf-results.json` / `gatf-junit.xml` in its first milliseconds, when the run started just after a full second, could send its email without them: the file system stamps files from a clock that trails the system clock by a few ms, so the file looked older than the run. A results file now counts when it is stamped no more than 0.1 s before the second the run started in.

## GATF 5.0.0

The previous major release. Downloads (installers, distribution ZIP, jar and VS Code extension) are on the [5.0.0 release page](https://github.com/sumeetchhetri/gatf/releases/tag/5.0.0).

GATF 5.0.0 includes a single React web console (`gatf ui`) for configuration, editing, recording, crawling, execution, reports and traces; Playwright-style UI testing in seleasy (auto-wait, web-first assertions, semantic locators, network mocking, browser contexts, workers and sharding, visual and accessibility checks); streaming traces with DOM time travel; wperfk as the default load engine; importers and exporters; an AI healer and planner (opt-in); an MCP server; and installers for Linux, macOS and Windows.

What changed from earlier versions, how to switch each feature on, and the upgrade notes are in the [Tier 3 release notes](../release-notes/tier-3.md) (sections "Behaviour changes" and "Upgrade notes").

## Known issues in 5.0.0

Found while writing these docs; the workarounds are in [Troubleshooting](troubleshooting.md).

- For a local `open chrome`, the driver config's `arguments` reach Chrome as one switch, so only the first switch takes effect.
- `GATF_CHROME_BINARY` is not applied to a plain local `open chrome`.

- A UI run whose browser fails to start prints `No tests were executed.` and exits `0`.
- A data provider without `"enabled": true` is disabled.

- `logicalValidations` do not fail a plain test case.
- `#readfile` does not compile; write `readfile`.

- `-validate-sel` exits `0` on `FAILURE`.

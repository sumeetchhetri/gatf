---
title: Export seleasy scripts
sidebar_position: 9
---

# Export seleasy scripts to Playwright or Selenium

```bash
gatf export playwright login.sel        # → login.spec.ts (Playwright Test, TypeScript)
gatf export selenium-java login.sel     # → LoginTest.java (Selenium WebDriver + JUnit 5)
```

```text
Exported login.sel → /home/you/project/login.spec.ts
login → login.spec.ts  {statements=18, exported=18, todo=0, notes=5}
  5 note(s) on behaviour that differs:
   ~ #2 open chrome — the browser is chosen by the Playwright project, not the script
   ~ #3 maximize — maximize has no page-level equivalent; set use.viewport in playwright.config
```

- **Playwright**: semantic locators map to `getByRole`, `getByLabel` and friends, waits and assertions to web-first `expect`, subtests to `test.step`.
- **Selenium Java**: one `<Name>Test.java` per script that needs only `selenium-java` and `junit-jupiter`; `By` locators are the ones seleasy uses, waits poll up to the element timeout, subtests become methods, and `SELENIUM_REMOTE_URL` runs it on a Grid.
- `${name}` values become environment variables (`GATF_NAME`), never their configured values, so no secret is copied into the code. That includes `sleep ${delay}`, whose value must be a whole number of milliseconds when the exported test runs. A literal sleep of any length that fits a long exports; Playwright waits at most 2147483647 ms (about 24.8 days).
- Anything without an equivalent is kept as a `// TODO(gatf-export):` line and listed in the report; the notes (`~`) explain behaviour that differs.
- Every seleasy command has an export decision per target (mapped, partial, structural or unsupported). An unsupported one always becomes a TODO line, and what a partial one leaves out is a TODO or a note. CI typechecks the export of every script in the repo with `tsc --noEmit` and runs the exported e2e specs against a fixture page (`npm run typecheck:export` and `npm run test:export` in `e2e/`).

## What carries over

| seleasy | Playwright | Selenium Java |
|---|---|---|
| `goto`, `back`, `forward`, `refresh` | `page.goto` / `goBack` / `goForward` / `reload` | `driver.navigate()` |
| `click`, `dblclick`, `hover`, `type`, `clear`, `select`, `upload`, `submit`, `scroll` | locator actions (`click`, `fill`, `selectOption`, `setInputFiles`, …) | `WebElement` actions after a wait |
| `role@`, `label@`, `placeholder@`, `testid@`, `alt@`, `title@`, `text@=` | `getByRole`, `getByLabel`, `getByPlaceholder`, `getByTestId`, `getByAltText`, `getByTitle`, `getByText` | seleasy's own resolver, embedded in the class |
| `relative tag@<t> above\|below\|leftof\|rightof\|near <anchor>` | not exported: a TODO (Playwright has no equivalent) | `RelativeLocator.with(By.tagName(…)).above` / `below` / `toLeftOf` / `toRightOf` / `near`, from the anchor's first match |
| `??`, `??N`, `??+`, `??-`, `wait for`, `wait till visible`, `waitready` | web-first `expect(…)` | explicit waits polling up to the element timeout |
| `??~` soft assertions | `expect.soft` | collected and reported at the end of the test |
| `subtest`, `@call`, `func` | local async functions; a subtest runs as `test.step` | methods |
| `beforeAll`, `beforeEach`, `afterEach`, `afterAll`, `only`, `skip`, `fixme` | hooks and `test.step.skip`; `afterAll` in a `finally` | the same structure in the test method |
| `if` / `else if` / `else`, `?` / `:` | `if` / `else` | `if` / `else` |
| `execjs`, `jsvar`, `#tv` | `page.evaluate` | `JavascriptExecutor` |
| `route`, `unroute` | `page.route` / `unroute` | not exported (Selenium has no portable routing) |
| `emulate` | partly: viewport, geolocation, permissions, colour scheme, offline and online | partly: viewport only, as the window size |
| `clock` | partly: `install`, `set`, `fastforward`, `resume` on `page.clock`; `pause` and `uninstall` have no equivalent | not exported |
| `state save` / `state load` | partly: `state save` writes `storageState`; `state load` is a context option in Playwright | not exported |
| `screenshot`, `ele-screenshot`, `screenshot compare` | `page.screenshot`; `toHaveScreenshot` with its own baselines (seleasy baselines are not reused) | `getScreenshotAs`; no comparison |
| `pass`, `warn`, `fail` | a `pass` annotation; `expect.soft(false, …)`; `throw new Error(…)` | a log line; a collected soft failure; `fail(…)` |
| `sleep` | `page.waitForTimeout` | `Thread.sleep` |

**Partly** means the step is exported and the report has a note (`~`) saying what is left out. Anything else, for example data-provider loops (`#provider`, `#sql`, `#mongo`), embedded code blocks (`<<<`…`>>>`), `import`/`include`/`config`, database steps, documents and email, OCR and QR codes, mobile gestures, the simulators, `ws`/`sse` and `graphql`, frames, tabs and dialogs, has no equivalent. It becomes a `// TODO(gatf-export): <the original line>` comment and is listed in the report, so you can port it by hand.

## Run the exported tests

**Playwright:** put the `.spec.ts` files in a Playwright project (`npm init playwright@latest`) and run `npx playwright test`. Browsers come from the project config, not from `open chrome`. Skipped subtests use `test.step.skip`, which needs `@playwright/test` 1.50 or later.

**Selenium Java:** add `org.seleniumhq.selenium:selenium-java` and `org.junit.jupiter:junit-jupiter` to a Maven or Gradle project, put the `<Name>Test.java` files under `src/test/java`, and run the tests as usual. `SELENIUM_REMOTE_URL` sends them to a Grid; otherwise Selenium Manager starts a local browser.

Set the `GATF_*` environment variables the export lists for your `${…}` values before running, in either framework.

## Options

A directory exports every script with an `open` statement and writes `export-report.txt`. Existing files are only overwritten with `--force`; `--strict-locators` makes semantic locators strict in the exported code. All flags: [CLI reference](../reference/cli.md#gatf-export).

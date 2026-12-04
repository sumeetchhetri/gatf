---
title: Record and crawl
sidebar_position: 19
---

# Record scripts and crawl an application

Two ways to get scripts without writing them line by line:

- the **recorder** turns what you do in a browser into a seleasy script;
- the **crawler** explores an application on its own and proposes a starter suite, plus a map of every page it found and how much there is to test on each.

Both start from the web console (`gatf ui`). A coding agent can drive them through the MCP `record` and `crawl` tools (see [MCP](mcp-server.md)).

## Recorder

1. Open **Record**, enter the start URL and pick a browser (Chrome, Firefox or Edge).
2. A visible browser opens at the URL. Use the application as a user would: click, type, pick options, upload files.
3. Each action appears as a seleasy line as you go. The pauses between actions are kept as `sleep` lines, so the script replays at your pace; remove them once auto-wait is on (see [Waits and assertions](waits-and-assertions.md)).
4. **Stop**, then **Save** writes the script into the test folder.

Each step gets the first locator that matches exactly one element on the page, in this order: `testid@`, `role@…[name=…]`, `label@`, then id, name, CSS and XPath. `testid@` uses the project's `testIdAttribute` (default `data-testid`). See [Locators](locators.md).

**⌖ Pick** lets you point at one element in the recording window and get its locator without acting on it. The step it builds fits the element: `type "" <locator>` for a text field, a text area or an editable element (fill in the value), `select index@0 <locator>` for a drop-down (change the index or use `text@` / `value@`), and `click <locator>` for anything else. It is useful for adding an assertion: pick the element, then write `?? <locator> text ="…"` yourself.

Recorded scripts are a starting point. Add assertions (`??`), group steps into subtests and replace typed test data with variables or a data provider.

## Crawler

**Crawl** opens a browser (headless by default), loads the seed URL and walks the application breadth-first through its links, rendering each page like a user would. That includes single-page apps (React, Angular, Vue): it waits for the DOM to settle before reading a page.

| Option | Default | Use |
|---|---|---|
| Seed URL | required | where to start |
| Max pages | 25 | stop after this many pages |
| Max depth | 3 | how many links away from the seed |
| Browser | Chrome | Chrome, Firefox or Edge |
| Headless | on | turn off to watch the crawl |
| Exclude | logout, sign-out, logoff, delete, remove, destroy | a regular expression of URLs never to visit |
| Login URL, user name, password | none | crawl behind a login (see below) |

It stays on the seed's origin. The crawl itself only reads pages: it does not submit forms, so it does not create or change data. Links matching the exclude pattern are never followed, so a crawl does not log itself out or follow destructive links.

### Crawl behind a login

Give the login page, a user name and a password. The crawler finds the password form on the login page, signs in, and then crawls as that user. The proposed suite starts by signing in, with the credentials written as `${username}` and `${password}`, never in clear text. Use a test account: the crawler can see everything that user can.

### What you get

- **A starter suite** (`crawl-suite.sel` unless you name it): a walkthrough that signs in (for a credentialed crawl), then visits each page with a `goto` and fills each form's fields, using the same locator ranking as the recorder. A GET form is submitted; a POST form's submit is left as a comment. Credentials are placeholders: put `username` and `password` in a properties file and load it with `config creds.properties`. Review the locators and add assertions: the suite only walks the app.
- **A coverage map** (`<name>-coverage.json`), saved in the test folder: every page with its depth, forms, fields, required fields, buttons and links, a score and a priority:

| Priority | Means |
|---|---|
| high | many forms, fields or required fields: validation paths worth testing |
| medium | some interaction |
| low | mostly content |
| error | the page failed to load |

### What to do with the map

- **Plan tests from it:** `gatf plan <name>-coverage.json` turns the map into a test plan, and `gatf generate` turns the plan into scripts that are checked before they are written. See [AI healer, planner and generator](ai-healer-and-planner.md).
- **Find untested pages:** in **Reports**, a run's **Coverage** view lists the crawled pages no test visited. See [Coverage and test-impact selection](coverage-and-test-impact.md).

Re-crawl when the application changes, so the map stays current. Maps saved before 5.0.0 carry no element data; re-crawl to get form journeys in plans.

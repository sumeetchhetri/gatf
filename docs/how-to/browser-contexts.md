---
title: Isolate tests with browser contexts
sidebar_position: 15
---

# Isolate tests with browser contexts

Starting a browser per test is slow; sharing one leaks cookies and storage between tests. Browser contexts give each test a clean profile inside one browser.

```json title="gatf-config-ui.json"
{
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "isSeleniumExecutor": true,
  "seleniumScripts": ["cart.sel", "orders.sel"],
  "browserContexts": "subtest",
  "numConcurrentExecutions": 4
}
```

| `browserContexts` | Effect |
|---|---|
| unset or `off` | One shared context per browser, as before |
| `subtest` | Every top-level subtest runs in a fresh context of the script's browser: its own cookies, storage, cache, routes, emulation and clock, disposed when the subtest ends. `storageState` is loaded into each one |
| `worker` | Each worker keeps one browser and runs every script in a fresh context of it, so 4 workers start 4 browsers instead of one per script |

Contexts use WebDriver BiDi `browser.createUserContext` or CDP `Target.createBrowserContext`. Where a session supports neither, GATF keeps the shared context (or a browser per script) and says so once in the run log. The support matrix per browser is in [Browser modes](../browser-modes.md#per-test-browser-contexts-h3).

## Which mode to choose

| You want | Use |
|---|---|
| tests inside one script that can't leak cookies or storage into each other | `subtest` |
| a large suite that spends its time starting browsers | `worker` |
| both | `worker` isolates each script; contexts can't nest, so under `worker` a script's subtests share the script's context |

## Things to know

- **A subtest starts on `about:blank`.** Navigate first in each subtest. `beforeAll`/`afterAll` and the script body run in the default context.
- **Logins carry over through `storageState`.** With `loginOnce` (see [Log in once](auth-state.md)), the login runs once before the run and every new context starts signed in.
- **Routes, emulation and the fake clock are per context**, so a mock set in one subtest does not affect the next.
- **Browser recycling (`worker`)**: the browser is relaunched every 50 scripts (`-Dgatf.contextRecycle=N`, `0` = never), and replaced when it crashes or a script needs a different browser or options. Options means what the script's driver config asks for: the browser binary Selenium Manager finds at launch does not count, so identical scripts share one browser. `-Dgatf.browserContexts=worker` turns it on for one run. At the end, the run log says how many browsers were launched and how many scripts reused one, for example `browserContexts: worker: 1 browser launch(es), 4 script(s) on a reused browser, 0 browser(s) retired early, 0 leaked context(s) disposed` for five scripts on one worker.
- **Tracing with `worker`**: a CDP trace would record nothing inside a pooled context, so such runs trace over WebDriver BiDi (losing the CPU profile, coverage and video), or keep a browser per script when the browser has no BiDi. The run log says which.
- **Unsupported browsers** (Safari, Internet Explorer, `remote-*` and `appium-*` configs) run each script in its own browser, as without contexts. The run log says so once.

The full per-feature isolation table is in [Browser modes](../browser-modes.md#per-test-browser-contexts-h3).

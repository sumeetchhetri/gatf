---
title: CDP, BiDi and hybrid
sidebar_position: 63
---

# CDP, BiDi and hybrid

GATF drives browser features (traces, `route`, netapix, `upload`, console and network logging) over two protocols: the Chrome DevTools Protocol (CDP) and WebDriver BiDi. One setting chooses between them:

```json title="gatf-config-ui.json"
{
  "isSeleniumExecutor": true,
  "seleniumScripts": ["checkout.sel"],
  "browserProtocol": "auto"
}
```

| `browserProtocol` | Effect |
|---|---|
| `auto` (default) | Hybrid when the session has both CDP and a BiDi socket; BiDi only when CDP is unusable (a browser newer than this build's CDP bindings, or `-Dgatf.cdp.disable=true`); CDP only when there is no BiDi socket |
| `hybrid` | BiDi, plus CDP for every feature where BiDi has no command or serves less (table below) |
| `bidi` | BiDi only. CDP-only features are listed as unavailable in one warning per run and skipped, never failed |
| `cdp` | CDP only, as in earlier releases. No `webSocketUrl` is asked for |

Unless the mode is `cdp`, Chrome, Edge and Firefox sessions (local, Grid and device clouds) ask for `webSocketUrl: true` (and `acceptInsecureCerts: true` when the script does not set it), so a BiDi side is always there. If new-session fails while GATF asked for `webSocketUrl` (an old driver, or a Grid or cloud that refuses it), GATF prints one warning and retries once without it; that session then runs on CDP only, as before. A `webSocketUrl` you set yourself is never removed. Safari keeps its earlier rules.

Override it for one run without editing the config:

```bash
java -Dgatf.browserProtocol=cdp -jar gatf-alldep-jar.jar -selenium gatf-config-ui.json
```

## Precedence

1. `-Dgatf.routeProtocol=cdp|bidi`: `route` only.
2. `traceProtocol: cdp`, `bidi` or `hybrid`: tracing and `route`. Unset (the default), they follow the session's protocol.
3. `-Dgatf.browserProtocol`, then `browserProtocol` in the config, then `auto`.

Inside a per-test browser context (`browserContexts`), `route` always uses BiDi, as before.

## What each protocol serves on Chrome and Edge

Generated from the parity matrix (`ParityMatrix`, checked by `TransportParityTest`). Hybrid, and so `auto`, serves every feature CDP serves at CDP's fidelity.

| Feature | `cdp` | `hybrid`, and `auto` with CDP + BiDi | `bidi`, and `auto` with no usable CDP |
|---|---|---|---|
| Trace: network (HAR) | CDP | BiDi | BiDi |
| Trace: console | CDP | CDP | BiDi (reduced: page console and JS errors only: no browser-side Log entries (failed loads, interventions)) |
| Trace: DOM snapshot | CDP | BiDi | BiDi |
| Trace: screenshots | CDP | BiDi | BiDi |
| Trace: response bodies | CDP | BiDi | BiDi |
| Trace: video (screencast) | CDP | CDP | unavailable |
| Trace: performance / memory metrics | CDP | CDP | BiDi (reduced: page-JS subset (JS heap, nodes, resources), not CDP's Performance metrics) |
| Trace: CPU profile | CDP | CDP | unavailable |
| Trace: JS + CSS coverage | CDP | CDP | unavailable |
| Print to PDF | CDP | BiDi | BiDi |
| `route` network mocking | CDP | CDP | BiDi |
| Trace: styled DOM snapshot | CDP | CDP | BiDi (reduced: script serializer: closed shadow roots are not captured) |
| `logconsole` output | CDP | CDP | BiDi (reduced: page console and JS errors only: no browser-side Log entries) |
| `lognw` output | CDP | BiDi | BiDi |
| New-tab tracking | CDP | BiDi | BiDi |
| Browser cache disabled | CDP | BiDi | BiDi |
| TLS certificate errors ignored | CDP | BiDi | BiDi |
| netapix response capture | CDP | CDP | BiDi |
| `upload` (file inputs) | CDP | CDP | BiDi |

Notes on the session features:

- `lognw` prints `Browser Network Request [GET]: url` and `Browser Network Response [200]: url` lines under BiDi and hybrid. Under `browserProtocol: cdp` it keeps its earlier meaning and prints no such lines.
- The tab line reads `New Tab Opened: (url)` under BiDi, which reports no title when a tab opens.
- `-Dgatf.cdp.disable=true` switches off the DevTools binding that these features and tracing use. A few steps still call CDP directly when the session has it: `emulate`, the virtual clock and `upload` inside a per-test context.
- `browserProtocol: cdp` skips the `webSocketUrl` request (and so the retry) altogether.
- Firefox, and any session that has a BiDi socket but no usable CDP, now gets the cache bypass, `logconsole`, `lognw`, tab tracking, netapix and `upload` over BiDi under `auto`, `hybrid` and `bidi`. Under `browserProtocol: cdp` these stay CDP-only, as before.

Video under BiDi only: `-Dgatf.trace.videoPollFps=1..10` records polled screenshots instead (an approximation that competes with the test for the driver).

## Check a run

`tools/smoke/trace-e2e.sh --protocol cdp|hybrid|auto|bidi|noop-cdp` runs a fully traced script against a Grid and validates the trace. Under `bidi` and `noop-cdp` (`auto` with `-Dgatf.cdp.disable=true`) the CDP-only checks are reported as skipped.

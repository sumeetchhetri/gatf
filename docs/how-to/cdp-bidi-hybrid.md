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
| `auto` (default) | Hybrid when the session has both CDP and a BiDi socket; BiDi only when CDP is unusable (the session has no CDP endpoint, its CDP connection fails, or `-Dgatf.cdp.disable=true`); CDP only when there is no BiDi socket |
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
- `-Dgatf.cdp.disable=true` switches off GATF's CDP connection, which these features and tracing use. A few steps still call CDP directly when the session has it: `emulate`, the virtual clock and `upload` inside a per-test context.
- `browserProtocol: cdp` skips the `webSocketUrl` request (and so the retry) altogether.
- Firefox, and any session that has a BiDi socket but no usable CDP, now gets the cache bypass, `logconsole`, `lognw`, tab tracking, netapix and `upload` over BiDi under `auto`, `hybrid` and `bidi`. Under `browserProtocol: cdp` these stay CDP-only, as before.

Video under BiDi only: `-Dgatf.trace.videoPollFps=1..10` records polled screenshots instead (an approximation that competes with the test for the driver).

## Browser versions

There is no supported CDP version range. GATF does not ship Selenium's per-Chrome CDP bindings (`selenium-devtools-vNN`): it sends CDP commands and reads CDP events by name over the session's DevTools websocket, so a GATF release keeps working on Chrome and Edge versions that come out after it. Selenium is not upgraded just for CDP.

- The websocket is the session's `se:cdp` on a Grid (its host and port are replaced by those of the Grid URL you connect to, so a Grid in a container works; `-Dgatf.cdp.rewrite=false` keeps it as advertised), or the local browser's `debuggerAddress`. Grid basic auth in the Grid URL is sent with it. A device cloud (`GATF_CLOUD`) authenticates through Selenium's client config instead; GATF sends those same credentials with the websocket handshake, but only to the cloud's own hosts: the Grid URL's host, or another host under the same cloud domain (`cdp.browserstack.com` next to `hub-cloud.browserstack.com`; BrowserStack, Sauce Labs and LambdaTest are known, `-Dgatf.cdp.authDomains=cloud.example.com` adds yours). They never go to another host that `se:cdp` names, never over plain `ws://` from an `https` Grid, and are never logged.
- CPU profiles and JS + CSS coverage also go over that websocket, so they work on an Edge Grid too (Edge answers Selenium's `goog/cdp/execute` with "unknown command").
- If Chrome removes or renames a method GATF calls (it answers "method not found"), or changes an event GATF reads, only that feature is turned off for the rest of the run, with one warning that names the method. The test is not failed for it, and under `auto` or `hybrid` WebDriver BiDi serves the feature where the table above says it can. `upload` falls back to typing the file paths into the input.
- The features turned off in a run are also listed, with the method and the reason, in the trace's `metadata.json` (`"degraded": {"CPU_PROFILE": "Profiler.start: method not found"}`), in the Trace Viewer header, and on the Selenium run summary report, so a run that looks green still says what it did not record. Nothing is listed when nothing was turned off. Each run starts again with every feature on. In a distributed run each node's list is added to the coordinator's summary, tagged with the node (`Trace: CPU profile on node-2 (Profiler.start: method not found)`).
- CPU profiles and JS + CSS coverage follow the tab the script is on: after `switch to` another tab or window, a profile or coverage started then records that tab, as it did over `goog/cdp/execute`. A profile already running is stopped on the tab it was started on, so it is not lost.
- Selenium's own warning `Unable to find CDP implementation matching NNN` (a local ChromeDriver looking for a `selenium-devtools-vNN` binding GATF does not ship) is not shown, since it never applies to GATF. `-Dgatf.cdp.versionWarning=warn` shows it again. This holds for runs started with the `gatf` command or `java -jar`; under the Maven plugin, Maven's own logging decides.
- A session whose CDP connection cannot be opened prints one warning and runs without CDP (under `auto`, on BiDi).
- `-Dgatf.cdp.timeoutMs` (default 10000) is how long GATF waits for each CDP answer.

For example, a run on a Chrome that has dropped `Network.setCacheDisabled` prints:

```text
[gatf] WARNING: this browser's CDP changed (Network.setCacheDisabled: method not found); Browser cache disabled is off over CDP for this run (WebDriver BiDi serves it where it can). The test is not failed for it (docs/how-to/cdp-bidi-hybrid.md, Browser versions).
```

## Check a run

`tools/smoke/trace-e2e.sh --protocol cdp|hybrid|auto|bidi|noop-cdp` runs a fully traced script against a Grid and validates the trace. Under `bidi` and `noop-cdp` (`auto` with `-Dgatf.cdp.disable=true`) the CDP-only checks are reported as skipped. `--browser edge` runs the same script on Edge.

```bash
docker run -d --name grid -p 4444:4444 --shm-size 2g selenium/standalone-edge:latest
SELENIUM_REMOTE_URL=http://localhost:4444 JAVA_HOME=$JAVA_HOME tools/smoke/trace-e2e.sh --browser edge --protocol cdp
```

### Early warning

The `CDP / BiDi early warning (Chrome dev)` workflow (`.github/workflows/cdp-dev-channel.yml`) runs that check every Monday with `--protocol cdp` and `--protocol bidi` against `selenium/standalone-chrome:dev`, the Chrome that reaches stable in a few weeks. When either fails, the run is red and an issue labelled `cdp-dev-channel` is opened (or commented on, if one is open), with the failed checks and any degraded features in the run summary. Start it by hand from the Actions tab to check a dev Chrome on demand.

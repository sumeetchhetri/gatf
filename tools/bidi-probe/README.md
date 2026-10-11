# tools/bidi-probe

The Δ208 probe. It checks, on a real browser, whether WebDriver BiDi can do what `CdpTransport` does today: each `Capability`, plus the other CDP calls GATF makes outside the trace package (per-test contexts, emulation, cookies, file upload, preload scripts, insecure certificates). The results feed decision D-3 (retire CDP, or keep both).

The tool needs only JDK 21, like `tools/gen-docs`. It is one source file with no build, no classpath and no Selenium. It talks to the driver directly: W3C classic over HTTP, and BiDi and CDP over WebSocket. A result therefore describes the browser and its driver, not a client binding.

## Run

```bash
# the driver must be on PATH (chromedriver, msedgedriver, geckodriver, safaridriver), or pass --driver-bin / --driver-url
java tools/bidi-probe/BidiProbe.java probe --browser chrome  --headless
java tools/bidi-probe/BidiProbe.java probe --browser edge    --headless
java tools/bidi-probe/BidiProbe.java probe --browser firefox --headless
java tools/bidi-probe/BidiProbe.java probe --browser safari            # once: sudo safaridriver --enable

java tools/bidi-probe/BidiProbe.java table bidi-probe-results/*.json   # one Markdown table for all runs
java tools/bidi-probe/BidiProbe.java selftest                          # offline, no browser (tools/smoke/test-bidi-probe.sh)
```

| Option | Meaning |
|---|---|
| `--browser` | `chrome`, `edge`, `firefox` or `safari` |
| `--headless` | headless Chrome/Edge (`--headless=new`) or Firefox (`-headless`) |
| `--driver-url URL` | use a driver (or Grid) that is already running instead of starting one |
| `--driver-bin PATH`, `--driver-arg ARG` | the driver to start, and extra arguments for it (repeatable) |
| `--browser-bin PATH`, `--browser-arg ARG` | the browser binary, and extra browser arguments (repeatable) |
| `--out DIR` | where the JSON result goes (default `bidi-probe-results/`) |

Each run serves a small test page from `127.0.0.1` and opens one session with `webSocketUrl: true`. If the driver refuses that, it opens a classic session instead. The run writes `<browser>-<version>.json` and prints its table. For `--driver-url` on another machine, the browser must still be able to reach the probe's `127.0.0.1` page, so run the probe on the browser's host.

## Columns and statuses

- **BiDi**: standard WebDriver BiDi commands only.
- **goog:cdp** (Chrome/Edge): the same CDP call sent over the BiDi socket through chromedriver's `goog:cdp.sendCommand` extension.
- **CDP** (Chrome/Edge): a direct DevTools socket on `debuggerAddress`, the baseline for what `CdpTransport` does today.
- **classic**: the W3C classic fallbacks `BiDiTransport` already uses (executeScript, screenshot, print).

| Status | Meaning |
|---|---|
| `yes` | the commands were accepted and the effect was observed in the page |
| `accepted` | the commands were accepted, but the effect is not measurable here |
| `partial` | works with a gap (named in the note) |
| `no` | the browser answered unknown command or unsupported operation |
| `error` | any other failure (the note has the message) |
| `none` | the BiDi spec has no command for this, so nothing was sent |
| `n/a` | no BiDi session (for example, a Safari without BiDi) |

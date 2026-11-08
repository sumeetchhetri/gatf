---
title: Browser switches and a custom Chrome binary
sidebar_position: 85
---

# Browser switches and a custom Chrome binary

A driver config's `arguments` holds the switches GATF passes to a local Chrome, Edge or Firefox. Separate switches with spaces. Quote a value that contains spaces, with `"…"` or `'…'`: the quotes are removed and the value stays one switch.

```json title="gatf-config-ui.json"
{
  "isSeleniumExecutor": true,
  "testCaseDir": "ui",
  "seleniumScripts": ["agent.sel"],
  "seleniumDriverConfigs": [
    { "name": "chrome", "arguments": "--headless=new --no-sandbox --window-size=1280,800 --user-agent=\"GATF smoke agent\"" }
  ]
}
```

```sel title="ui/agent.sel"
open chrome
goto https://example.com/
```

```bash
export GATF_CHROME_BINARY=/opt/chrome-for-testing/chrome   # optional: this Chrome instead of the one Selenium Manager finds
gatf test gatf-config-ui.json
```

Chrome starts headless, without the sandbox, at 1280×800, with the user agent `GATF smoke agent`.

- **Quoting.** A quote starts a quoted value at the start of a switch or right after `=`, and only when it is closed; any other quote, such as the apostrophe in `--user-agent=Bob's`, is an ordinary character, so a config without quoted values splits exactly as before. Inside `'…'` everything is literal. Inside `"…"`, backslashes are kept unless they come right before a quote: `\"` is a quote, and a path that ends in a backslash doubles it before the closing quote (`--load-extension="C:\My Ext\\"`) or uses single quotes. Unquoted Windows paths such as `--user-data-dir=C:\gatf\profile` need no escaping.
- **Managed switches.** GATF adds `--ignore-certificate-errors` and `--remote-allow-origins=*` to Chrome (and `--disable-dev-shm-usage --no-sandbox` to `chrome-hdl` / `chrome-dkr`) once, even if you list them too.
- **`GATF_CHROME_BINARY`** (or `-Dgatf.chrome.binary`) applies to every local Chrome: `open chrome`, `chrome-hdl`, `chrome-dkr` without a Grid, browser contexts, the debugger and the recorder. `headless-shell` provisions Chrome for Testing's headless shell (see [Browser modes](../browser-modes.md)); the recorder ignores that value because it needs a visible window. A Grid (`SELENIUM_REMOTE_URL`, `GATF_WITH_GRID`) or a device cloud (`GATF_CLOUD`) never gets the binary: the browser runs on the remote node.
- **A wrong path** fails the run at `open chrome` with `Could not start a new session`, and the message names the binary that Chrome could not start.

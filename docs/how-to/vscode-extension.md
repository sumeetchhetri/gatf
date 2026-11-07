---
title: VS Code extension
sidebar_position: 26
---

# The seleasy VS Code extension

The extension lets you write and debug `.sel` scripts in VS Code: syntax highlighting, completion and hover for every seleasy statement, quick structural checks as you type, and a debugger that steps through a script on a running GATF server. It is generated from the same command catalog as the web editor and the parser, so it knows exactly the statements your GATF version knows.

## Install

Download `seleasy-6.0.0.vsix` from the [6.0.0 release](https://github.com/sumeetchhetri/gatf/releases/tag/6.0.0), then:

```bash
code --install-extension seleasy-6.0.0.vsix
```

Or in VS Code: **Extensions › ⋯ › Install from VSIX…**. Files ending in `.sel` open as seleasy.

## What you get

| Feature | Details | Needs a server? |
|---|---|---|
| Highlighting | keywords, browser names, locators (`id@`, `role@`, …), `@` directives, providers (`#sql`, `#mongo`, …), inline Java (`#j`), embedded code blocks, strings, `${variables}`, numbers. A trailing `// comment` is highlighted; a `//` inside a URL or a string is not | no |
| Completion | every statement keyword; a keyword that needs an argument inserts a trailing space. Triggered by typing, `@`, `#` and space | no |
| Plugin completion | the plugins your project has (built-in, `plugins.txt` and `plugins/` jars), with their docs | yes: read from `GET /api/plugins` |
| Hover | the statement's keyword, the parser class behind it and how it matches | no |
| Diagnostics | unbalanced `{}` and `[]`, unterminated block comments and code blocks; with `seleasy.strictDiagnostics`, also unknown leading keywords | no |
| Debugger | breakpoints, continue, pause, step in/over/out, the current line and the file being run (including files reached through `@call` and `include`) | yes |

The diagnostics are a fast, offline check of the script's structure, not the full compile. To check a script exactly as GATF runs it, save it in the web editor (saving parses, transpiles and compiles it), or run `gatf -validate-sel <file>` or the MCP `lint` tool (see [Debug scripts](debug-scripts.md)). Jumping to an `import`ed, `include`d or `config` file, or to the subtest an `@call` names (Ctrl/⌘-click), is in the web editor, not in the extension.

## Settings

| Setting | Default | Use |
|---|---|---|
| `seleasy.gatfUrl` | `http://localhost:9080` | The running GATF web console, for the debugger and plugin completion |
| `seleasy.gatfToken` | empty | Sent as `?token=` when the console needs its access token (for example when it binds to a non-local address) |
| `seleasy.strictDiagnostics` | `false` | Also warn about unknown leading keywords. Plugin calls and subtest names can trip it, so it is off by default |

## Debug a script

1. Start the web console in the project folder: `gatf ui` (port 9080 by default).
2. Open the project's test-case folder as the VS Code workspace.
3. Open a `.sel` file, set breakpoints in the gutter, and press **F5**.

With no `launch.json`, F5 debugs the open file. To keep a configuration:

```json title=".vscode/launch.json"
{
  "version": "0.2.0",
  "configurations": [
    {
      "type": "seleasy",
      "request": "launch",
      "name": "Debug seleasy (current file)",
      "testcaseFile": "${relativeFile}",
      "stopOnEntry": true
    }
  ]
}
```

`testcaseFile` is the script's path **as GATF knows it**: relative to the configured test-case directory. When the workspace root is that directory, `${relativeFile}` is right. If the workspace root is above it, write the GATF-relative path yourself (for example `ui/checkout.sel`).

The debugger uses the console's HTTP debug protocol, the same one the web editor's debugger uses. A browser opens on the machine running GATF, and the script stops at each breakpoint. The **Variables** view shows the run's state (file, line, session); for page content, use the web console's debugger or a trace.

## Troubleshooting

- **F5 says it cannot connect**: the console is not running at `seleasy.gatfUrl`, or it needs `seleasy.gatfToken`.
- **Breakpoints never hit**: `testcaseFile` does not match the path GATF uses; check it against the file list in the web console's **Test Files**.
- **A plugin keyword has no completion**: the extension reads plugins from the running console; start it, or reload the window after starting it.

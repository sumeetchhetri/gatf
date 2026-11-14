---
title: Use GATF from a coding agent
sidebar_position: 22
---

# Use GATF from a coding agent (MCP)

`gatf mcp` is a [Model Context Protocol](https://modelcontextprotocol.io) server. A coding agent (Claude Code, Claude Desktop, an IDE assistant) connects to it and can then work the way a tester does: list the tests, lint a script, run the suite, read what failed, condense a trace, fix the script and run again. It can also record or crawl new scripts and use the AI healer, planner and generator.

The server speaks MCP over stdio. It only touches files under the project folder you give it.

## Register it

Point `--root` at the project folder (the one that holds `gatf-config.json` or `gatf-config.xml`).

**Claude Code:**

```bash
claude mcp add gatf -- gatf mcp --root /path/to/project
```

**Any client with an `mcpServers` JSON config** (Claude Desktop, IDE assistants):

```json title="mcp.json"
{
  "mcpServers": {
    "gatf": {
      "command": "gatf",
      "args": ["mcp", "--root", "/path/to/project"]
    }
  }
}
```

Without the installer, use `java` as the command and `-jar /path/to/gatf-alldep-6.0.0.jar mcp --root /path/to/project` as the arguments.

Only protocol messages go to stdout. Logs and the output of runs go to stderr, so they never corrupt the protocol stream.

## The tools

| Tool | Does | Main inputs |
|---|---|---|
| `list_tests` | Lists the project's UI scripts (with their `@tags` and subtests) and API test-case files | `dir`, `kind` (`ui` or `api`), `grep`, `limit` (200) |
| `lint` | Parses and compiles a `.sel` script without running it. Returns `status` (`SUCCESS`/`FAILURE`), `error` and `diagnostics` (file, line, column, severity, message) | `file` (required), `config` |
| `run` | Runs `gatf test` and returns the exit code, the end of the console output and the failed tests | `config`, `grep`, `grepInvert`, `tag`, `trace`, `retries`, `workers`, `shard`, `updateSnapshots`, `lastFailed` (`true`: only the previous run's failed tests, as `gatf test --last-failed`), `reporter`, `timeoutSec` (1800) |
| `get_report` | Reads the newest `gatf-results.json`: the summary and the matching tests with errors, tags and attachments | `dir`, `status` (failed, flaky and soft failures by default; or `all`, `passed`, `skipped`, …), `grep`, `limit` (50) |
| `summarise_trace` | Condenses a `*-trace.zip`: last actions, console errors, failed and slowest requests, passive checks, web vitals, screenshots | `path` (required), `limit` (10 per section) |
| `record` | Records a script while a person drives a visible local browser: `start` returns a session id, `steps` the lines so far, `stop` the script, optionally saved and linted | `action`, `url`, `browser`, `sessionId`, `saveAs` |
| `crawl` | Crawls a web app and proposes a starter suite and a coverage map: `start`, `status`, `result`, `stop` | `action`, `seed`, `maxPages` (25), `maxDepth` (3), `headless`, `browser`, `exclude`, `loginUrl`, `username`, `password`, `sessionId`, `saveAs` |
| `heal` | Proposes fixes for a failed step from its trace | `trace` (required) |
| `plan` | Turns a saved crawl map into a test plan | `crawl` (required) |
| `generate` | Turns a plan into linted seleasy scripts | `plan` (required) |

`heal`, `plan` and `generate` use the `ai` block of the project's config when it has one, and work without AI otherwise (see [AI healer, planner and generator](ai-healer-and-planner.md)). They return their results and write nothing into the project. `record` and `crawl` write a script only when you pass `saveAs`.

## The debug loop

The server tells the agent this loop when it connects:

1. `list_tests` to see what exists;
2. `run`, narrowed with `grep` or `tag`, and with `trace: "retain-on-failure"` so failures come with traces;
3. `get_report` for the failed tests, their errors and trace paths;
4. `summarise_trace` on a failed test's trace;
5. edit the `.sel`, then `lint` it;
6. `run` again.

A typical request to an agent: *"Run the checkout tests, find out why they fail and fix the script."*

## Safety

- **Paths stay in the project.** Every file, directory, trace and config path is resolved against `--root`, and one that escapes it (`../`, an absolute path elsewhere) is refused. A file the server writes (`saveAs`) must also resolve inside the project after symlinks are followed.
- **Runs are bounded.** `run` stops a run after `timeoutSec` (default 30 minutes).
- **Secrets stay masked.** Every reply is passed through the same masking as the rest of GATF, so values from `${secret:…}` references come back as `***`. The AI key is never returned.
- **Credentials for a crawl** (`username`, `password`) are passed to the crawler only. Prefer a test account.

---
title: Debug scripts
sidebar_position: 20
---

# Debug seleasy scripts

## Check without running

```bash
gatf -validate-sel /full/path/to/tests/login.sel gatf-config.xml /full/path/to/project
```

It parses and compiles the script and prints `SUCCESS` or `FAILURE` with the error. Use full paths (a bare file name is looked up under `/workdir/`), and read the output: it exits `0` either way in 5.0.0. The web editor does the same check on every save.

## The web editor

**Test Files** fits the window: the file list and the editor scroll on their own, and the page itself does not scroll. The file list keeps a fixed width so the editor stays the main area. When names are cut off, the **⇥** button next to « ⊞ ⊟ widens the list over the editor until they fit, and **⇤** narrows it again; the browser remembers which. The list does not move when you point at it. Folders start collapsed; the folders on the path to the open file open by themselves, and the ones you open stay open (per browser and config). Hover a file, folder or tab for its full path. The chevron is a button: Enter, or the arrow keys (→ opens, ← closes).

The toolbar is one row: **Save**, **▶ Run**, then **Reset**, **🐞 Debug**, **👁 Watch**, **🩹 Heal**, **⌖ Pick** (pick an element in a running recording) and **Rename**. In a narrow window the second group moves into the **⋯** menu.

In a `.sel` file, **Ctrl+F** (**Cmd+F** on macOS) opens the editor's own search bar above the script. It searches the whole file, also the lines that are not on screen, with next, previous, replace, regular expressions and match case. Next to the search field, `3 of 12` says which match is selected and how many there are; `0 of 0` (in red) means none. Past 9,999 matches it reads `9999+`. In other files (`.props`, `.json`, …) the browser's find works as usual. **⌖ Pick** inserts the step the server builds for the element you picked: `type` for a text field, `select` for a drop-down, `click` for anything else. The verb shows next to the inserted line. A file keeps its line endings: a file saved on Windows (CRLF) opens without unsaved changes and is saved with CRLF again. A file that mixes both endings is saved with the one most of its lines use.

Saving writes the file and then parses, transpiles and compiles it. Problems are listed one per line, in seleasy terms, with an ✕ on the line. A broken quote is caught by the parser with its column:

```text
L3:23  Unclosed quote; started at column 23
```

for the line `?? id@passwordId type "secret`. When the generated Java does not compile, the message is a plain one (for example `Type mismatch: String cannot be used as int`) and the compiler's own text is under **details**. The file is on disk even when it has problems; once you edit, the list is marked out of date, and **Save** writes the new text.

## Step debugger

In the console's editor (and in VS Code with the seleasy extension), set breakpoints in the gutter and press **🐞 Debug**. The script starts with the debugger attached, pauses on its first statement, and the current line is highlighted. The debugger needs a JDK (it uses `jdk.jdi`).

| Control | Key | Does | Available |
|---|---|---|---|
| Continue | F8 | runs to the next breakpoint or the end | paused |
| Step over | F6 | runs the line, including any subtest or func it calls, and pauses on the next line | paused |
| Step into | F5 | runs the line and pauses inside the subtest, func or included file it reaches | paused |
| Step out | F7 | goes back to the file that called the current one; the next step continues there | paused |
| Suspend | | stops the script where it is and shows that line, so you can step from it | running |
| Restart subtest | | replays the subtest the script is in from its first statement and pauses there | paused or running |

The status reads **Paused.** or **Running…**. While the script runs, the line it last stopped on stays highlighted and the step buttons are off: a step only makes sense from a pause.

**Restart subtest** replays the whole subtest, also when you are paused inside a func it calls. While the script runs, the current statement finishes first (a WebDriver call can't be cut off midway), then the subtest replays and pauses on its first statement. Outside any subtest it says so and the script carries on. Use it to retry a step after fixing the page or the data, without starting the browser again.

`autoPauseOnElNotFound` in the config pauses a run at a step whose element was not found, so you can fix the page state and resume.

## Run and Watch

**▶ Run** runs the saved script and highlights the line it is on. When the run pauses inside a file it imports or calls (for example `Common.sel` reached through `@call`), the runner opens that file, names it in its header and highlights the line there. It goes back to the script when the run leaves that file. When the run ends, passed or failed, its report opens over the runner. Its first line gives the status, the subtests passed, failed, warned and skipped, and the total time. After a failure, the next line is the failing `file:line` with its error (the exception's type first when it is not one of GATF's own errors, for example `NumberFormatException: empty String`), and under it that line with three lines before and after it. The report doesn't repeat the whole script; the Reports view keeps it behind **Show script**. **×** hides the report, and **Show report** brings it back. Under the runner's controls, **Open in new tab ↗** opens the HTML page and **Open Reports →** goes to the Reports view.

After a failure, the runner also shows the failing line as a row, for example `L1114 Billing/Gap.sel: NumberFormatException: empty String`. Click it (or press Enter on it) to go back to the editor in that file, scrolled to that line, which lights up for two seconds. When the failure is in an imported file, that file opens. **Report** on the same row shows the report again. The problems listed after a save open their line the same way. Between the last step and the report, the status reads **Writing report…**. The trace video and coverage links appear in the open report when they are ready, which takes up to two minutes.

## Watch mode

- In the editor, **👁 Watch** runs the saved script in a runner beside the editor and re-runs it after every save that has no problems. Saving while a run is in progress stops that run and starts the next one when it has ended. Click **👁 Watching** to stop. Save first (Watch is off while there are unsaved edits), and configure a browser as for **▶ Run**. The runner shows a live screencast next to the step list; the frames come from the trace video, so set `traceVideo: true`. Each run's report replaces the previous one beside the editor, and the cursor stays in the editor.
- On the command line, `gatf test --watch` re-runs the changed scripts or API files plus the last failures on every save; Enter re-runs everything (failures first), `f` + Enter only the failures, `q` + Enter quits.

## After a failure

The failed line in the console output is followed by the screenshot and trace paths. Open the trace in **◫ Trace Viewer**: the step list shows the failing step, and with `traceDomSnapshots: full` the **DOM** view shows the page as it was, with **⌖ Pick locator** to get a strict locator for any element of that snapshot. The healer can propose a fix: see [AI healer and planner](ai-healer-and-planner.md).

## Pauses and Ctrl+C

While a run is paused at a step (`autoPauseOnElNotFound`, or a pause from the web console), the console prints `Script is currently in paused state......` once per pause, not every second. The paused position names the file the run is in, relative to the test folder with `/` separators (`lib/Common.sel` for a step inside an imported file), on Windows too.

**Ctrl+C** in the terminal that runs `gatf` (or `-configtool`) stops every run first, paused ones included, and then the server. It no longer waits for a paused script or prints `Couldn't stop Thread[gatf-http-…]`.

## When the browser is closed

If the browser window or its Grid session goes away during a run, the run stops at that step with one line:

```text
Browser was closed during the run (line 5 in checkout.sel)
```

The same line is the error in the report and in the web console's runner; the WebDriver stack goes to the debug log only. No later step runs, and the script is not retried by `seleniumScriptRetryCount`, which is for steps that fail, not for a browser that is gone. Run it again once the browser is back.

A script to try it with: start it, then close the browser window during the `sleep`.

```text
open chrome
goto http://127.0.0.1:8080/
sleep 8000
?? tag@body
```

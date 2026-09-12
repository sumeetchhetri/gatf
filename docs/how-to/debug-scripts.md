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

**Test Files** fits the window: the file list and the editor scroll on their own, and the page itself does not scroll. Folders start collapsed; the folders on the path to the open file open by themselves, and the ones you open stay open (per browser and config). Hover a file, folder or tab for its full path. The chevron is a button: Enter, or the arrow keys (→ opens, ← closes).

The toolbar is one row: **Save**, **▶ Run**, then **Reset**, **🐞 Debug**, **👁 Watch**, **🩹 Heal**, **⌖ Pick** (pick an element in a running recording) and **Rename**. In a narrow window the second group moves into the **⋯** menu.

Saving writes the file and then parses, transpiles and compiles it. Problems are listed one per line, in seleasy terms, with an ✕ on the line. A broken quote is caught by the parser with its column:

```text
L3:23  Unclosed quote; started at column 23
```

for the line `?? id@passwordId type "secret`. When the generated Java does not compile, the message is a plain one (for example `Type mismatch: String cannot be used as int`) and the compiler's own text is under **details**. The file is on disk even when it has problems; once you edit, the list is marked out of date, and **Save** writes the new text.

## Step debugger

In the console's editor (and in VS Code with the seleasy extension), set breakpoints in the gutter and **Debug** the script: step over, step into subtests, continue, with the current line highlighted. The debugger needs a JDK (it uses `jdk.jdi`). `autoPauseOnElNotFound` in the config pauses a run at a step whose element was not found, so you can fix the page state and resume.

## Watch mode

- In the editor, **👁 Watch** runs the saved script in a runner beside the editor and re-runs it after every save that has no problems. Saving while a run is in progress stops that run and starts the next one when it has ended. Click **👁 Watching** to stop. Save first (Watch is off while there are unsaved edits), and configure a browser as for **▶ Run**. The runner shows a live screencast next to the step list; the frames come from the trace video, so set `traceVideo: true`.
- On the command line, `gatf test --watch` re-runs the changed scripts or API files plus the last failures on every save; Enter re-runs everything (failures first), `f` + Enter only the failures, `q` + Enter quits.

## After a failure

The failed line in the console output is followed by the screenshot and trace paths. Open the trace in **◫ Trace Viewer**: the step list shows the failing step, and with `traceDomSnapshots: full` the **DOM** view shows the page as it was, with **⌖ Pick locator** to get a strict locator for any element of that snapshot. The healer can propose a fix: see [AI healer and planner](ai-healer-and-planner.md).

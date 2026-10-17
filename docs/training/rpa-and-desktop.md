---
title: "Module 5: RPA and desktop apps"
sidebar_label: "5. RPA and desktop"
sidebar_position: 9
---

# Module 5: RPA and desktop apps

**Track:** RPA · **Time:** 60 minutes (lesson 30, lab 30) · **Lab:** [`rpa-desktop`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/rpa-desktop) · **Needs:** Chrome; for the desktop part, Windows or macOS with Appium

## Objectives

After this module you can:

- write a bot: a seleasy script that does a repetitive job from a data file;
- loop over a data provider's rows and use each row's values in the steps;
- make a bot wait for the application rather than race it;
- drive a native desktop app with the same statements.

## Lesson

### Automating work, not testing it

RPA (robotic process automation) uses the same tools as UI testing for a different goal: the script does a job, such as keying invoices into a back office that has no API, and its assertions confirm the job is done. Everything from [module 2](ui-with-seleasy.md) applies: semantic locators, auto-wait and traces.

### Loop over rows

A data provider in the config supplies the rows (as in [module 4](workflow-and-data.md)), and a `#provider` block runs once per row, with the row's values as `$name`:

```json title="gatf-config.json"
{
  "testCaseDir": "bots",
  "outFilesDir": "out",
  "isSeleniumExecutor": true,
  "seleniumScripts": ["invoices.sel"],
  "autoWait": true,
  "webFirstAssertions": true,
  "seleniumDriverConfigs": [
    { "name": "chrome", "arguments": "--headless=new" }
  ],
  "gatfTestDataConfig": {
    "providerTestDataList": [
      {
        "providerName": "invoices",
        "enabled": true,
        "providerClass": "com.gatf.executor.dataprovider.FileTestDataProvider",
        "providerProperties": "customer,amount",
        "args": ["data/invoices.csv", "csv"]
      }
    ]
  }
}
```

```sel title="bots/invoices.sel"
// Training lab: a bot that keys invoices from a CSV file into the back office @rpa
open chrome
goto http://127.0.0.1:8090/backoffice/
?? testid@invoice-count text ="0 invoices"

// one pass per row of the "invoices" data provider (bots/data/invoices.csv)
#provider "invoices"
{
	type "$customer" label@Customer
	type "$amount" label@Amount
	click role@button[name='Save invoice']
	// wait for the saved row before keying the next one
	?? text@=$customer visible = true
}

?? testid@invoice-count text ="3 invoices"
```

`#provider "invoices" 0 3` limits the loop to a range of rows; `#counter 5` loops a fixed number of times. The other loops (`#sql`, `#mongo`) are in the [language reference](../seleasy/REFERENCE.md#provider-loop-block).

### Don't race the application

A bot that types the next row while the page is still saving the last one loses data. Give every iteration a sync point that only holds when the application has finished: here, the saved row appearing in the table. `autoWait` covers the element being ready; the sync point covers the application's own work.

### Desktop apps

The same statements drive native apps through Appium: `open appium-windows` (WinAppDriver) or `open appium-mac2`. The app is a capability in the driver config, and locators are accessibility ids (`id@`), names (`name@`) and classes (`class@`):

```sel title="notepad.sel"
open appium-windows
type 'Hello from GATF' id@'15'
?? id@'15' text ='Hello from GATF'
```

The setup (Developer Mode, Appium and its driver, the capabilities) is in [Desktop apps](../how-to/desktop-apps.md), with a runnable example in [`sample-project/desktop`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/desktop). Web-only statements (`goto`, frames, tabs, CSS and semantic locators) fail on a desktop session with a message naming the step.

## Lab

Folder: `sample-project/training/rpa-desktop`. Start the [training shop](index.md#start-the-training-shop) and open `http://127.0.0.1:8090/backoffice/` to see the form the bot will fill.

1. The shop keeps the invoices the bot saves, and the script expects to start from none: before every run, reset its data with `curl -X POST http://127.0.0.1:8090/api/reset` (or restart `serve`). From `start/`, run `gatf test`. The bot opens the back office and fails at the end: there are no invoices.
2. Add an `invoices` provider over `data/invoices.csv` (columns `customer,amount`) to `gatf-config.json`.
3. In `bots/invoices.sel`, add a `#provider "invoices"` loop that types each row's customer and amount, saves, and waits for the saved row.
4. Run `gatf test` (after a reset) until it passes. Then remove the wait inside the loop and run a few times: watch for rows that go missing, and put it back.
5. Add a fourth row with the amount `n/a` to the CSV (`Hooli,n/a`). The back office refuses it and shows an alert. Decide what the bot should do (stop, or skip the row and report it), then remove the row again so the lab's check still finds 3 invoices.
6. Check your work: `java tools/training/TrainingLabs.java verify rpa-desktop`.
7. Optional, on Windows or macOS with Appium set up: run the Notepad or TextEdit example from `sample-project/desktop`. This step is not checked.

The solution is in `solution/`.

## Self-check

1. What makes a script a bot rather than a test?
2. Inside a `#provider` loop, how do you use the current row's `customer` column?
3. Why does the solution wait for the saved row inside the loop, even with `autoWait` on?
4. Which locator kinds work on a desktop session?
5. A bot meets a row the application refuses. What are the two reasonable outcomes?

### Answers

1. Its purpose: it does a job (here, data entry); its assertions confirm the job was done rather than probe for defects.
2. `$customer`, for example `type "$customer" label@Customer`.
3. `autoWait` waits for the element to be ready, not for the application to finish saving; without the sync point the next row can be typed while the form is being reset.
4. `id@` (accessibility id), `name@`, `class@`, `xpath@`, and `tag@` on Windows.
5. Stop with a clear failure, or skip the row and report it; either is fine as long as the choice is deliberate and visible in the results.

## Next

[Module 5b: Image and OCR locators](image-and-ocr.md) automates screens with nothing in the DOM, and [module 5c](documents.md) adds Excel, PDF and email steps. Going further: [record and crawl](../how-to/record-and-crawl.md), [files, OCR and PDF](../how-to/files-ocr-pdf.md), [schedules and triggers](../how-to/schedules-and-triggers.md) to run a bot on a timer.

---
title: "Module 5c: Excel, PDF and email steps"
sidebar_label: "5c. Excel, PDF and email"
sidebar_position: 11
---

# Module 5c: Excel, PDF and email steps

**Track:** RPA · **Time:** 50 minutes (lesson 20, lab 30) · **Lab:** [`documents`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/documents)

## Objectives

After this module you can:

- read the text and the ruled tables of a PDF into script variables;
- write rows to an Excel workbook and read cells back;
- send an email with an attachment, and wait for a message that carries exactly that file;
- run mail steps against GATF's mail simulator, with the mailbox password kept out of the script.

It builds on [module 5](rpa-and-desktop.md): the same back-office bot, now fed by a document instead of a CSV file.

## Lesson

### Documents in a bot's day

Back-office work is full of documents: an invoice arrives as a PDF, its lines go into a system, a summary goes out as a spreadsheet, someone is told by email. The `pdf`, `excel` and `email` steps do these in a seleasy script, between the browser steps. Each puts its result in a variable (`into lines`) that later steps use: `$v{lines}` in a value, `from lines` for a step that takes rows.

### PDF: text and ruled tables

```sel title="bots/read-invoice.sel"
open chrome
pdf text "fixtures/invoice-42.pdf" into invoiceText
pdf tables "fixtures/invoice-42.pdf" index 0 into lines
```

- `pdf text` gives the document's text (`pages 1` or `pages 2-3` for some pages).
- `pdf tables` finds tables drawn with ruling lines. Each table is a list of rows keyed by its header row, so the invoice below becomes `[{Item=Notebook, Qty=2, Amount=9.00}, {Item=Pen, ...}, {Item=Backpack, Qty=1, Amount=39.00}]`. `index 0` keeps the first table only. The step also writes `<file>.txt` and `<file>.json` beside the PDF: open the `.txt` to see what the extractor read.
- `pdf fields` reads the fields of a PDF form.

```text
Invoice 42
Customer: Acme Ltd
| Item     | Qty | Amount |
| Notebook | 2   | 9.00   |
| Pen      | 10  | 12.50  |
| Backpack | 1   | 39.00  |
Total due: 60.50
```

### Excel: write rows, read cells

```sel title="bots/file-invoice.sel"
open chrome
pdf tables "fixtures/invoice-42.pdf" index 0 into lines
excel write "out/invoice-42.xlsx" sheet Lines table A1 from lines
excel read "out/invoice-42.xlsx" sheet Lines cell C4 into backpack
```

`table A1 from lines` writes a header row and one row per entry; the workbook and the sheet are created when missing. A value that looks like a number is written as a number, so `39.00` reads back as `39`. Reads give the text Excel shows: `cell`, a `range` (`A1:C4`) as rows of values, or a `table` as rows keyed by the header.

Every path is relative to the project folder (the folder of the config) and must stay inside it: a path that leads outside, through `..` or a link, fails the step.

### Email: send, then wait for it

```sel title="bots/mail-invoice.sel"
open chrome
email send to "ap@example.test" from "bot@example.test" subject "Invoice 42 keyed" body "The invoice lines are attached." attach "out/invoice-42.xlsx" server "smtp://127.0.0.1:3025"
email receive server "imap://127.0.0.1:3143" user "ap@example.test" password "${secret:TRAINING_MAIL_PASSWORD}" subject "Invoice 42 keyed" attachfile "out/invoice-42.xlsx" within 15000 into mail
```

- `email receive` waits up to `within` ms for a message that matches every filter (`from`, `to`, `subject`, `body`, `attachment` are regular expressions; `attachfile` compares the attachment's bytes with a project file), and fails listing the subjects it saw. `$v{mail.subject}` and `$v{mail.attachments}` hold what arrived.
- A mail `password` must be a [secret reference](../how-to/secrets.md): a literal password in a script is refused when it is compiled.

For tests, GATF's **mail simulator** runs an SMTP and an IMAP server for the length of the run, with one mailbox:

```json title="gatf-config.json"
{
  "testCaseDir": "bots",
  "outFilesDir": "out",
  "isSeleniumExecutor": true,
  "seleniumScripts": ["invoice-42.sel"],
  "seleniumDriverConfigs": [{ "name": "chrome", "arguments": "--headless=new" }],
  "mailSimulator": {
    "enabled": true,
    "login": "ap@example.test",
    "password": "ap-training-mailbox",
    "smtpPort": 3025,
    "imapPort": 3143
  }
}
```

The simulator's password is a throwaway value for a mailbox that exists only during the run; the script still reads it from `TRAINING_MAIL_PASSWORD`, as it would for a real mail server. The document steps don't drive the browser themselves; a seleasy script always opens one, and here the browser keys the invoice into the back office.

## Lab

Folder: `sample-project/training/documents`. Start the [training shop](index.md#start-the-training-shop) and set the mailbox password for your shell: `export TRAINING_MAIL_PASSWORD=ap-training-mailbox` (PowerShell: `$env:TRAINING_MAIL_PASSWORD = "ap-training-mailbox"`).

1. From `start/`, run `gatf test`: the script opens the back office and fails, because no invoice was keyed.
2. Read the invoice's first table into `lines` with `pdf tables`. Run, then open `fixtures/invoice-42.pdf.txt`.
3. Write `lines` to sheet `Lines` of `out/invoice-42.xlsx` from `A1`, and read cell `C4` (the Backpack amount) into `backpack`. Open the workbook if you have a spreadsheet program.
4. Key the invoice into the back office: customer `Acme Ltd`, amount `$v{backpack}`, **Save invoice**; check that `1 invoice` and the amount `39.00` are listed (`?? text@=39.00 visible = true`).
5. Send the workbook to `ap@example.test` through the simulator, then wait for a message with that subject whose attachment is exactly `out/invoice-42.xlsx`. Run `gatf test`: the script passes.
6. Change `attachfile` to `fixtures/invoice-42.pdf` and read the failure; put it back.
7. Check your work: `java tools/training/TrainingLabs.java verify documents`.

The solution is in `solution/`.

## Self-check

1. `pdf tables` returns nothing for a PDF whose table has no lines between cells. Why, and what can you use instead?
2. You wrote `75.50` to a cell. What does `excel read` give back, and why?
3. Why does `email receive` take `within`?
4. Why is `password "secret123"` refused in a script, even for a local test mailbox?
5. What does `attachfile` prove that `attachment "\.xlsx$"` doesn't?

### Answers

1. The extractor finds tables by their ruling lines; read the page with `pdf text` and pick the values from the text.
2. `75.5`: values that look like numbers are written as numbers, and a read gives the text Excel shows.
3. Mail is delivered asynchronously; the step polls until a matching message arrives or the time is up.
4. Scripts are shared and committed; a secret reference keeps the value in the environment (or a file or Vault) and GATF masks it in every output.
5. That the attachment has exactly the bytes of that file, not just a matching name.

## Next

[Module 6: CI integration](ci-integration.md). Going further: [Excel, PDF and email steps](../how-to/document-steps.md), [mail and HTTP simulators](../how-to/mail-and-http-simulators.md), [files, OCR and PDF](../how-to/files-ocr-pdf.md).

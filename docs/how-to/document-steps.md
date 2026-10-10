---
title: Excel, PDF and email steps
sidebar_position: 50
---

# Read PDFs, write Excel and check emails in a script

The `pdf`, `excel` and `email` steps work with documents and mail directly in a seleasy script. Each step puts its result in a variable for later steps. This example reads the line items of an invoice PDF, writes them to an Excel summary, mails the summary, and then checks that a message with that exact attachment arrived. The mail server here is GATF's mail simulator (see [Mail and HTTP simulators](mail-and-http-simulators.md)) with `"login": "ap@example.test"`, `"smtpPort": 3025` and `"imapPort": 3143`.

```sel title="invoice-summary.sel"
open chrome
pdf tables "fixtures/invoice-42.pdf" index 0 into lines
excel write "out/summary.xlsx" sheet Summary table A1 from lines
excel write "out/summary.xlsx" sheet Summary cell F1 value "checked"
excel read "out/summary.xlsx" sheet Summary cell C2 into firstAmount
email send to "ap@example.test" from "bot@example.test" subject "Invoice 42 summary" body "See attached." attach "out/summary.xlsx" server "smtp://localhost:3025"
email receive server "imap://localhost:3143" user "ap@example.test" password "${secret:MAIL_PASSWORD}" subject "Invoice 42" attachfile "out/summary.xlsx" within 10000 into mail
```

Set `MAIL_PASSWORD` in the environment (or use `${secret:file:…}` or `${secret:vault:…}`; see [Use secrets from env, files or Vault](secrets.md)). A literal password in a script is refused when the script is compiled.

- **Files stay in the project.** Every path is relative to the project folder (the test-cases base path). A path that leads outside it, including through `..` or a symbolic link, fails the step.
- **PDF tables** come from the same extractor as `printpdf … text`, so they must have ruling lines. Like `printpdf … text`, the step also writes `<file>.txt` and `<file>.json` next to the PDF (replacing them). Each row is keyed by the table's header row; `index 0` picks the first table, and without `index` the variable holds every table. `pdf text` and `pdf fields` read the text and the form fields.
- **Excel** reads give the text Excel shows (formulas evaluated). `table` reads rows keyed by the header row; `cell` and `range` read one value or a grid. Writes create the workbook and sheet when needed; values that look like plain numbers become numbers (so `75.50` reads back as `75.5`), and nothing is ever written as a formula.
- **`email receive`** waits up to `within` ms (default 30000) for a message that matches every filter (`from`, `to`, `subject`, `body` and `attachment` are regular expressions, ignoring case; `attachfile` compares the bytes), and fails with the subjects it saw. The variable holds the sender, recipients, subject, body and the attachments' names, sizes and SHA-256 hashes; add `saveto "inbox"` to save the attachments in the project. Use `$v{mail.subject}` in later steps.
- **The simulator's own `mail` step** removes every message it reads, so don't use `mail` and `email receive` on the same mailbox in one script.

The full syntax is in the [seleasy reference](../seleasy/REFERENCE.md#documents-excel-pdf--email).

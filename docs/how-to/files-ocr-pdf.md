---
title: OCR, QR codes, PDF and files
sidebar_position: 17
---

# OCR, QR codes, PDF and files

```sel title="documents.sel"
open chrome
goto https://shop.example.com/invoice/42
ocr id@captcha captchaText
qrcode css@img.ticket ticketCode
printpdf '/tmp/invoice-42.pdf' text
readfile "/tmp/invoice-42.pdf.txt"
{
	exec @print(@line)
}
```

| Statement | Does |
|---|---|
| `ocr <element> <var> [image-file]` (also `readimgtext`) | Reads the text of an element's image with Tesseract into a variable, for example a captcha; the element can also be a screen region found by [`image@` / `ocr@`](image-and-ocr-locators.md) |
| `qrcode <element> <var>`, `barcode …`, `readqrbar …` | Decodes a QR or bar code shown in the page (ZXing) |
| `printpdf <file> [text]` | Prints the page to PDF (CDP on Chromium, BiDi on Firefox, or W3C print, locally or on a Grid); with `text`, also writes the text and tables to `<file>.txt`. If the page shows a PDF, it saves that document |
| `wopensave on` … `wopensave off <file> [text]` | Saves documents the page opens with `window.open` |
| `readfile <file> [binary]` | Loops over a file's lines (`@line`, `@index`); write it without `#` in 5.0.0 |

Embedded Java code can read PDF tables with `pdfTable(path)`. To read a PDF's text, tables or form fields into variables, or to read and write Excel files and check emails, use the `pdf`, `excel` and `email` steps: see [Excel, PDF and email steps](document-steps.md). Element and full-page screenshots are in [Screenshots, OCR, QR/barcode & PDF](../seleasy/REFERENCE.md#screenshots-ocr-qrbarcode--pdf).

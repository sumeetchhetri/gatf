---
title: "Module 5b: Image and OCR locators"
sidebar_label: "5b. Image and OCR"
sidebar_position: 10
---

# Module 5b: Image and OCR locators

**Track:** RPA · **Time:** 45 minutes (lesson 20, lab 25) · **Lab:** [`image-ocr`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/image-ocr)

## Objectives

After this module you can:

- automate a screen with nothing to locate in the DOM, such as a canvas, by what it looks like;
- make and keep picture templates for `image@`, and tune how strict a match is;
- find and read painted text with `ocr@` and `readimgtext`;
- read a miss and fix it, rather than lowering the bar until anything matches.

It builds on [module 5](rpa-and-desktop.md); the same locators work on desktop apps.

## Lesson

### When the DOM has nothing to offer

Semantic locators (`role@`, `label@`, `text@`) are the first choice, because they survive restyling. Some screens have nothing for them to find: a payment terminal drawn on a `<canvas>`, a chart, a remote-desktop or video stream, a native app. For these GATF searches a **screenshot**:

- `image@'pay.png'` finds a picture: a small crop of the button or icon;
- `ocr@'Pay now'` finds text that Tesseract reads on the screen.

Both resolve to a **screen region**. `click`, `type`, `hover`, `doubleclick` and the other element steps act at its centre; `imgsave`, `readimgtext` and `ocr` read its pixels. Everything else in the script stays the same, including the DOM checks around it:

```sel title="bots/kiosk.sel"
open chrome
goto http://127.0.0.1:8090/kiosk/
?? id@kiosk-status text ="Waiting"
click image@'cancel.png'
?? id@kiosk-status text ="Cancelled"
click image@'pay.png'[threshold=0.95]
?? id@kiosk-status text ="Paid 12.50"
```

### Templates

A template is a PNG (or JPEG, GIF, BMP) of the target, cropped tightly: every pixel of margin is background that must match too. GATF looks for it next to the script first, then in the test resources. Keep templates in the repository with the scripts that use them, and make them from the real screen: a screenshot crop, or `imgsave`, which saves an `<img>` element or a found region:

```sel title="bots/icons.sel"
open chrome
goto http://127.0.0.1:8090/kiosk/legend
imgsave id@icon-pay 'bots/pay.png'
imgsave id@icon-cancel 'bots/cancel.png'
```

A relative `imgsave` path is relative to the folder you run from, here the lab folder, so `bots/pay.png` lands next to the script that uses it.

### How strict a match is

`[threshold=0.9]` (the default) is how alike the screen must be to the template, from 0.05 to 1. `[scales=1,2]` lists the template sizes to try; by default GATF tries several, including the page's device-pixel ratio, so a template cut on a normal screen still matches on a HiDPI one. A screen locator is always **strict**: if the template matches in two places the step fails at once and lists both, so it never clicks the wrong one of two look-alikes.

When nothing matches, the step waits and retries like any find, then says why:

```text
image@pay.png: best match 0.71 at (298,178 64x64), below the threshold 0.95
```

Read the score before you change anything. Just below the threshold: the screen changed slightly (a hover colour, scaling), so re-cut the template or lower the threshold a little. Far below: you are on the wrong screen, or the template is stale.

### OCR: text that is painted

`ocr@` matches the words on one line: `ocr@'Pay now'` contains the text (ignoring case), `ocr@'=Pay now'` is exact, and `ocr@'/total\s+[0-9.]+/i'` is a regex. `readimgtext` stores what it read in a variable:

```sel title="bots/kiosk-ocr.sel"
open chrome
goto http://127.0.0.1:8090/kiosk/
readimgtext ocr@'/total\s+[0-9.]+/i' totalLine
click ocr@'Pay now'
?? id@kiosk-status text ="Paid 12.50"
```

OCR needs Tesseract and its language data on the machine (`eng.traineddata`): `ocr@` locators find it in the usual install folders (`/usr/share/tesseract-ocr/5/tessdata` and similar), but `readimgtext` only finds it through the `tesseract.training.data.path` extra property or `TESSDATA_PREFIX`, so set one of them (the lab runner sets `TESSDATA_PREFIX` for you when it finds the data in a usual folder). `[conf=70]` raises the lowest confidence a matched word may have, and `[lang=deu]` picks another language. OCR is slower than `image@`: prefer a picture when the target looks the same every time, and text when its wording matters or its look changes.

## Lab

Folder: `sample-project/training/image-ocr`. Start the [training shop](index.md#start-the-training-shop) and open `http://127.0.0.1:8090/kiosk/` in your browser: a kiosk whose total, buttons and labels are all painted on one canvas. Click around; the line under the canvas is the only DOM text. `http://127.0.0.1:8090/kiosk/legend` shows the icons as images.

1. From `start/`, run `gatf test`: the script opens both pages and fails on its last check, because nothing clicks **Pay**.
2. Save the Pay and Cancel icons from the legend with `imgsave id@icon-pay 'bots/pay.png'` and the same for `cancel`. Run once and look at the two files.
3. Click the Cancel button with `image@'cancel.png'` and check that the status says `Cancelled`.
4. Click the Pay button with `image@'pay.png'[threshold=0.95]`. Run `gatf test`: the script passes.
5. Break it on purpose: use `image@'cancel.png'` where Pay is expected, then try a template you crop with a wide white margin. Read each failure's score.
6. If Tesseract is installed: create `gatf-config-ocr.json` (a copy of the config whose `seleniumScripts` is `["kiosk-ocr.sel"]`) and `bots/kiosk-ocr.sel` as above, and run `gatf test gatf-config-ocr.json`.
7. Check your work: `java tools/training/TrainingLabs.java verify image-ocr` (add `--ocr` to also check step 6).

The solution is in `solution/`. CI runs the picture part with Chrome on every change; the OCR part runs where Tesseract is installed (`check --ocr`).

## Self-check

1. Why is `role@button[name='Pay']` still the first choice when the page offers it?
2. A template matches in two places. What does GATF do, and how do you fix it?
3. A miss reports `best match 0.88, below the threshold 0.9`. What are your options?
4. Where does GATF look for `image@'pay.png'`?
5. When would you pick `ocr@` over `image@`?

### Answers

1. It finds the element by meaning, so it survives restyling, scaling and theme changes, and it is fast; a picture breaks when the look changes.
2. It fails the step at once and lists both regions; crop the template tighter (or to a part that is unique) or raise the threshold.
3. Re-cut the template from the current screen, or lower the threshold slightly (for example `[threshold=0.85]`); a much lower score means the wrong screen or a stale template.
4. Next to the script first, then in the test resources.
5. When the wording matters or the look varies (colours, themes), and Tesseract is available; `image@` is faster and needs nothing installed.

## Next

[Module 5c: Excel, PDF and email steps](documents.md). Going further: [image and OCR locators](../how-to/image-and-ocr-locators.md), [desktop apps](../how-to/desktop-apps.md), [files, OCR and PDF](../how-to/files-ocr-pdf.md).

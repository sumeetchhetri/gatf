---
title: Image and OCR locators
sidebar_position: 49
---

# Image and OCR locators

Some screens have nothing to locate in the DOM: a button drawn on a `<canvas>`, a remote-desktop or video stream, a chart, or a native desktop app (see [Desktop apps](desktop-apps.md)). For these, GATF finds the target on a screenshot instead:

- `image@"pay.png"` finds a picture: a crop of the button, icon or logo you saved from an earlier screenshot.
- `ocr@"Pay now"` finds text read from the screen with Tesseract.

Both resolve to a **screen region**. `click`, `type`, `clear`, `hover`, `doubleclick` and the other element steps act at the region's centre, and `imgsave` / `readimgtext` / `ocr` read the region's pixels.

```sel title="canvas-checkout.sel"
open chrome
goto https://shop.example.com/checkout
click image@'pay-button.png'
?? id@'status' text ='Paid'
click ocr@'Download receipt'
type 'alice' ocr@'Your name'
hover image@'help-icon.png'[threshold=0.85]
readimgtext ocr@'/order\s+no\.?\s*\d+/i' orderLine
imgsave image@'logo.png' 'out/logo-on-screen.png'
```

## image@

| Option | Default | Meaning |
|---|---|---|
| `[threshold=0.9]` | 0.9 | How alike the screen must be to the template (normalised cross-correlation, 0.05 to 1). Lower it a little when a match fails just below the threshold. |
| `[scales=1,1.5,2]` | 0.5, 0.75, 1, 1.25, 1.5, 2, plus the screen's device-pixel ratio and its inverse | The template sizes to try. |
| `[dpr=2]` | measured | Screenshot pixels per click pixel; see below. |

The template file is found next to the script first, then in the test resources (as `route` files are). Crop it tightly around the target, with a few pixels of margin at most: the larger the margin, the more of the background has to match too. A template of one flat colour is refused. PNG, JPEG, GIF and BMP work; transparent pixels count as white.

## ocr@

| Form | Matches |
|---|---|
| `ocr@'Pay now'` | the words on one line that contain the text, ignoring case |
| `ocr@'=Pay now'` | exactly that text (case-sensitive) |
| `ocr@'/pay\s+now/i'` | a regex over the words of one line (flags `i`, `m`, `s`) |

Options go right after the locator, with no space. Text that itself ends in a `[key=value]` group is read as options: write it as a regex (`ocr@'/Price \[x=5\]/'`).

Options: `[conf=60]` is the lowest Tesseract confidence (0 to 100) every matched word must have, `[lang=eng]` the Tesseract language (`eng+deu` for two), `[dpr=2]` as for `image@`. Tesseract's language data comes from the `tesseract.training.data.path` extra property (or the `TESSDATA_PREFIX` environment variable); the same engine reads the text for the `ocr` and `readimgtext` commands. A language with no `.traineddata` file is an error that names the folders searched.

Tesseract reads the screen with its automatic layout first and, only when the text is not found, a second time as one block (which picks up text on buttons and in fields that the layout pass drops). On a busy full-HD screen one search can take several seconds; while a step waits, an unchanged screen is not read again.

## Strict, and clear when it misses

A screen locator is always strict: if the template or the text is found in two places, the step fails at once and lists both regions with their scores. Crop the template tighter, raise `[threshold=]`, or use more of the text, `=exact` or a regex.

When nothing matches, the step waits and retries like any other find, then fails with the reason, for example `image@pay-button.png: best match 0.71 at (298,178 204x68), below the threshold 0.9`, or `ocr@Checkout: text not on screen; read: Pay now | Cancel`. A missing template or a broken option fails at once, without waiting. Options are checked when the script is compiled, unless they hold a `${variable}`.

## Good to know

- `type` clicks the region's centre, then types: in a field that already holds text, the new text goes where the click put the caret. `clear` first if it should replace the text.
- Hover and double-click use an invisible, click-through marker element placed over the region; it stays in the page until the next screen search.
- A region's location is in viewport coordinates (what was on screen), not document coordinates.

## Device-pixel ratio, web and desktop

- **Web:** GATF screenshots the viewport and divides by the page's device-pixel ratio, so a template cut on a normal screen still clicks the right spot (inside frames too) on a HiDPI (Retina, `--force-device-scale-factor=2`) screen, and the other way round. `imgsave` saves the region at the screen's own resolution.
- **Desktop apps:** the session's screenshot is used, at ratio 1. On a Retina Mac, whose screenshots have two pixels per point, add `[dpr=2]`. On a desktop session, `click`, `type` and `clear` work at a region; `hover`, double-click and drag need a web page.

Exporting a script (`gatf export`) reports `image@` / `ocr@` steps as unsupported: they have no Playwright or Selenium equivalent.

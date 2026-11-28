---
title: Waits, auto-wait and assertions
sidebar_position: 64
---

# Waits, auto-wait and assertions

Most flaky UI tests fail for one of two reasons: a step acts on an element before it is ready, or a check reads the page before it has settled. GATF handles both for you once two settings are on: **auto-wait** makes every action wait until its element can take it, and **web-first assertions** retry a check until it passes. This page explains both, the explicit waits underneath them, soft assertions, and how to opt out for a single line.

## Switch them on

Both are off by default, so existing suites behave as before. Turn them on in the executor config:

```json title="gatf-config.json"
{
  "isSeleniumExecutor": true,
  "seleniumScripts": ["checkout.sel"],
  "autoWait": true,
  "actionTimeout": 5000,
  "webFirstAssertions": true,
  "assertTimeout": 5000
}
```

| Setting | Default | What it does |
|---|---|---|
| `autoWait` | off | Element actions wait until the element is actionable before acting |
| `actionTimeout` | 5000 ms | How long one action may wait. 0 or less also means 5000 |
| `webFirstAssertions` | off | A `??` check on a found element is retried until it passes |
| `assertTimeout` | 5000 ms | How long one check is retried. 0 or less also means 5000 |

The settings are in the web console under **Config › Executor › UI**, and in the [configuration reference](../reference/configuration.md).

## Auto-wait: what "actionable" means

With `autoWait` on, these steps wait before they act: `click`, `type`, `select`, `hover`, `clear`, `submit`, `upload`, double-click, and `actions … draganddrop`, `moveto` and `clickandhold`. GATF checks the element in this order and retries the whole check until it passes or `actionTimeout` runs out:

| Check | Fails as | Which steps |
|---|---|---|
| Attached to the page | `not attached to the DOM` | all (a detached element is searched for again) |
| Visible (has a size, not `display:none` / `visibility:hidden`) | `not visible` | all but `upload` and `submit` |
| Enabled: a form control that is not `:disabled` (a disabled `fieldset` counts), and no `aria-disabled="true"` | `disabled` | all but `hover` and drag |
| Editable: not `readonly` | `not editable` | `type` into a text field or textarea; `clear` (which also needs a text field, textarea, `select` or contenteditable element) |
| Stable: the same box in two animation frames | `not stable (moving or animating)` | click, double-click, hover, drag |
| Receives the pointer at its centre (its `<label>` counts) | `covered by <div.modal>`, `outside of the viewport` | click, double-click, hover, drag |

An element clipped by a scrolling container, or below the fold, is scrolled to the centre of the view first. `<option>` elements skip the visibility and hit checks, because browsers don't report a box for them. Elements inside open shadow roots are checked as well.

When the time runs out, the step fails and says why:

```text
Element css@#pay not actionable for click after 5000 ms: covered by <div.cookie-banner>
```

So an explicit wait before an action is no longer needed:

```sel title="before.sel"
open chrome
goto https://shop.example.com
??10 id@add-to-cart
click id@add-to-cart
```

```sel title="with-auto-wait.sel"
open chrome
goto https://shop.example.com
click id@add-to-cart
```

### Opt out on one line

Some steps must not wait. For example, a click that is meant to hit an overlay, or a timing test. Add `!` to the verb, or put `nowait` in front of the line. Either applies to that line only.

```sel title="no-wait.sel"
open chrome
goto https://shop.example.com
click! css@#fast-btn
type! 'abc' id@q
nowait click id@spinner-overlay
nowait actions draganddrop id@card-1 id@lane-2
```

## Explicit waits

These work with or without auto-wait:

| Statement | Waits until | Time limit |
|---|---|---|
| `?? <find>` | the element is found | the global `timeout` |
| `??10 <find>` | the element is found | 10 seconds |
| `??10 <find> <action>` | it is found, then acts on it | 10 seconds for the search |
| `??- <find>` (`wait for`) | it is found, like `??` | the global `timeout` |
| `??+ <find>` (`wait till visible`) | it is **no longer** found, e.g. a spinner has gone | the global `timeout` |
| `sleep 500` / `sleep ${delay}` | the time has passed | n/a |

`??+` and `??-` look only for the element in the page, not whether it is visible, whatever the word form says. To wait for visibility, check the property: `?? id@banner visible =true`.

A search that has not found its element yet (or, for `??+`, still finds it) looks again after 100 ms and then every 200 ms, so the step goes on within about 0.2 s of the page getting there. The time limit is unchanged. The third number of `timeout` (the sleep granularity, 1000 ms by default) is still the unit of the limit, and a granularity under 200 ms also shortens the interval.

```sel title="explicit-waits.sel"
open chrome
goto https://shop.example.com/search?q=lamp
??+ css@.spinner
??10 css@.result-card
?? css@.result-card visible =true
```

## Assertions

An assertion is a find expression followed by a property and an expected value:

```sel title="assertions.sel"
open chrome
goto https://shop.example.com
?? css@h1 text ="Welcome"
?? id@cart-count text !="0"
?? role@button[name='Checkout'] enabled =true
?? id@country attr@value =['IN', 'US', 'GB']
?? css@.price cssvalue@color ="rgb(0, 128, 0)"
?? title ="Shop"
?? currentUrl ="https://shop.example.com/"
```

`=['a', 'b', 'c']` passes when the value is any one of the list. The properties are `text`, `tagname`, `attr@<name>`, `cssvalue@<name>`, `selected`, `enabled`, `visible`, `title`, `currentUrl` and a few more; the full list is in the [language reference](../seleasy/REFERENCE.md#finding-elements-values--waiting).

### Web-first assertions

Without `webFirstAssertions`, the check runs once, the moment the element is found. If the page updates a few milliseconds later, the check has already failed. With it on, a check whose element is found but whose value is wrong is retried every 200 ms until it passes or `assertTimeout` runs out.

The two limits are separate:
- `??10` bounds the **search** for the element: up to 10 seconds.
- `assertTimeout` bounds the **retries** of the check once the element is there.

```sel title="cart-total.sel"
open chrome
goto https://shop.example.com/cart
click role@button[name='Apply coupon']
?? id@total text ="₹1,800"
```

Here the total is re-read until the coupon has been applied, instead of failing on the old value.

### Soft assertions

`??~` checks like `??`, but a failure is recorded and the script goes on. At the end of the script (or of the subtest the failure happened in), the script fails and lists every soft failure, each with its file and line. Use soft assertions to check several independent things on one page and see all the differences in one run.

```sel title="profile-page.sel"
open chrome
goto https://shop.example.com/profile
??~ css@.name text ="Alice"
??~ css@.email text ="alice@example.com"
??~5 css@.plan text ="Gold"
click role@link[name='Orders']
```

If two of them fail:

```text
2 soft assertion(s) failed: profile-page.sel:3: <the first check's failure message>
  profile-page.sel:5: <the second check's failure message>
```

Each line is `file:line:` followed by the first line of that check's own failure message.

The console and reports show the count of soft failures for the test. A hard failure after soft ones still reports all of them.

### Assertions inside an if

An `if` condition only chooses the branch. Inside the block, a check behaves as it does anywhere else: a `??` that fails, or any other assertion error, fails the script, and the rest of the block does not run. A `??~` soft assertion still records its failure and goes on.

```sel title="delete-order.sel"
open chrome
goto https://shop.example.com
if id@delete-order
{
	click id@delete-order
	confirm ok 'Delete this order?'
	??~ id@undo-toast
	?? css@'.orders-count' text ="0"
}
else
{
	exec @print("nothing to delete")
}
```

If the confirm dialog's text is not "Delete this order?", the script fails at that line: the order count is not checked and the `else` does not run. Before 6.0, an assertion error in the block (a `confirm` or `alert` text check, a database assertion, a `#j` assertion) ended the block silently and the script passed; a failing `??` already failed the script.

### `pass` and `warn` checkpoints

`pass "message"` records a passed checkpoint. `warn "message"` records a warning and lets the subtest go on. A subtest that passes with a warning is **warned**, not failed: see [Warned tests in CI](reports.md#warned-tests-in-ci).

## Choosing the right tool

| You want to … | Use |
|---|---|
| act on an element that appears after a request | nothing: auto-wait |
| check text that updates after an action | a web-first `??` check |
| wait for a spinner or overlay to go | `??+ css@.spinner` |
| check many fields and see every difference | `??~` soft assertions |
| record a known issue without failing the suite | `warn "…"` |
| act on purpose before the page is ready | `click!` or `nowait` |

## Troubleshooting

- **`covered by <div …>`**: something sits on top of the element: a cookie banner, a modal, a sticky header. Close it first, or scroll the page so the element is not under a sticky bar.
- **`not stable (moving or animating)`**: the element is still animating. Raise `actionTimeout`, or disable animations in the app under test.
- **A check passes locally but fails in CI**: turn on `webFirstAssertions`; CI machines are slower, so a check that runs once can read the page before it has updated.
- **A step is slow even though the element is ready**: the step may be waiting on the wrong element. Check the locator (see [Locators](locators.md)).

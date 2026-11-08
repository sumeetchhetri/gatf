---
title: "Module 2: UI tests with seleasy"
sidebar_label: "2. UI with seleasy"
sidebar_position: 3
---

# Module 2: UI tests with seleasy

**Track:** UI · **Time:** 60 minutes (lesson 30, lab 30) · **Lab:** [`ui-seleasy`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/ui-seleasy) · **Needs:** Chrome

## Objectives

After this module you can:

- write a seleasy script that drives a page the way a user does;
- find elements by role, label, test id and text instead of by CSS structure;
- rely on auto-wait and web-first assertions instead of sleeps;
- split a script into subtests and read a failure from its trace.

## Lesson

### A script is a user's journey

seleasy is GATF's UI language. A `.sel` file is compiled into a Selenium test and run in a real browser:

```sel title="ui/hello.sel"
// Open the training shop and check its heading @smoke
open chrome
goto http://127.0.0.1:8090/shop/
?? role@heading[name='Training shop'] visible = true
```

`open chrome` starts a browser session, `goto` navigates, and `??` waits for an element and asserts on it. The `@smoke` tag in the first comment lines selects the script with `gatf test --tag smoke`, as for API cases. The [seleasy concepts](../guide/concepts/seleasy.md) page has the shape of the language and the [language reference](../seleasy/REFERENCE.md) every statement.

### Find elements the way users do

A locator is `kind@value`. Prefer the semantic kinds: they survive a redesign that keeps the page usable.

| Locator | Finds |
|---|---|
| `role@button[name='Sign in']` | a button whose accessible name is "Sign in" (any ARIA role: `link`, `heading`, `alert`, `status`, …) |
| `label@Password` | the field whose label is "Password" |
| `testid@cart-count` | the element with `data-testid="cart-count"` |
| `text@=Initech` | the element whose text is exactly "Initech" (`text@Init` means "contains") |

`css@`, `xpath@` and `id@` are there for pages without accessible names. With `strictLocators` in the config, a semantic locator that matches more than one element fails and lists the candidates, so a test never clicks the wrong one of two "Save" buttons.

### Act and assert without sleeps

```sel title="ui/sign-in.sel"
open chrome
goto http://127.0.0.1:8090/shop/
type "trainee" label@Username
type "gatf-training" label@Password
click role@button[name='Sign in']
?? testid@username text ="trainee"
?? role@button[name='Backpack is sold out'] enabled = false
```

- With `autoWait`, `click`, `type` and the other actions wait until the element is visible, enabled, stable and not covered. No `sleep` is needed after the page changes.
- `?? locator property = value` asserts on `text`, `visible`, `enabled`, `selected`, `attr@name` and more. With `webFirstAssertions`, a false assertion is retried for up to 5 seconds before it fails, so it holds once the page has caught up.
- `??10` waits at most 10 seconds for the element instead of the global timeout.

### Subtests and traces

A `subtest` is a named block reported on its own, so a failure says which part of the journey broke. Defining it does not run it: it runs where you `@call` it, in the order of the calls. A subtest that is never called never runs:

```sel title="ui/subtests.sel"
open chrome
goto http://127.0.0.1:8090/shop/

subtest "wrong password is refused"
{
	type "trainee" label@Username
	type "wrong" label@Password
	click role@button[name='Sign in']
	?? role@alert text ="Invalid username or password"
}

@call "wrong password is refused"
```

With `enableTrace` the run writes a `*-trace.zip` in its out folder: screenshots, DOM, network and console for every action. Drop it on the console's **Trace Viewer** (Reports view) to replay the run step by step ([traces](../guide/concepts/traces.md)).

### The UI config

```json title="gatf-config.json"
{
  "testCaseDir": "ui",
  "outFilesDir": "out",
  "isSeleniumExecutor": true,
  "seleniumScripts": ["shop.sel"],
  "autoWait": true,
  "webFirstAssertions": true,
  "strictLocators": true,
  "enableTrace": true,
  "seleniumDriverConfigs": [
    { "name": "chrome", "arguments": "--headless=new" }
  ]
}
```

`isSeleniumExecutor` makes it a UI suite and `seleniumScripts` lists the scripts. Remove `seleniumDriverConfigs` to watch the browser while you work.

## Lab

Folder: `sample-project/training/ui-seleasy`. Start the [training shop](index.md#start-the-training-shop), then open `http://127.0.0.1:8090/shop/` in your own browser and try it by hand: sign in as `trainee` / `gatf-training`, add things to the cart, check out.

1. From `start/`, run `gatf test`. The script fails at its last line: nothing has been bought.
2. Complete the three subtests in `ui/shop.sel` as the `TODO` comments say (the `@call` lines at the end already run them, in order):
   - **wrong password is refused**: assert the alert's text;
   - **sign in**: clear the password, type the right one, sign in, and assert that the welcome line shows `trainee`;
   - **buy two things**: add the Notebook and the Pen, assert `Cart: 2`, assert that the Backpack's button is disabled, check out, and assert the order status.
3. Use only `role@`, `label@`, `testid@` and `text@` locators. The config has `strictLocators` on: if a locator is ambiguous, the failure lists the candidates.
4. Run `gatf test` until it passes (the summary counts the script and each of its three subtests: 4 passed), then break one assertion on purpose (`Cart: 3`) and open the trace of the failed run in the Trace Viewer: find the step, its screenshot and the page's DOM at that moment.
5. Check your work: `java tools/training/TrainingLabs.java verify ui-seleasy`.

The solution is in `solution/ui/shop.sel`.

If Chrome does not start, the script fails with `Browser did not start: <cause>`; the full reason is in `logs/gatf.log` ([troubleshooting](../guide/troubleshooting.md#a-ui-script-fails-with-browser-did-not-start)).

## Self-check

1. Why is `role@button[name='Sign in']` better than `css@"form > button:nth-child(5)"`?
2. A click runs before the page has rendered its list. What makes the script wait, without a `sleep`?
3. What does `strictLocators` change?
4. An assertion's element is found but its text is not right yet. What happens with `webFirstAssertions` on?
5. Where do you look first when a UI test fails in CI?

### Answers

1. It names what the user sees (a button called "Sign in"), so it survives layout changes, and it fails if the button loses its accessible name.
2. `autoWait`: actions wait until the element is visible, enabled, stable and not covered (up to `actionTimeout`, 5 seconds by default).
3. A semantic locator that matches more than one element fails and lists the candidates, instead of acting on the first.
4. The assertion is retried until it holds or `assertTimeout` (5 seconds by default) runs out.
5. The failure line (statement and line number), then the run's `*-trace.zip` in the Trace Viewer.

## Next

[Module 5: RPA and desktop apps](rpa-and-desktop.md) uses the same language to automate work rather than test it. Going further: [organise UI suites](../how-to/organise-ui-suites.md), [network mocking](../how-to/network-mocking.md), [visual and accessibility checks](../how-to/visual-and-accessibility-checks.md).

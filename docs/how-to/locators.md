---
title: Locators that survive UI changes
sidebar_position: 65
---

# Locators that survive UI changes

A locator tells a step which element to act on. CSS and XPath locators break when the markup changes: a class is renamed, a `div` is wrapped. **Semantic locators** find elements the way a user does instead: by role and name, by label, by placeholder, or by a test id the team controls. This page covers every kind of locator, how values are matched, strict mode, and the tools that pick a locator for you.

## The locator kinds

A locator is written `kind@value`.

| Kind | Finds | Example |
|---|---|---|
| `role@` | an element by its ARIA role (explicit `role=` or implicit, e.g. a `<button>`) and accessible name | `role@button[name='Save']` |
| `label@` | a form field by its label text: `<label for>`, a wrapping `<label>`, `aria-label`, `aria-labelledby` | `label@Email` |
| `placeholder@` | an input by its placeholder | `placeholder@Search` |
| `testid@` | an element by its test-id attribute (`data-testid` by default) | `testid@save-btn` |
| `alt@` | an image by its alt text | `alt@Logo` |
| `title@` | an element by its `title` attribute | `title@Close` |
| `text@=…` / `text@/…/` | an element by its exact text, or by a regular expression | `text@=Order placed` |
| `id@`, `name@`, `class@`, `css@`, `xpath@`, `tag@`, `linkText@`, `partialLinkText@`, `jq@` | the classic Selenium strategies | `css@form .submit` |
| `image@`, `ocr@` | a region of the screen by a reference picture or by its visible text | see [Image and OCR locators](image-and-ocr-locators.md) |

Plain `text@Save` keeps its old meaning: any element whose text *contains* "Save", found by XPath. Only `text@=` and `text@/…/` are semantic.

```sel title="sign-in.sel"
open chrome
goto https://shop.example.com
click role@link[name='Sign in']
type 'alice@example.com' label@Email
type 'secret' label@Password
click role@button[name='Sign in']
?? role@heading[name='Your account'] visible =true
?? text@=Order placed visible =true
click testid@cart-icon
```

## How values match

The same rules apply to every semantic kind and to a role's `name`:

| Written | Matches | Case |
|---|---|---|
| `Save` | the whole value, with runs of whitespace collapsed | ignored |
| `~Save` | the value contains "Save" | ignored |
| `=Save` | exactly "Save" | exact |
| `/sav(e\|ed)/i` | a JavaScript regular expression, with its flags | as the flags say |

Quote a value that has spaces: `label@'Email address'`. `testid@` always matches exactly. An empty value or an invalid regular expression is reported when the script compiles, before any browser starts.

### Role attributes

`role@` takes extra filters in brackets, combined as you like:

| Filter | Matches |
|---|---|
| `[name=…]` | accessible name (matched as above) |
| `[level=2]` | heading level |
| `[checked]`, `[selected]`, `[pressed]`, `[expanded]`, `[disabled]` | that state is on |
| `[include-hidden]` | also hidden elements |

```sel title="settings.sel"
open chrome
goto https://shop.example.com/settings
?? role@heading[level=2][name='Notifications'] visible =true
click role@checkbox[name='Email me offers']
?? role@checkbox[name='Email me offers'][checked] visible =true
click role@tab[name='Privacy']
```

The accessible name is computed like a browser's, for the common cases: `aria-labelledby`, `aria-label`, a `<label>`, a `fieldset` legend, a table caption, a figure caption, `alt`, a button's value, the text content, `title`, then `placeholder`.

### Hidden elements and shadow DOM

Semantic locators skip hidden elements (`hidden`, `aria-hidden="true"` or `display:none` on it or an ancestor, and `visibility:hidden`), so a closed menu's items don't match. Add `[include-hidden]` to any value to include them: `text@=Saved[include-hidden]`. They also search inside open shadow roots, so web components need no special syntax.

## Fallback and combined XPath locators

When the same field is spelled two ways across builds or tenants, write both XPaths in one locator:

| Write | Finds |
|---|---|
| `xpath@"A \| B"` | every element either XPath matches (plain XPath union) |
| `xpath@"A or B"` | A's elements if A matches anything; otherwise B's (a fallback) |
| `xpath@"A and B"` | A's elements, when B also finds something on the page (in an `?` if: both are there) |

```sel title="vitals.sel"
open chrome
goto https://clinic.example.com/vitals
??- xpath@"(//div[@data-vitaltype='Spo2']//input)[2] or (//div[@data-vitaltype='SPO2']//input)[2]" type "98"
click xpath@"//button[@id='save'] or //button[text()='Save']"
?? xpath@"//tr[@class='row'] and //div[@id='vitals-loaded']" visible =true
? xpath@"//select[@id='tests']/option[.='CBC']" and xpath@"//select[@id='tests']/option[.='LFT']"
{
	click id@"order"
}
```

Two quoted `xpath@` locators joined by `or` / `and` are the same as one: `xpath@"A" and xpath@"B"` is `xpath@"A and B"`, in any step and in `?` / `?!` conditions, with either quote. Only `xpath@` locators join this way.

- `or` and `and` work in any case, `and` binds tighter than `or`, and parentheses group: `(A or B) and C`.
- Both sides must be absolute paths (`//…` or `(//…)`). A relative side (`.//input`) is reported when the script is compiled.
- An `or` / `and` inside a predicate (`//a[@x='1' or @y='2']`) is ordinary XPath and is left alone.
- Quote these locators. Unquoted, a locator with spaces still works when no side starts with `//` after a space (`xpath@(//a)[2] | (//b)[2]`, `xpath@//input[@type='text' and @name='q']`), but ` //` after a space starts a comment, so `xpath@//a or //b` unquoted is reported when the script is compiled.
- GATF rewrites the locator into plain XPath 1.0 (`A | (B)[not(A)]` for `or`, `(A)[(B)]` for `and`), so it works on every browser and transport. A locator with `${…}` is rewritten at run time, after substitution.
- Any other XPath that is not a set of elements (`count(//a)`, `1=1`) fails at once with one line: `Invalid XPath at line N: <locator>: the expression is not a node set`.

## Strict mode

By default, a locator that matches several elements acts on the first. That hides mistakes: `role@button[name='Delete']` on a list page may delete the wrong row. Turn on strict mode in the config:

```json title="gatf-config.json"
{
  "isSeleniumExecutor": true,
  "seleniumScripts": ["orders.sel"],
  "strictLocators": true
}
```

A semantic locator that matches more than one element now fails and lists the candidates:

```text
Strict locator role@button[name='Delete'] matched 3 elements
  1) <button.row-delete> "Delete"
  2) <button.row-delete> "Delete"
  3) <button.row-delete> "Delete"
```

Narrow it with a relative locator, a test id or a more specific name. Loops over elements (`#`, `##`) and transient data providers may match many elements on purpose, so strict mode leaves them alone. Strict mode applies to semantic locators only; `css@` and `xpath@` keep the first match.

## Relative locators

A relative locator finds an element by where it is on the page, relative to an anchor element:

```text
relative tag@<target tag> above|below|leftof|rightof|near <anchor locator>
```

The target is always a tag (`tag@input`, `tag@button`, `tag@span`); the anchor can be any locator, including a semantic one. The direction is case-insensitive (`rightof`, `RightOf`). It works with every action verb (`click`, `type`, `select`, `upload`, …), after `??`, with a property check and in an `if` condition; `#tv`, `hoverclick` and `ele-screenshot` take a one-word locator only.

```sel title="relative.sel"
open chrome
goto https://shop.example.com/checkout
type 'alice@example.com' relative tag@input rightof label@Email
click relative tag@button below role@heading[name='Payment']
??10 relative tag@input rightof label@'Card number'
?? relative tag@span near testid@total text ="₹1,800"
select text@IN relative tag@select rightof label@Country
```

Relative locators use Selenium's relative locators, so "near" means within 50 pixels and the directions compare the elements' boxes. `gatf export selenium-java` keeps them: `RelativeLocator.with(By.tagName("input")).toRightOf(…)` from the anchor's first match, so a missing anchor still means "not found yet" ([Export scripts](export-scripts.md)). Playwright has no equivalent, so the Playwright export keeps the line as a TODO; prefer a semantic locator when one identifies the element.

## Test ids

When the team adds test ids to the app, `testid@` is the most stable locator. If the app uses another attribute, set it once:

```json title="gatf-config.json"
{
  "isSeleniumExecutor": true,
  "seleniumScripts": ["orders.sel"],
  "testIdAttribute": "data-qa"
}
```

`testid@save` then matches `data-qa="save"`. The recorder, the crawler, the locator picker and the AI healer use the same attribute when they propose locators.

## Let GATF pick the locator

You rarely need to write locators by hand:

- **Recorder** (**Record** in the web console): every step gets the first locator that matches exactly one element, in this order: `testid@`, `role@…[name=…]`, `label@`, then id, name, CSS and XPath. See [Record and crawl](record-and-crawl.md).
- **Crawler**: ranks locators the same way for the suites it proposes.
- **⌖ Pick** in the editor: point at an element in a running recording window to get its locator.
- **⌖ Pick locator** in the Trace Viewer: with `traceDomSnapshots: full`, pick any element of a recorded DOM snapshot and get a strict locator for it, computed against that snapshot. See [Debug scripts](debug-scripts.md).
- **AI healer**: when a step fails because its locator no longer matches, the healer proposes a new one. See [AI healer and planner](ai-healer-and-planner.md).

A value that seleasy cannot carry safely (both kinds of quotes, a `]` in a name, a leading `~`, `=` or `/`, a `${` that would read as a variable, or text over 60 characters) is skipped, and the next kind in the order is used.

## Choosing a locator

1. A `testid@` if the app has one.
2. `role@…[name=…]` for buttons, links, headings, tabs, checkboxes: what a screen-reader user would use.
3. `label@` for form fields.
4. `text@=` for static text.
5. `css@` or `xpath@` only when nothing above identifies the element.

Turn on `strictLocators` in new suites, so an ambiguous locator fails at once instead of acting on the wrong element.

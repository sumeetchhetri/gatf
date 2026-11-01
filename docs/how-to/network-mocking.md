---
title: Mock network requests
sidebar_position: 10
---

# Mock network requests in UI tests

`route` intercepts the requests the browser itself makes: XHR and fetch calls, scripts, images, everything. A route can answer a request with a fixed response, block it, let it through with extra headers, or replay it from a recording. Use it to test the UI without its back end, to force error and empty states, to keep third-party calls out of a test, or to make a flaky dependency predictable.

## A first mock

```sel title="mocked-users.sel"
open chrome
route **/api/users* fulfill 200 '[{"id": 1, "name": "alice"}]' type application/json
route POST **/api/orders fulfill 201 '{"id": 7}'
route **/*.{png,jpg} abort
route **/api/** continue header 'X-Env: test'
goto https://shop.example.com/users
?? text@=alice visible =true
unroute all
```

Routes apply to the script's browser session from the line they appear on, until `unroute`. Put them before the `goto` that triggers the requests.

## The forms

| Statement | Does |
|---|---|
| `route [METHOD] <glob> fulfill <status> [body] [type <content-type>] [header 'Name: value']…` | answers with this response; the request never reaches the server |
| `route [METHOD] <glob> abort [reason]` | fails the request |
| `route [METHOD] <glob> continue [header 'Name: value']…` | lets it through, adding or replacing request headers |
| `route from har <file> [url <glob>] [notfound abort\|fallback]` | answers from a recorded HAR file |
| `unroute <glob>` / `unroute all` | removes routes |

`METHOD` (`GET`, `POST`, …) is optional; without it a route matches every method. **The first matching route wins**, so put specific routes before general ones.

### URL globs

The glob must match the **whole** URL, including the query string:

| Glob part | Matches |
|---|---|
| `**` | anything, including `/` |
| `*` | anything but `/` |
| `{a,b}` | either alternative |
| `\` | the next character literally |

So `**/api/users` matches `https://shop.example.com/api/users` but not `…/api/users?page=2`; write `**/api/users*` for both.

### Response bodies

- A quoted body is sent as written: `fulfill 200 '{"ok": true}'`.
- An unquoted body is a file next to the script: `fulfill 200 users.json`. Its content type comes from the file extension unless `type` is given.
- `header` can be repeated; a repeated name (two `Set-Cookie`) is sent twice. For `Content-Type`, the last one wins.

```sel title="empty-and-error-states.sel"
open chrome
route **/api/orders* fulfill 200 '[]' type application/json
goto https://shop.example.com/orders
?? text@=You have no orders yet visible =true
unroute **/api/orders*
route **/api/orders* fulfill 503 '{"error": "maintenance"}' type application/json
refresh
?? role@alert visible =true
```

### Abort reasons

`abort` takes an optional reason: `failed` (the default), `aborted`, `timedout`, `accessdenied`, `connectionrefused`, `namenotresolved`, `internetdisconnected`, `blockedbyclient` and the other Chromium network errors. Over WebDriver BiDi every abort is a plain network error.

## Replay a recording (HAR)

Record the traffic once, then replay it so the test runs without the back end:

```sel title="checkout-offline.sel"
open chrome
route from har checkout.har url **/api/** notfound abort
goto https://shop.example.com/checkout
?? role@heading[name='Checkout'] visible =true
```

- Requests are matched by method and URL: an exact URL first, then the URL without its query string, preferring the recorded entry that shares the most query parameters. Between otherwise equal entries, under CDP, the one whose recorded POST body equals the request's wins; else the first.
- `url <glob>` limits the replay to matching requests; others go to the network.
- `notfound fallback` (the default) lets requests that are not in the HAR through; `notfound abort` fails them, so the test proves it needs nothing outside the recording.
- Repeated response headers are kept.

Where to get a HAR: any traced run has one (`network.har` inside the `*-trace.zip`; see [Traces](traces.md)), and browser dev tools can export one.

## Browsers and protocols

| Browser | Intercepts over | Covers |
|---|---|---|
| Chrome, Edge | CDP `Fetch` | the page itself; popups and cross-origin (out-of-process) iframes are not intercepted |
| Chrome, Edge with `-Dgatf.routeProtocol=bidi` (or `traceProtocol: bidi`) | WebDriver BiDi `network.addIntercept` | every browsing context, popups and iframes included |
| Firefox and others | WebDriver BiDi | every browsing context |
| Safari | BiDi where safaridriver supports interception | as the driver allows |

A script that uses `route` asks non-Chromium browsers for a BiDi socket by itself. On a browser with neither CDP nor BiDi interception, the step fails with `route: this browser session cannot intercept requests …`.

With [browser contexts](browser-contexts.md) on, each context has its own routes.

## Mocks versus the HTTP simulator

`route` changes what the **browser** receives. To stand in for a service that your **back end** calls, use the HTTP server simulator instead: see [Check emails and callbacks with the simulators](mail-and-http-simulators.md).

Syntax: [language reference](../seleasy/REFERENCE.md#mock-network-requests-route).

---
title: Log in once
sidebar_position: 11
---

# Log in once and reuse the session

Logging in through the UI in every script is slow. Save the browser's state once and start every script from it.

## In a script

```sel title="save-state.sel"
open chrome
goto https://shop.example.com/login
type "${username}" label@Email
type "${password}" label@Password
click role@button[name='Sign in']
??10 css@nav.app-menu
state save .auth/user.json
```

`state save` writes the cookies of every domain plus local and session storage, in Playwright's `storageState` format; `state load .auth/user.json` restores them in another script.

## For the whole suite

Set `loginOnce` to a script that logs in, and `storageState` to the file it should leave. GATF runs that script once before the suite (it is never run as a suite script) and loads the state into every script's browser right after `open`:

```json title="gatf-config-ui.json"
{
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "isSeleniumExecutor": true,
  "seleniumScripts": ["orders.sel", "profile.sel"],
  "loginOnce": "login-once.sel",
  "storageState": ".auth/user.json"
}
```

`globalSetup` and `globalTeardown` name scripts run once before (before `loginOnce`) and once after the suite, for seeding and cleaning test data.

## Calling APIs as the logged-in user

A UI script can call APIs as the user it is signed in as: to set up data before a page is tested, or to check what the page saved. `api` runs an API test case from the project, and `curl` sends one request:

```sel title="order-history.sel"
open chrome
goto https://shop.example.com/login
type 'alice@example.com' label@Email
type '${secret:SHOP_PASSWORD}' label@Password
click role@button[name='Sign in']
api orders.xml@createOrder
goto https://shop.example.com/orders
?? text@=Order #1001 visible =true
curl get https://shop.example.com/api/orders/1001
```

Both share the browser's session:

| `browserApiSession` | The call sends | `Set-Cookie` in the response |
|---|---|---|
| `sync` (default) | the browser's cookies for the target URL | is stored back in the browser |
| `send` | the browser's cookies | is ignored |
| `off` | no browser cookies | is ignored |

An explicit `Cookie` header on the request wins, by cookie name. Chromium shares cookies for any domain (over CDP); other browsers only for the domain of the page that is open.

When the app keeps its token in web storage instead of a cookie, name it in `browserApiStorageToken`, written `[localStorage:|sessionStorage:]key[#json.field]`:

```json title="gatf-config.json"
{
  "isSeleniumExecutor": true,
  "seleniumScripts": ["order-history.sel"],
  "browserApiStorageToken": "localStorage:auth#access_token",
  "browserApiStorageTokenHosts": ["*.api.shop.example.com"]
}
```

The token is sent as `Authorization: Bearer …` unless the request sets that header itself. It goes only to the open page's host and the hosts in `browserApiStorageTokenHosts` (`host`, or `*.domain` for a domain and its subdomains), and never from an https page to plain http.

Keep `.auth/` out of version control: it holds live session cookies.

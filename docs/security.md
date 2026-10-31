---
title: Security
sidebar_position: 50
---

# Security

GATF runs tests, so it runs code: seleasy scripts are compiled to Java and run, test cases evaluate Velocity templates, and plugins are loaded from the project. Anyone who can change a project's files, or call the web console, can run code as the user who started GATF. This page covers who can reach GATF, what it protects by default, how to harden a shared install, and how to report a problem.

## Threat model

| Who / what | How they reach GATF | Trusted? | Protection |
|---|---|---|---|
| The local user | the web console on `127.0.0.1:9080`, the CLI, the VS Code extension | yes | none needed |
| Websites open in the same browser | the browser can send requests to `127.0.0.1` | **no** | `Origin`, `Sec-Fetch-Site` and `Referer` checks; no wildcard CORS |
| DNS rebinding (a site whose name resolves to `127.0.0.1`) | `Host: attacker.example` | **no** | `Host` check while bound to loopback |
| Other machines on the network | the console when bound to a non-loopback address | **no** | `auth.props` users, or an access token |
| CI systems and webhooks | HTTP with no browser headers | per endpoint | token or HMAC signature |
| Project files: `.sel`, test-case XML, `.props`, `plugins/*.jar`, `plugins.txt`, configs | the file system, or uploads through the console | **yes: they are code** | review them like code; uploads need console access |
| Imported content: Postman, HAR, curl, JMeter, OpenAPI, Playwright | the importer | **no** | importers emit data, never code; values reach steps only through the escaping helpers |
| Responses from the system under test, crawled pages, AI output | the network | **no** | XML parsed without external entities; page text goes through `PickLocator.stepValue` / `LocatorRanking.unsafe` |
| Distributed workers | a TCP port (`-listener`) | shared secret | `-Dgatf.dist.secret`, `-Dgatf.dist.tls`, `-Dgatf.dist.bind` |

Out of scope: an attacker who can already write to the project folder or run commands as the user.

## What the web console does by default

`gatf ui` binds to `127.0.0.1`. Every route applies these rules before anything else:

- **Host.** While bound to a loopback address, the `Host` header must be `localhost`, `127.x.x.x` or `[::1]`, or a name listed in `GATF_UI_ALLOWED_HOSTS`. Anything else gets `403`. This blocks DNS rebinding.
- **Origin.** A browser request from another origin is refused with `403`, whatever the method. It counts as cross-origin when:
  - its `Origin` (or, without one, its `Referer`) differs from the `Host`;
  - its `Origin` is `null`;
  - it has no `Origin` but `Sec-Fetch-Site` is `cross-site` or `same-site`. Another port on `localhost` is a different origin.

  Origins listed in `GATF_UI_CORS_ORIGINS` are allowed. Clients that send none of these headers (curl, CI, the VS Code extension) pass.
- **CORS.** There is no wildcard. `Access-Control-Allow-Origin` is sent only to an origin in `GATF_UI_CORS_ORIGINS`.
- **Auth.** With users in `auth.props`, every API route needs a session token; `/login`, `/` and the console pages under `/app/` don't. Anonymous mode on a non-loopback address needs an access token (see below). Anonymous mode on loopback needs neither.

The console's own pages (`/app/` and `/`) apply the `Host` rule only, so a link to the console from another site still opens it. The schedule webhook (`/trigger/<id>`) also applies the `Host` rule only: it needs no session or access token because every call must carry a valid HMAC signature, and an unsigned or wrongly signed call is refused with `401` (see [Schedules and triggers](how-to/schedules-and-triggers.md)). The debugger WebSocket (`/gatfjdb`) applies all the rules and needs the token when one is required.

### Settings

| Environment variable | System property | Effect |
|---|---|---|
| `GATF_UI_HOST` | (launcher only) | Bind address for `gatf ui`. Default `127.0.0.1`. |
| `GATF_UI_ALLOWED_HOSTS` | `gatf.ui.allowedHosts` | Comma list of extra `Host` names accepted on a loopback bind, for example a reverse proxy's name. |
| `GATF_UI_CORS_ORIGINS` | `gatf.ui.corsOrigins` | Comma list of origins that may call the API from a browser, for example `http://localhost:5173`. `*` allows every website and is unsafe. |
| `cors.enabled` | `cors.enabled` | `false` never sends CORS headers. The server still accepts requests from origins in `GATF_UI_CORS_ORIGINS`, but browsers then hide the responses from those pages. |
| `GATF_UI_TOKEN` | `gatf.ui.token` | A fixed access token for anonymous mode, on any bind address. Use it for Docker and CI. |
| `GATF_UI_ALLOW_ANONYMOUS` | `gatf.ui.allowAnonymous` | `true` turns off the access token on a non-loopback bind. Anyone who can reach the port can then run code. To keep DNS rebinding out, the `Host` must be an IP address, a loopback name or a name in `GATF_UI_ALLOWED_HOSTS`. Only use it on a network you trust completely. |

### Access token

When `gatf ui` binds to a non-loopback address without `auth.props` and without `GATF_UI_TOKEN`, it generates a random token at start-up. The token is written to `~/.gatf/ui-token` and is never printed or logged. On Linux and macOS the file is readable only by you; on Windows it relies on your user profile's permissions. Open the console with it:

```bash
GATF_UI_HOST=0.0.0.0 gatf ui
# on the server
cat ~/.gatf/ui-token
# in the browser
http://build-box:9080/app/?token=<token>
```

The console keeps the token for the browser tab and removes it from the address bar. Scripts pass it as `?token=` or in the `X-Gatf-Token` header:

```bash
curl -H "X-Gatf-Token: $GATF_UI_TOKEN" http://build-box:9080/api/health
```

The token is regenerated at every start. Set `GATF_UI_TOKEN` to keep one across restarts.

## Hardening a shared install

1. Keep the default `127.0.0.1` bind when only you use the console. To reach it from another machine, prefer an SSH tunnel (`ssh -L 9080:127.0.0.1:9080 host`) to a public bind.
2. On a shared host, add users in `auth.props` in the folder `gatf ui` starts from: one `user=password` line per user, plus an optional `session.timeout=<ms>`. Keep the file out of version control and readable only by the service account. `alldep-jar/auth.props1` is a sample with a placeholder password, never read by the server. Don't copy it as-is.
3. Put TLS in front with a reverse proxy, or give the console its own keystore (`GATF_UI_TLS_KEYSTORE`, see [Share the web console](how-to/share-the-web-console.md#https-and-http2-without-a-proxy)). Have it pass the browser's `Host` through (nginx: `proxy_set_header Host $host;`), and add that name to `GATF_UI_ALLOWED_HOSTS`. A proxy that rewrites `Host` to `127.0.0.1:9080` makes every browser request look cross-origin, so they get `403`.
4. Don't set `GATF_UI_CORS_ORIGINS=*` or `GATF_UI_ALLOW_ANONYMOUS=true` on a reachable host.
5. Treat project folders, `plugins/` and `plugins.txt` as code. Review them before running a project you didn't write.
6. Keep secrets out of test files: use environment variables or secret references, never literal passwords. Reports, traces and logs show what the tests send.
7. For distributed runs, set `-Dgatf.dist.secret` and `-Dgatf.dist.tls=true`, and bind workers to a private address with `-Dgatf.dist.bind`.

## Adding an endpoint (contributors)

Every handler registered in `GatfConfigToolUtil.execute()` is wrapped by `UiGuard.guardAll`, so it gets the `Host` and `Origin` rules without any code. Inside the handler, keep the existing first line for auth:

```java
AcceptanceTestContext.checkAuthAndSetCors(mojo, request, response);
if (response.getStatus() == 401) return;
```

A handler registered somewhere else calls `if (!UiGuard.guard(mojo, request, response)) return;`. A machine endpoint, such as a schedule webhook, authenticates with a shared secret instead of the session token:

```java
byte[] body = UiGuard.readBodyCapped(request, response, 64 * 1024);   // 413 when larger
if (body == null) return;
if (!UiGuard.guardWebhook(request, response, secret, body, request.getHeader("X-Gatf-Signature"))) return;
```

The signature is `sha256=<hex>` of HMAC-SHA256 over the raw body, compared in constant time. A missing secret refuses every call. A signature alone doesn't stop a replay. Put a timestamp or delivery id in the signed body, and refuse old or repeated ones. Parse untrusted XML with `com.gatf.xml.SafeXml`. Unpack uploads with `TestFilePaths.extractZip`, which refuses paths that escape the target folder and caps the size. Resolve client paths with `TestFilePaths.resolve`.

## Dependency scanning

The `Security` workflow (`.github/workflows/security.yml`) runs OSV-Scanner on every push and pull request and weekly. It runs `npm audit` for the frontend, the VS Code extension and the e2e suite. On a release it attaches a CycloneDX SBOM (`gatf-sbom.json`) to the GitHub release. Accepted findings are listed with a reason in `osv-scanner.toml`.

## Reporting a vulnerability

Report it privately through the repository's **Security** tab, under **Report a vulnerability**, at [github.com/sumeetchhetri/gatf](https://github.com/sumeetchhetri/gatf/security/advisories/new). Don't open a public issue. Include the GATF version, how the console or CLI was started, and the smallest steps that show the problem. You'll get an answer within a week.

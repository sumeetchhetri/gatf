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

The `Security` workflow (`.github/workflows/security.yml`) runs OSV-Scanner on every push and pull request and weekly: over the npm lockfiles and the poms' direct dependencies, and over a CycloneDX SBOM of every Maven module for the full resolved tree (osv-scanner can't resolve `soap-builder` from Maven Central itself). It runs `npm audit` for the frontend, the VS Code extension and the e2e suite. On a release it attaches a CycloneDX SBOM (`gatf-sbom.json`) to the GitHub release. Accepted findings are listed with a reason in `osv-scanner.toml`.

The `Code Analysis using CodeQL` workflow scans the Java code and the JavaScript/TypeScript code on every push and pull request and weekly. Vendored third-party code and test fixtures are skipped (`.github/codeql/codeql-config.yml`). Dependabot opens a weekly Selenium PR and a weekly GitHub Actions PR, and groups any security updates into one PR per ecosystem (`.github/dependabot.yml`).

To run the same checks on your machine:

```bash
osv-scanner scan source --recursive --no-resolve --config=osv-scanner.toml ./
mvn -B -DskipTests -DskipFrontend=true -Djacoco.skip=true package \
  org.cyclonedx:cyclonedx-maven-plugin:2.9.3:makeAggregateBom -DoutputFormat=json -DoutputName=gatf-sbom.cdx -DincludeTestScope=true
osv-scanner scan source --config=osv-scanner.toml -L target/gatf-sbom.cdx.json
(cd frontend && npm audit --omit=dev --audit-level=high)
mvn -B -pl alldep-jar -am -DskipTests -DskipFrontend=true -Djacoco.skip=true install
mvn -B -pl alldep-jar com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:spotbugs \
  -Dspotbugs.pluginList="$HOME/.m2/repository/com/h3xstream/findsecbugs/findsecbugs-plugin/1.14.0/findsecbugs-plugin-1.14.0.jar" \
  -Dspotbugs.effort=Max -Dspotbugs.xmlOutput=true -Dspotbugs.maxHeap=3072
```

The SpotBugs run needs the find-sec-bugs jar first: `mvn dependency:get -Dartifact=com.h3xstream.findsecbugs:findsecbugs-plugin:1.14.0`. It writes `alldep-jar/target/spotbugsXml.xml` and is not part of the build.

### Known advisories

None open. As of the 6.0 review (2026-11-27), no OSV advisory matches the resolved Maven tree (the jar, the tests and the Maven plugin) or any of the four npm lockfiles, and `npm audit` reports nothing in any of them.

Some fixed versions come in through a pin rather than a direct dependency. A pin stays until the library that pulls the dependency in ships the fixed version itself:

| Dependency | Pinned to | Pulled in by | Advisory |
|---|---|---|---|
| `xercesImpl` | 2.12.2 | soap-builder | CVE-2012-0881, CVE-2013-4002 |
| `commons-beanutils` | 1.11.0 | velocity-tools | CVE-2025-48734 |
| `json-smart` | 2.6.1 | json-path | CVE-2024-57699 |
| `protobuf-java` | 3.25.9 | grpc, mysql-connector-j | CVE-2024-7254 |
| `bcprov`, `bcpkix`, `bcutil` (`-jdk18on`) | 1.87 | tess4j (PDFBox tools) | GHSA-9pwp-9qqc-pr26 (critical), GHSA-qp49-qgx5-5m26 |
| `pdfbox`, `fontbox` | 2.0.37 | tabula | newest 2.0.x; tabula needs PDFBox 2 |
| `org.json:json` | 20260814 | jedis (tests only) | GHSA-ghc9-756g-vrcv |
| `angus-mail` | 2.0.5 | simple-java-mail | GHSA-9342-92gg-6v29 (fixed in 2.0.4) |
| `uuid` (npm, website) | 11.1.1 | sockjs (Docusaurus dev server) | GHSA-w5hq-g745-h8pq |

Excluded:

- BouncyCastle's retired `-jdk15on` artifacts, from tabula. The `-jdk18on` line supplies the same classes.
- A second copy of the mail classes: `org.eclipse.angus:jakarta.mail`, from greenmail. simple-java-mail's `angus-mail` stays.
- A second copy of the JAX-RS 2.1 API: `jakarta.ws.rs-api`, from jersey-common.
- Saxon 9.1, from soap-builder. 9.1.0.8 dates from 2009 and is only in JBoss's deprecated repository, not on Maven Central. GATF code never calls Saxon, but Saxon used to be the JAXP default `TransformerFactory`, so the JDK's transformer now serialises SOAP requests built from a WSDL. The XML is the same, but the indentation and the XML declaration differ (`standalone="no"`).

### Dependency updates

Every dependency is on its newest stable version, or on the newest release of its current major version where the next major version needs migration work. These are held on purpose:

| Dependency | Kept on | Newer | Why |
|---|---|---|---|
| `protobuf-java` | 3.25.x | 4.x | grpc-java is built on 3.25; the jar shades one protobuf runtime for gRPC and MySQL. |
| `mysql-connector-j` | 8.4.0 | 9.x, 26.x | Needs protobuf 4. |
| iText `kernel`, `io`, `layout` / `html2pdf` | 8.0.5 / 5.0.5 | 8.0.6, 9.x / 6.x | iText modules must share a version. html2pdf 5.0.5, the newest 5.x, is built on 8.0.5. 9.x / 6.x: major version, not migrated for 6.0. |
| Apache POI | 5.5.1 | 6.0 | Major version, not migrated for 6.0. |
| Groovy | 4.0.x | 5.x | Language changes would affect users' Groovy steps. |
| JRuby | 9.4.x | 10.x | Moves Ruby steps to Ruby 3.4. |
| MongoDB driver | 4.11.x | 5.x | API removals. |
| `json-path` | 2.10.0 | 3.0 | Major version, not migrated for 6.0. |
| `simple-java-mail` | 8.12.x | 9.x | Major version, not migrated for 6.0. |
| `mssql-jdbc` | 12.10.x | 13.x | Major version, not migrated for 6.0. |
| Appium `java-client` | 10.1.x | 11.x | Major version, not migrated for 6.0. |
| `google-java-format` | 1.37.0 | 2.0 | Major version, not migrated for 6.0. |
| `jersey-common` | 2.48 | 3.x, 4.x | 3.x moved to the `jakarta.*` namespace; GATF uses `javax.ws.rs`. |
| `reflections` | 0.9.12 | 0.10.x | The 0.10 API is a rewrite. |
| JUnit Jupiter | 5.14.x | 6.x | Test only. Major version, not migrated for 6.0. |
| `jedis` | 5.2.0 | 6.x to 8.x | Test only. At run time GATF uses the project's own Redis driver. |
| Testcontainers | 1.21.x | 2.x | Test only (`-Pdb-it`). 2.x renames its modules. |
| Maven API (`maven-core`, `maven-plugin-api`, `maven-artifact`) | 3.9.x | 3.10 | Provided scope. The GATF Maven plugin keeps working on Maven 3.9. |
| `build-helper-maven-plugin` | 3.6.2 | 3.8 | 3.8 declares Maven 3.9 as a prerequisite. GATF declares no minimum Maven version, and the Docker build uses Ubuntu's Maven 3.8. Used only by `-Pdb-it`. |
| `frontend-maven-plugin` | 1.15.x | 2.x | Build plugin. Major version, not migrated for 6.0. |
| `xml-apis` | 1.4.01 | "2.0.2" | 2.0.2 is an old relocation with a higher number. |
| `jython-standalone` | 2.7.4 | 2.7.5rc2 | No stable 2.7.5 release yet. |
| axe-core (bundled for `a11y check`) | 4.13.0 | 4.14 | New rules would change the result of existing `a11y check` steps. |
| `@axe-core/playwright` (e2e) | 4.10.2 | 4.14 | Same reason for the e2e accessibility gate. |
| React (web console) | 18.3 | 19.x | Needs a console migration. |
| TypeScript | 5.9 | 6.x, 7.x | Major version, not migrated for 6.0. 7.x is the native compiler. |
| `jsdom` (console tests) | 25.x | 26 to 31 | Test only. Newer versions change CSS serialisation and `Blob`/`Response` handling, which 5 tests depend on. |
| `nwsapi` (console tests, via jsdom) | 2.2.27 | 2.2.28 | Test only. 2.2.28 mismatches escaped ids (`#1\ a\:b`). |
| `vscode-languageclient`, `vscode-languageserver` | 9.x | 11.x | Need a newer VS Code than the extension's `engines.vscode` (1.82). |
| `@types/node` | 20.x (extension), 22.x (e2e) | 26.x | Match the Node versions they run on. |

## Reporting a vulnerability

Report it privately through the repository's **Security** tab, under **Report a vulnerability**, at [github.com/sumeetchhetri/gatf](https://github.com/sumeetchhetri/gatf/security/advisories/new). Don't open a public issue. Include the GATF version, how the console or CLI was started, and the smallest steps that show the problem. You'll get an answer within a week.

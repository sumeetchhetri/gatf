---
title: Use secrets from env, files or Vault
sidebar_position: 37
---

# Use secrets from env, files or Vault

Write `${secret:...}` wherever a test needs a password, token or key. GATF resolves the reference when the run starts and masks the value in every output: reports, traces, logs, the run console and MCP replies.

## Write a secret reference

| Reference | Resolves to |
|---|---|
| `${secret:NAME}` or `${secret:env:NAME}` | the environment variable `NAME` |
| `${secret:file:PATH}` | the file's content without trailing newlines; a relative `PATH` starts at the test-cases base path |
| `${secret:vault:MOUNT/PATH#KEY}` | field `KEY` of the HashiCorp Vault KV v2 secret `PATH` on mount `MOUNT` |

A reference works in seleasy values, in API test cases (URL, headers, body), in global variables and in the rows of file and inline data providers. A file read by a data provider counts as authored. A reference that arrives at run time (in a response value, page text or a database row) is never resolved: it stays plain text, so test data can't pull a secret into a request. A value is inserted after templating, so Velocity syntax inside a secret (`#`, `$`) is kept as is.

```sel title="login.sel"
open chrome
goto https://shop.example.com/login
type "alice" label@Email
type "${secret:vault:kv/apps/shop#password}" label@Password
click role@button[name='Sign in']
```

```xml title="tests/orders.xml"
<TestCases>
    <TestCase>
        <name>orders</name>
        <url>orders</url>
        <method>GET</method>
        <headers><X-Api-Key>${secret:SHOP_API_KEY}</X-Api-Key></headers>
        <expectedResCode>200</expectedResCode>
    </TestCase>
</TestCases>
```

A global variable can hold a reference too, so existing `${password}` lines keep working:

```json title="gatf-config.json"
{
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "gatfTestDataConfig": {
    "globalVariables": {
      "password": "${secret:file:.secrets/shop-password}"
    }
  }
}
```

## Connect to Vault

GATF reads Vault settings from the environment only:

| Variable | Use |
|---|---|
| `VAULT_ADDR` | the server, for example `https://vault.example.com:8200` (required) |
| `VAULT_TOKEN` | token auth |
| `VAULT_ROLE_ID` and `VAULT_SECRET_ID` | AppRole auth, used when `VAULT_TOKEN` is not set |
| `VAULT_APPROLE_PATH` | the AppRole mount, default `approle` |
| `VAULT_NAMESPACE` | Vault Enterprise namespace (optional) |

```bash
export VAULT_ADDR=https://vault.example.com:8200
export VAULT_ROLE_ID=... VAULT_SECRET_ID=...
gatf test
```

Each Vault secret path is read once per run, after one login. In a distributed run, every node resolves the references itself, so set the same variables on each node.

## What happens at run start

Before the first test, GATF scans the config and the text files in the test-case directory (`.sel`, `.json`, `.xml`, `.csv`, `.yaml`, `.properties`, `.txt`) and resolves every reference. A reference anywhere else (a data file outside the test-case directory, say) resolves when it is first used. If one can't be resolved, the run stops before any test, with a message naming the reference and never a value:

```text
Secret refs could not be resolved, so no test was run: Vault is unreachable at https://vault.example.com:8200 (ConnectException)
```

## What is masked

Every resolved value is replaced by `***`. GATF also masks:

- every 12-character slice of the value, so a truncated echo doesn't leak;
- its URL-encoded, HTML-escaped, JSON-escaped and shell-quoted forms;
- the Vault token, the AppRole IDs and every other field of a Vault secret that was read.

The masking covers API reports, CI results (`gatf-junit.xml`, `gatf-results.json`, the run history), UI traces (HAR headers, URLs and bodies, console, DOM snapshots), log files, stdout and stderr, the run console and MCP replies. It also covers what each feature writes on its own: GraphQL, gRPC (the `grpcurl` line and response metadata), WebSocket and SSE transcripts, load reports and metric tags, SLO labels, OpenAPI drift samples, database messages, `gatf docs` pages, `gatf import` output, elastic-worker logs, desktop-app session errors and schedule history ([more](secrets-in-exporters-and-schedules.md)). In JSON outputs only string values are masked, so the JSON stays valid and keeps its shape.

Limits:

- Values shorter than 4 characters are not masked, because masking them would garble unrelated text; the run logs a warning.
- A value inside a credential that is encoded as a whole, such as the Base64 of `user:password` in `Authorization: Basic`, isn't recognised. Trace headers named `Authorization` are redacted anyway.
- A reference inside an API test's Velocity condition (`#if(...)`) isn't resolved.

`gatf export` never copies a value. A reference becomes an environment-variable lookup, so `${secret:vault:kv/apps/shop#password}` becomes `GATF_SECRET_VAULT_KV_APPS_SHOP_PASSWORD`.

## Related

- [Secrets](../guide/concepts/secrets.md): where credentials come from, and what each output holds.
- [Run in CI](run-in-ci.md)

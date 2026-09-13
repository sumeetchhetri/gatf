---
title: Secrets
sidebar_position: 7
---

# Secrets

Keep passwords, tokens and API keys out of config and test files, and know where GATF 5.0.0 writes what it sends.

## Where secrets come from

| Secret | How to pass it |
|---|---|
| Credentials and tokens used by tests | `${secret:...}` references (environment, file or Vault; masked in every output), or global variables backed by the environment: `"password": "env.GATF_DEMO_PASSWORD"` (see [Environments](environments.md#global-variables)) |
| Login rows for automatic authentication | A data provider (`authDataProvider`), for example a CSV file kept out of version control |
| AI provider key | `ai.apiKeyEnv` (an environment variable name, default `ANTHROPIC_API_KEY` or `OPENAI_API_KEY`) or `ai.apiKeyFile`; the key is never in the config |
| Device clouds (BrowserStack, Sauce Labs, LambdaTest) | Environment variables only: `BROWSERSTACK_USERNAME`/`BROWSERSTACK_ACCESS_KEY`, `SAUCE_USERNAME`/`SAUCE_ACCESS_KEY`, `LT_USERNAME`/`LT_ACCESS_KEY` |
| Jira (requirements for `gatf docs`) | `GATF_JIRA_URL`, `GATF_JIRA_TOKEN` (and `GATF_JIRA_USER` for basic auth) |
| Web console users | `auth.props` in the folder `gatf ui` runs in; with no entries the console runs in anonymous mode |

In CI, map the platform's secret store to these environment variables (for example `env:` entries from `secrets.*` in GitHub Actions).

## Secret references and masking

Write `${secret:NAME}` (environment), `${secret:file:PATH}` or `${secret:vault:MOUNT/PATH#KEY}` (HashiCorp Vault KV v2) where a test needs a credential. GATF resolves every reference before the first test, stops the run if one can't be resolved, and masks each resolved value as `***` in reports, traces, logs, stdout and stderr, the run console and MCP replies. See [Use secrets from env, files or Vault](../../how-to/secrets.md).

## What is not masked

Only values that come from a `${secret:...}` reference (and the AI key, below) are masked. A value from `env.NAME`, a data provider or a literal is written as is wherever the request is recorded:

- **API reports**: the run folder's `index.data.json` holds each request with its headers and body.
- **Logs**: with `debugEnabled`, every request is logged as a curl command in `logs/gatf.log`.
- **UI traces**: network headers and bodies are recorded when `traceNetwork` is on (the default with tracing).

So move credentials to `${secret:...}` references, or treat the `out/` folder, `logs/` and trace files as sensitive: don't publish them as public CI artifacts, or switch off what you don't need (`traceNetwork`, `reportResponseContent` on a case, `debugEnabled`).

The other exceptions, which never write the secret: the AI key (never in reports, traces or logs), the device-cloud credentials (sent as HTTP basic auth, never in URLs, capabilities, logs or reports), and the export commands (`gatf export` turns `${name}` and `${secret:...}` values into environment-variable lookups instead of copying values).

## Checklist

- Commit configs with `${secret:...}` references or `env.NAME` placeholders, never real values.
- An unset variable stays the literal `env.NAME` text: check your CI sets every variable the config names.
- Keep `auth.props` and credential CSV files out of version control.
- Keep run output private.

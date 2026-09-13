---
title: Run one suite against several environments
sidebar_position: 28
---

# Run one suite against several environments

Declare named profiles in the config and pick one per run. A profile overlays its `overrides` on the config: scalars replace, maps and nested objects (such as `gatfTestDataConfig`) merge key by key, and lists replace. A `null` in a JSON profile removes a map key.

```json title="gatf-config.json"
{
  "baseUrl": "http://localhost:8080",
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "defaultProfile": "dev",
  "gatfTestDataConfig": {
    "globalVariables": { "user": "qa-bot", "region": "eu" }
  },
  "profiles": [
    { "name": "dev" },
    {
      "name": "staging",
      "description": "shared staging cluster",
      "overrides": {
        "baseUrl": "https://staging.example.com",
        "gatfTestDataConfig": { "globalVariables": { "region": "us" } }
      }
    },
    {
      "name": "prod",
      "protected": true,
      "overrides": { "baseUrl": "https://api.example.com", "numConcurrentExecutions": 2 }
    }
  ]
}
```

Run the same suite against two environments:

```bash
gatf test --env staging
GATF_ENV=prod gatf test
```

## Which profile runs

1. `--env NAME` (or the **Environment** list in the Execute view);
2. else the `GATF_ENV` environment variable;
3. else the config's `defaultProfile`;
4. else none: the config runs as written.

A name that is not declared stops the run before any test runs, and the error lists the declared names. A config with no `profiles` ignores `GATF_ENV`, so the variable can be set for other projects; `--env` on such a config is an error.

Command-line flags still win over the profile: `gatf test --env prod --workers 8` runs with 8 workers.

## Where the profile shows

- the run header: `Running GATF API tests, env: staging` (`env: prod (protected)` for a protected profile);
- `gatf-results.json`: `"env"` in `summary` (`gatf merge-reports` keeps it);
- `gatf-junit.xml`: a `gatf.env` property on every `<testsuite>`;
- each trace's `metadata.json`: `"env"`.

Nothing changes in these files when no profile is active.

## Rules

- A profile can set any config key except `profiles` and `defaultProfile`; an unknown key (for example `baseURL`) is an error. The alternative names a config file accepts (`seleniumExecutor` for `isSeleniumExecutor`, and so on) work too.
- `null` is only for removing a map key, and only in a JSON config (XML has no null). A top-level `null` is an error: leave the key out instead.
- Override values are never logged; the log names the profile and the keys it set.
- `protected: true` marks a profile, for example production. It is shown in the run header; nothing else checks it yet.
- In an XML config, write profiles like other lists: `<profiles><profiles><name>staging</name><overrides><baseUrl>…</baseUrl></overrides></profiles></profiles>`.

See also: [Compare two environments](compare-environments.md) sends each request to several base URLs in one run, while profiles run the whole suite against one environment at a time.

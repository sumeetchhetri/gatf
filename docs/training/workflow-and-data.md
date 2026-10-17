---
title: "Module 4: Workflows, data, profiles and secrets"
sidebar_label: "4. Workflow and data"
sidebar_position: 6
---

# Module 4: Workflows, data, profiles and secrets

**Track:** Workflow and data · **Time:** 60 minutes (lesson 30, lab 30) · **Lab:** [`workflow-data`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/workflow-data)

## Objectives

After this module you can:

- chain API calls by capturing values from one response and using them in the next request;
- drive one case with many rows of data from a file;
- run the same suite against several environments with profiles;
- use a secret without writing it into a test, a config or a report.

## Lesson

### Capture and reuse

`workflowContextParameterMap` copies values out of a response into variables; later cases use them as `${name}`. Inside a file, cases run in `sequence` order, so the capturing case comes first:

```xml title="tests/02-orders.xml"
<TestCases>
  <TestCase>
    <name>Log in</name>
    <url>api/login</url>
    <method>POST</method>
    <headers>
      <Content-Type>application/json</Content-Type>
    </headers>
    <content>{"user": "${user}", "password": "${password}"}</content>
    <expectedResCode>200</expectedResCode>
    <workflowContextParameterMap>
      <authToken>token</authToken>
    </workflowContextParameterMap>
    <sequence>1</sequence>
  </TestCase>
  <TestCase>
    <name>Place an order</name>
    <url>api/orders</url>
    <method>POST</method>
    <headers>
      <Authorization>Bearer ${authToken}</Authorization>
      <Content-Type>application/json</Content-Type>
    </headers>
    <content>{"productId": "p1", "qty": 1}</content>
    <expectedResCode>201</expectedResCode>
    <workflowContextParameterMap>
      <orderId>id</orderId>
      <orderUrl>#responseHeader[Location]</orderUrl>
    </workflowContextParameterMap>
    <sequence>2</sequence>
  </TestCase>
</TestCases>
```

A capture's value is a JSON path (XPath for XML) or `#responseHeader[name]`, `#responseCookie[name]`, `#responseMappedValue[…]`. `${user}` and `${password}` are global variables from the config. See [Workflows](../guide/concepts/workflows.md) for dependencies (`relatedTestName`) and conditions (`executeOnCondition`).

### Data-driven cases

A data provider is a named list of rows. A case that names it with `repeatScenarioProviderName` runs once per row, with the row's values as variables:

```json title="gatf-config.json"
{
  "baseUrl": "http://127.0.0.1:8090/dev/",
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "gatfTestDataConfig": {
    "providerTestDataList": [
      {
        "providerName": "orderLines",
        "enabled": true,
        "providerClass": "com.gatf.executor.dataprovider.FileTestDataProvider",
        "providerProperties": "productId,qty",
        "args": ["data/order-lines.csv", "csv"]
      }
    ]
  }
}
```

`data/order-lines.csv` (under `tests/`) has one row per line, in `providerProperties` order:

```csv title="tests/data/order-lines.csv"
p1,2
p2,10
```

The case's body uses the row: `{"productId": "${productId}", "qty": ${qty}}`. Inline, random, database and other providers are in [Data providers](../guide/concepts/data-providers.md).

### Profiles: one suite, several environments

A profile overlays settings on the config. Pick it per run with `--env` (or `GATF_ENV`):

```json title="gatf-config-profiles.json"
{
  "baseUrl": "http://127.0.0.1:8090/dev/",
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "defaultProfile": "dev",
  "gatfTestDataConfig": {
    "globalVariables": { "region": "eu" }
  },
  "profiles": [
    { "name": "dev" },
    {
      "name": "staging",
      "overrides": {
        "baseUrl": "http://127.0.0.1:8090/staging/",
        "gatfTestDataConfig": { "globalVariables": { "region": "us" } }
      }
    }
  ]
}
```

`gatf test --env staging` runs the same tests against `/staging/` with `region` set to `us`. The run header, `gatf-results.json` and `gatf-junit.xml` name the profile. Maps merge key by key and lists replace; see [Run one suite against several environments](../how-to/environment-profiles.md).

### Secrets stay out of files

Write `${secret:NAME}` where a test needs a password, token or key:

```xml title="tests/03-partner.xml"
<TestCases>
  <TestCase>
    <name>Partner stock with a secret key</name>
    <url>api/partner/stock</url>
    <method>GET</method>
    <headers>
      <X-Api-Key>${secret:TRAINING_PARTNER_KEY}</X-Api-Key>
    </headers>
    <expectedResCode>200</expectedResCode>
  </TestCase>
</TestCases>
```

`${secret:NAME}` reads the environment variable `NAME`; `${secret:file:PATH}` and `${secret:vault:…}` read a file or HashiCorp Vault. GATF resolves every reference before the first test (a missing one stops the run) and masks the value as `***` in reports, traces, logs and CI results ([Use secrets](../how-to/secrets.md)).

## Lab

Folder: `sample-project/training/workflow-data`. Start the [training shop](index.md#start-the-training-shop).

1. From `start/`, run `gatf test`: placing an order fails with 401, because the request has no token.
2. In `tests/02-orders.xml`: capture the login token as `authToken` and send it as `Bearer ${authToken}`; capture the new order's `id` as `orderId`.
3. Add **Read the order back** (`GET api/orders/${orderId}`, 200, `$.status` is `placed`) and **Cancel the order** (`DELETE`, 204).
4. Add an `orderLines` provider over `data/order-lines.csv` to the config and a case **Order lines from a CSV file** that posts one order per row.
5. Add a `region` global variable (`eu`), a `dev` and a `staging` profile as above, `"defaultProfile": "dev"`, and `tests/01-env.xml` with a case **Where am I** that calls `api/whereami` and asserts `$.region,==,${region}`. Run `gatf test` and `gatf test --env staging`: both pass, and the second prints `env: staging`.
6. Add `tests/03-partner.xml` with the partner case. Run it once without the variable (the run stops before any test, naming the reference), then with it: `export TRAINING_PARTNER_KEY=partner-key-7f3a9c` (the training shop's default key). Search `out/` and `logs/` for the key: it is not there.
7. Check your work: `java tools/training/TrainingLabs.java verify workflow-data`. It runs both profiles and fails if the key appears in any output.

The solution is in `solution/`.

## Self-check

1. Two cases in one file: the second uses `${authToken}` captured by the first. What makes sure the first runs first?
2. A provider has three rows. How many times does a case with `repeatScenarioProviderName` run?
3. `GATF_ENV=prod` is set, but the config has no `profiles`. What happens?
4. Where can a `${secret:…}` reference appear, and where is its value masked?
5. Why not keep the partner key as a global variable in `gatf-config.json`?

### Answers

1. `sequence` (1, then 2); across files, `isOrderByFileName` or `orderedFiles`.
2. Three times, once per row.
3. The variable is ignored, so the config runs as written; `--env` on such a config is an error.
4. In seleasy values, API cases (URL, headers, body), global variables and file or inline provider rows; masked in reports, traces, logs, CI results, the run console and MCP replies.
5. The config is committed and shared; a secret reference keeps the value in the environment, a file outside the repository or Vault, and GATF masks it in every output.

## Next

[Module 4b: Data matrices](data-matrices.md) runs this suite over profiles and data rows at once, and [module 4c: Database testing](database-testing.md) checks what it stored. Going further: [API workflows](../how-to/api-workflows.md), [compare environments](../how-to/compare-environments.md), [database data sources](../how-to/database-data-sources.md).

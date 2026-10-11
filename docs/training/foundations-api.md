---
title: "Module 1: API test cases"
sidebar_label: "1. Foundations: API"
sidebar_position: 2
---

# Module 1: API test cases

**Track:** Foundations · **Time:** 50 minutes (lesson 30, lab 20) · **Lab:** [`foundations-api`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/foundations-api)

## Objectives

After this module you can:

- lay out a GATF project: a config file and a folder of test cases;
- write API test cases that check the status, the content type, JSON nodes and their values, and response headers;
- test an error path as deliberately as the happy path;
- select tests with tags, and read the results GATF writes for people and for CI.

## Lesson

### A project is a folder

A GATF project is a folder with a config file and the test files under its `testCaseDir`. The config says where the application is and where to write results:

```json title="gatf-config.json"
{
  "baseUrl": "http://127.0.0.1:8090/",
  "testCaseDir": "tests",
  "outFilesDir": "out"
}
```

`gatf test` in that folder runs every test file under `tests/`. A case's `url` is appended to `baseUrl`, so `api/health` calls `http://127.0.0.1:8090/api/health`. Test files can be XML, JSON, CSV or Excel; this course uses XML, and the [test cases](../guide/concepts/test-cases.md) page shows the same case in JSON.

### A test case is a request plus what you expect

```xml title="tests/shop.xml"
<TestCases>
  <TestCase>
    <name>Health check @smoke</name>
    <url>api/health</url>
    <method>GET</method>
    <expectedResCode>200</expectedResCode>
    <expectedResContentType>application/json</expectedResContentType>
    <expectedNodes>
      <string>ok</string>
      <string>service</string>
    </expectedNodes>
  </TestCase>
</TestCases>
```

- `expectedResCode` is the status the response must have (`0` means "don't check").
- `expectedResContentType` must be a prefix of the response's `Content-Type`.
- Each `expectedNodes` entry is an assertion on the body. A plain path, such as `ok` or `items`, must exist (JSON path for JSON, XPath for XML).

### Assert values, not just presence

An entry can compare a node with a value: `path,operator,value`. The path starts with `$.` for JSON:

```xml title="tests/values.xml"
<TestCases>
  <TestCase>
    <name>One product</name>
    <url>api/products/p2</url>
    <method>GET</method>
    <expectedResCode>200</expectedResCode>
    <expectedNodes>
      <string>$.name,==,Pen</string>
      <string>$.stock,&gt;,0</string>
      <string>#responseHeader[Cache-Control],==,no-store</string>
    </expectedNodes>
  </TestCase>
</TestCases>
```

The operators are `==`, `!=`, `<`, `>`, `<=`, `>=`, `contains`, `startswith`, `endswith`, `regex`, `isnull` and `isblank` (in XML, write `>` and `<` as `&gt;` and `&lt;`). `#responseHeader[name]` and `#responseCookie[name]` assert on headers and cookies the same way. Every field is in the [test case model](../reference/test-case-model.md#testcase).

### Test the error paths

A good suite checks that the API refuses what it should. Expect the error status and the error body:

```xml title="tests/errors.xml"
<TestCases>
  <TestCase>
    <name>Unknown product</name>
    <url>api/products/p9</url>
    <method>GET</method>
    <expectedResCode>404</expectedResCode>
    <expectedNodes>
      <string>error</string>
    </expectedNodes>
  </TestCase>
</TestCases>
```

A case passes when the response matches what it expects, whatever the status: this one passes on a 404 and fails on a 200.

### Tags and results

A word like `@smoke` in a case's name or description is a tag. `gatf test --tag smoke` runs only the tagged cases, which is how a fast check runs before the full suite ([select and shard tests](../how-to/filter-and-shard.md)).

Each run prints one line per test and writes, in `out/`:

- `gatf-results.json`: every test with its status, duration and error;
- `gatf-junit.xml`: JUnit XML for CI systems;
- a report the web console opens (**Reports**, after `gatf ui`).

`gatf test` exits `0` when every test passed and `1` when one failed, so a script or CI job can gate on it.

## Lab

Folder: `sample-project/training/foundations-api`. Start the [training shop](index.md#start-the-training-shop) first.

1. Run the start state: `cd sample-project/training/foundations-api/start` and `gatf test`. One case passes.
2. In `tests/shop.xml`, add the four cases the `TODO` comments describe:
   - **List products** (tag it `@smoke`): `GET api/products` returns 200, JSON, with `count` and `items`, and `count` is 3;
   - **One product**: `GET api/products/p2` has the name `Pen`;
   - **Unknown product**: `GET api/products/p9` returns 404 with an `error` node;
   - **No caching**: the products response has the header `Cache-Control: no-store`.
3. Run `gatf test` again: 5 passed. Run `gatf test --tag smoke`: 2 passed.
4. See a failure: change `<string>error</string>` to `<string>reason</string>` and run again. Read the failure line, open `out/gatf-results.json` and find the same message, then change it back.
5. Check your work: `java tools/training/TrainingLabs.java verify foundations-api` from the repository folder (see [How a lab works](index.md#how-a-lab-works)).

The solution is in `solution/tests/shop.xml`.

## Self-check

1. A case has `<url>api/products</url>` and the config has `"baseUrl": "http://127.0.0.1:8090/"`. Which URL is called?
2. What is the difference between the entries `count` and `$.count,==,3`?
3. A case expects `404` and the server answers `404`. Does the case pass?
4. How do you run only the fast checks before the full suite?
5. Which file would a CI system read to show test results, and which exit code means "a test failed"?

### Answers

1. `http://127.0.0.1:8090/api/products`: the case's `url` is appended to `baseUrl`.
2. `count` only requires the node to exist; `$.count,==,3` also requires its value to be 3.
3. Yes. A case passes when the response matches what it expects; the status is part of that.
4. Tag those cases (`@smoke` in the name or description) and run `gatf test --tag smoke`.
5. `out/gatf-junit.xml` (or `out/gatf-results.json`); exit code `1`.

## Next

[Module 2: UI tests with seleasy](ui-with-seleasy.md), or any other track. Going further: [Workflows](../guide/concepts/workflows.md), [Import API tests](../how-to/import-api-tests.md) from Postman, OpenAPI or HAR.

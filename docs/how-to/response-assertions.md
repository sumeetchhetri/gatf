---
title: Assert response values
sidebar_position: 60
---

# Assert response values

Each `expectedNodes` entry checks one value in the response. A bare path checks that the node exists; add an operator and a value to compare it.

| Entry | Passes when |
|---|---|
| `path` | the node exists and is not null |
| `path,==,value` / `path,!=,value` | the node's text equals / differs from `value`; numbers compare as numbers (`1.5` equals `1.50`) |
| `path,<,value` `>` `<=` `>=` | numeric order when both sides are numbers (`7 < 10`), string order otherwise |
| `path,regex,value` | the regular expression matches the whole value |
| `path,startswith,value` `endswith` `contains` | substring checks |
| `path,isnull` / `path,isnotnull` | the node is missing or null / present |
| `path,isblank` / `path,isnotblank` | the node is present and empty after trimming / present and not empty |

`path` is a JSON path for JSON (and gRPC) responses, a dotted XPath for XML and SOAP (`root.item.@id`), a key for `a=1&b=2` text responses, or `#responseHeader[name]`, `#responseCookie[name]`, `#providerValidation[provider.row.field]`. Everything after the second comma is the value, commas included (`csv,==,a,b,c`), and `${var}` works in it.

What the node's text is:

- **JSON:** the parsed value, so `1e3` reads as `1000.0` (use `==`, which compares numbers, or `>=`) and an object reads as `{k=1}` (assert its fields instead).
- **XML / SOAP:** the element's first text or CDATA child, or the attribute value. An empty element (`<e/>`) and an element whose first child is an element read as null, so use `isnull` / `isnotnull` there, not `isblank`.
- **Text (`a=1&b=x=y`):** the part after the first `=`.
- **No body** (a 204, or no `Content-Type`): headers, cookies and providers are checked as usual; a body path with an operator fails (`path,isnull` passes) and a bare body path is ignored.

Run it against the sample server (`node sample-project/load-server/server.js`, port 8880) with `"baseUrl": "http://localhost:8880"` and `"testCaseDir": "tests"`:

```xml title="tests/assertions.xml"
<TestCases>
  <TestCase>
    <name>Create user</name>
    <url>api/users</url>
    <method>POST</method>
    <headers>
      <Content-Type>application/json</Content-Type>
    </headers>
    <content>{"name": "alice", "role": "admin"}</content>
    <expectedResCode>201</expectedResCode>
    <expectedNodes>
      <string>id</string>
      <string>name,==,alice</string>
      <string>role,!=,member</string>
      <string>id,>=,1</string>
      <string>nickname,isnull</string>
      <string>#responseHeader[Location],startswith,/api/users/</string>
    </expectedNodes>
    <workflowContextParameterMap>
      <userId>id</userId>
    </workflowContextParameterMap>
    <sequence>1</sequence>
  </TestCase>
  <TestCase>
    <name>Read user</name>
    <url>api/users/${userId}</url>
    <method>GET</method>
    <expectedResCode>200</expectedResCode>
    <expectedNodes>
      <string>id,==,${userId}</string>
      <string>name,regex,al[a-z]+</string>
    </expectedNodes>
    <sequence>2</sequence>
  </TestCase>
</TestCases>
```

A wrong value fails the case and names both sides:

```text
  x  1 assertions.xml › Create user (83ms)
       Node validation failed for name (== <bob>), but was:<alice>
```

**Upgrading.** Before this release a plain path with an operator (`name,==,bob`) only checked that `name` existed, so suites with wrong expected values passed. Header, cookie and provider entries did compare, but now also order numbers numerically, keep commas in the value and read the value for `isnull`-style operators. `path,==` with no value and `path,isnull,x` now fail as malformed. To get the old behaviour back while you fix suites, set `"assertLegacyExistsOnly": true` in the config or pass `-Dgatf.assert.legacyExistsOnly=true` (with the launcher: `GATF_JAVA_OPTS=-Dgatf.assert.legacyExistsOnly=true`); either one switches it on.

## Check variables with `logicalValidations`

`logicalValidations` holds Velocity boolean expressions over variables: global variables, values captured by earlier cases, and the current data-provider row. They do not read the response itself; assert it with `expectedNodes`. A false expression fails the case. On a data-provider case each row is checked with its own values, and only the failing rows fail. On a plain case the expressions run before the case's own captures, so they check values captured by earlier cases:

```xml title="tests/logical.xml"
<TestCases>
  <TestCase>
    <name>Create admin</name>
    <url>api/users</url>
    <method>POST</method>
    <headers>
      <Content-Type>application/json</Content-Type>
    </headers>
    <content>{"name": "dana", "role": "admin"}</content>
    <expectedResCode>201</expectedResCode>
    <workflowContextParameterMap>
      <newId>id</newId>
      <newRole>role</newRole>
    </workflowContextParameterMap>
    <sequence>1</sequence>
  </TestCase>
  <TestCase>
    <name>Admin was created</name>
    <url>api/users/${newId}</url>
    <method>GET</method>
    <expectedResCode>200</expectedResCode>
    <logicalValidations>
      <string>$newRole == "admin"</string>
      <string>$newId != ""</string>
    </logicalValidations>
    <sequence>2</sequence>
  </TestCase>
</TestCases>
```

Change `"admin"` to `"member"` in the first expression and the second case fails, naming the expression and each variable's value (secrets are masked):

```text
  x  2 logical.xml › Admin was created (9ms)
       Logical Validation failed for ($newRole == "member") with $newRole = "admin"
```

A data-provider case is one test in the console summary and `gatf-junit.xml`, failed when any row failed; each row keeps its own entry in the report. A data-provider case with `numberOfExecutions` above 1 runs without binding a row, so its `logicalValidations` are not checked there.

**Upgrading.** Before 6.0 a false expression did not fail a case whose response had no body (a 204 or no `Content-Type`), and a data-provider case whose first row failed and a later row passed counted as a flaky pass. Both now fail.

See also: [test case model](../reference/test-case-model.md) and [configuration](../reference/configuration.md).

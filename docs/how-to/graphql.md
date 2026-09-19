---
title: Test GraphQL APIs
sidebar_position: 28
---

# Test GraphQL APIs

A test case with a `<graphql>` element is a GraphQL request: GATF builds the POST body from the query, the variables and the operation name, and fails the case when the response carries GraphQL `errors`, even with HTTP 200.

```xml title="tests/graphql-users.xml"
<TestCases>
  <TestCase name="get user" method="POST">
    <url>graphql</url>
    <expectedResCode>200</expectedResCode>
    <graphql>
      <query><![CDATA[query User($id: ID!) { user(id: $id) { id name roles } }]]></query>
      <variables><![CDATA[{"id": "${userId}", "limit": "${pageSize}::int"}]]></variables>
      <operationName>User</operationName>
      <dataNodes>
        <dataNodes>user.name == Alice</dataNodes>
        <dataNodes>user.roles contains admin</dataNodes>
      </dataNodes>
    </graphql>
  </TestCase>
  <TestCase name="unknown field is reported" method="POST">
    <url>graphql</url>
    <graphql>
      <query><![CDATA[{ user(id: "1") { salary } }]]></query>
      <expectErrors>true</expectErrors>
      <errorsContain>
        <errorsContain>Cannot query field "salary"</errorsContain>
      </errorsContain>
    </graphql>
  </TestCase>
</TestCases>
```

- **The query is never templated.** `$id` is GraphQL syntax, and `${...}` in the query is sent as written. Put every value in `variables`: each string value there is resolved on its own (`${userId}`) and stays a JSON string, so a value can never change the query. End a value with `::int`, `::float`, `::bool` or `::json` to send the resolved text as that type.
- **Errors fail the case.** The failure reason is `GraphQLError` and the error lists each GraphQL message with its path and `extensions.code`. Set `expectErrors` (or `errorsContain`) for a negative test; then a response without errors fails.
- **`dataNodes`** are JSONPath checks relative to `data`: `path`, `path == value`, `path != value`, `path contains value`, `path matches regex`, `path isnull`, `path notnull`. `expectedNodes` and `workflowContextParameterMap` still work on the whole response (`$.data.user.id`).
- **`schemaCheck`** (`true`) checks the operation's root fields against the server's schema before the call: one introspection request per endpoint and run, cached, sent with the case's headers. An unknown root field fails the case; deeper mistakes are reported by the server and surfaced as GraphQL errors.
- **`persisted`** (`true`) uses Apollo automatic persisted queries: the first request carries only the query's SHA-256 hash, and if the server answers `PersistedQueryNotFound` (or `PersistedQueryNotSupported`) the request is sent once more with the query. `persistedQueryHash` sends a known hash instead; with a `query` too, it must be that query's hash.
- The case's `method` must be `POST`; `Content-Type` and `Accept` default to `application/json`. Values of variables named like credentials (`password`, `token`, `apiKey`, ...) are masked in the report.
- A GraphQL case cannot have a load engine (`perfConfig.type`) yet: the case fails with a clear message. For load, use a plain case whose `content` is the GraphQL JSON body.

In JSON test files `variables` may be a JSON object:

```json title="tests/graphql-users.json"
[
  {
    "name": "create order",
    "method": "POST",
    "url": "graphql",
    "graphql": {
      "query": "mutation Create($qty: Int!) { createOrder(qty: $qty) { id } }",
      "variables": { "qty": "${qty}::int" },
      "dataNodes": ["createOrder.id notnull"]
    }
  }
]
```

From a UI script, the `graphql` step sends the same request:

```sel title="graphql-step.sel"
graphql 'https://api.example.com/graphql' 'query User($id: ID!) { user(id: $id) { name } }' vars='{"id": "42"}' data='user.name notnull' save=user
```

Postman collections import GraphQL bodies as this request type ([import API tests](import-api-tests.md)): `{{var}}` in the variables becomes `${var}`; `{{var}}` in a query is reported and left as written.

Reference: [test case model](../reference/test-case-model.md#graphqlspec), [`graphql` step](../seleasy/REFERENCE.md#graphql).

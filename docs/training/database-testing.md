---
title: "Module 4c: Database testing"
sidebar_label: "4c. Database testing"
sidebar_position: 8
---

# Module 4c: Database testing

**Track:** Workflow and data · **Time:** 60 minutes (lesson 30, lab 30) · **Lab:** [`database-testing`](https://github.com/sumeetchhetri/gatf/tree/master/sample-project/training/database-testing)

## Objectives

After this module you can:

- declare a data source: a SQL database, MongoDB, or a search, analytics or key-value store;
- assert what an API call wrote, with read-only queries and bound values, including writes that arrive late;
- test the data on its own with `caseType="db"` cases;
- seed data before a run, and in a script snapshot tables and assert the exact rows a step changed.

## Lesson

### Why check the database

An API answer says what the service claims it did. A database check says what it actually stored: the row exists, its columns are right, the event reached the outbox, nothing else changed. GATF runs these checks through **data sources** you declare once in the config, and keeps them safe: every check is read-only, and values reach a query only as bound parameters, never spliced into its text.

### Data sources

A data source has a name, a class and its connection `args`. For SQL:

```json title="gatf-config-sql.json"
{
  "baseUrl": "http://127.0.0.1:8090/",
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "gatfTestDataConfig": {
    "dataSourceList": [
      {
        "dataSourceName": "shopdb",
        "dataSourceClass": "com.gatf.executor.dataprovider.SQLDatabaseTestDataSource",
        "args": ["jdbc:postgresql://localhost:5432/app", "org.postgresql.Driver", "app", "${secret:SHOPDB_PASSWORD}"]
      }
    ]
  }
}
```

The password is a [secret reference](../how-to/secrets.md); GATF masks it in every output. MongoDB, Cassandra and Redis have their own data source classes, and Elasticsearch, OpenSearch, ClickHouse, DynamoDB and Neo4j share `com.gatf.executor.dataprovider.StoreTestDataSource`, which talks to each over its HTTP API with no extra jar. Its `args` are the kind, the base URL, the user, the password (`""` for none) and `key=value` options:

```json title="gatf-config.json"
{
  "baseUrl": "http://127.0.0.1:8090/",
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "gatfTestDataConfig": {
    "dataSourceList": [
      {
        "dataSourceName": "shopstore",
        "dataSourceClass": "com.gatf.executor.dataprovider.StoreTestDataSource",
        "args": ["elasticsearch", "http://127.0.0.1:8090/search", "", "", "allowWrites=true", "queryTimeoutSec=10"]
      }
    ]
  }
}
```

The training shop has such a store at `/search`: it keeps every order it places in an `orders` index, and when an order is cancelled it keeps the document with `"status": "cancelled"`. It understands the common part of the Elasticsearch query DSL (`match_all`, `term`, `terms`, `match`, `range`, `ids` and `bool`), which is all this module needs. `term` is exact; `match` on text is case-insensitive and matches any word in common, a rough stand-in for Elasticsearch's analyzer.

### Assert what an API call wrote

A `dbAssertions` block on an API case runs after the response passes its own checks:

```xml title="tests/01-orders.xml"
<TestCases>
  <TestCase>
    <name>Place an order</name>
    <url>api/orders</url>
    <method>POST</method>
    <headers>
      <Authorization>Bearer ${authToken}</Authorization>
      <Content-Type>application/json</Content-Type>
    </headers>
    <content>{"productId": "p1", "qty": 2}</content>
    <expectedResCode>201</expectedResCode>
    <dbAssertions>
      <DbAssertion>
        <name>the order is in the store</name>
        <dataSource>shopstore</dataSource>
        <collection>orders</collection>
        <query>{"query": {"term": {"_id": ":id"}}}</query>
        <binds>
          <id>$.id</id>
        </binds>
        <rows>== 1</rows>
        <columns>
          <column>status == placed</column>
          <column>qty == 2</column>
          <column>total == 9</column>
        </columns>
      </DbAssertion>
    </dbAssertions>
  </TestCase>
</TestCases>
```

- `query` is the store's own language: SQL for a SQL database (`select status, qty from orders where id = :id`), a filter for MongoDB, the query DSL here. `collection` names the Mongo collection or the index.
- `:id` is a **bind**. `binds` gives it a value: `$.id` reads the response JSON, `${orderId}` uses a variable, and a marker with no entry takes the workflow variable of the same name. The query text itself is never templated, so a value such as `' OR 1=1 --` is compared, never executed.
- `rows` checks the row count (`== 1`, `>= 1`, `== 0`); each `columns` entry checks every returned row (`==`, `!=`, `~` for a regular expression, `>`, `>=`, `<`, `<=`). A search hit's columns are `_id` and its document's fields.
- `within` and `poll` (`<within>10s</within><poll>500ms</poll>`) re-run the query until it holds, for a writer that gets there asynchronously.

A failed check fails the case with `DbAssertionFailed` and says what differed, for example `row 1: status expected == 'cancelled', got 'placed'`. Bound values appear in the report only as their type and length.

### Test the data on its own

A case with `caseType="db"` makes no HTTP call; its checks are the whole case. Use it for data-quality checks and to prove that something did **not** happen:

```xml title="tests/02-store.xml"
<TestCases>
  <TestCase caseType="db">
    <name>No order for the sold-out backpack</name>
    <dbAssertions>
      <DbAssertion>
        <dataSource>shopstore</dataSource>
        <collection>orders</collection>
        <query>count {"query": {"term": {"productId": "p3"}}}</query>
        <columns>
          <column>count == 0</column>
        </columns>
      </DbAssertion>
    </dbAssertions>
  </TestCase>
</TestCases>
```

`count {...}` returns one row with a `count` column; in SQL you would write `select count(*) as n from orders where product_id = 'p3'`.

### Read-only checks, deliberate writes

Assertions and data providers only read: one `SELECT` per SQL check in a read-only transaction that is rolled back, a `find` or `aggregate` for Mongo, a search or count for a store. Writes are for setting data up, and you opt in to them: `allowWrites` on the data source, then a **hook**. A hook with `executeOnStart` runs once before the first test:

```json title="gatf-config-seed.json"
{
  "baseUrl": "http://127.0.0.1:8090/",
  "testCaseDir": "tests",
  "outFilesDir": "out",
  "gatfTestDataConfig": {
    "dataSourceList": [
      {
        "dataSourceName": "shopstore",
        "dataSourceClass": "com.gatf.executor.dataprovider.StoreTestDataSource",
        "args": ["elasticsearch", "http://127.0.0.1:8090/search", "", "", "allowWrites=true"]
      }
    ],
    "dataSourceHooks": [
      {
        "hookName": "seedLegacyOrder",
        "dataSourceName": "shopstore",
        "executeOnStart": true,
        "queryStrs": ["PUT /orders/_doc/legacy-7 {\"productId\": \"p2\", \"qty\": 3, \"total\": 3.75, \"status\": \"shipped\", \"user\": \"legacy-import\"}"]
      }
    ]
  }
}
```

Under an [environment profile](../how-to/environment-profiles.md) marked `"protected": true`, every fixture hook and every `db seed`/`db restore` step is refused, whatever the data source says. Plain hook statements like the `queryStrs` seed above are **not** checked against the profile: on a store data source like `shopstore` they need `allowWrites=true`, so leave that off on any store that points at production; a JDBC data source runs hook statements as given, so don't declare a writing hook in a profile that points at production.

### Fixtures and state diffs (SQL and MongoDB)

For SQL and MongoDB data sources, hooks can load **fixture files** instead of statements: a hook with `"fixture": "seed"` and `"fixtureFiles": ["fixtures/shop.json"]` inserts the rows of `{"orders": [{"id": 1, "status": "NEW"}]}`, `"fixture": "restore"` puts the tables back to the seeded state (name it in a case's `postExecutionDataSourceHookName`), and `"fixture": "teardown"` with `executeOnShutdown` puts the tables back to how they were before the seed. A `.csv` file seeds the table it is named after, and a `.sql` file runs its statements in order.

In a seleasy script, a **snapshot** and a **diff** prove exactly which rows a step changed, and that nothing else did:

```sel title="tests/checkout.sel"
open chrome
db seed shopdb "fixtures/shop.json"
db snapshot shopdb tables orders,payments as before
goto http://127.0.0.1:8090/shop/
click id@checkout
db diff before expect inserted orders 1, updated payments 0
db restore shopdb
```

`db diff` is strict: every change it does not name must be zero. `db assert` and `db query` give a script the same checks as `dbAssertions`. The web console's **Configuration → Data sources** lists each data source (its URL masked) with **Test connection** and a read-only query console. The search and key-value stores have no fixture engine yet: seed them with hook statements, as in the lab.

## Lab

Folder: `sample-project/training/database-testing`. Start the [training shop](index.md#start-the-training-shop): its search store is at `http://127.0.0.1:8090/search`, and `curl -s -X POST http://127.0.0.1:8090/search/orders/_search` lists the orders it holds (none until you place one).

1. From `start/`, run `gatf test`: three cases pass, but nothing checks what the shop stored.
2. In `gatf-config.json`, declare the `shopstore` data source above, with `allowWrites=true`.
3. On **Place an order**, add a `dbAssertions` block: the order's document (its `_id` is the response's `$.id`) is in the `orders` index once, with status `placed`, `qty` 2 and `total` 9.
4. On **Cancel the order**, check that the same document now says `cancelled`: bind `:orderId`, the variable captured from the order.
5. Add a `caseType="db"` case, **No open order left and none for the backpack**, after the cancel (`sequence` 4): count the trainee's orders still in status `placed` (a `bool` filter on `"user": ":user"` and `"status": "placed"`, expect `count == 0`) and the orders for `p3` (`count == 0`).
6. Add the `seedLegacyOrder` hook above to the config and `tests/02-store.xml` with a `caseType="db"` case, **The legacy order was seeded**, that finds one `shipped` order of the user `legacy-import`, with `_id == legacy-7`.
7. Break a check on purpose (expect `placed` after the cancel) and read the failure. Put it back, run `gatf test`: five cases pass.
8. Check your work: `java tools/training/TrainingLabs.java verify database-testing`.

The solution is in `solution/`.

## Self-check

1. Why does `:id` with a `binds` entry beat writing `${id}` into the query?
2. An assertion should pass once a background job has written the row, which takes a few seconds. What do you add?
3. When is `caseType="db"` the right tool?
4. Your seed hook runs against production by mistake. What stops it?
5. A checkout step should change one payment and nothing else. Which steps prove that?

### Answers

1. The bound value is sent as a parameter, never as query text, so it can't change the query; the query text is never templated at all.
2. `<within>10s</within>` (and optionally `<poll>500ms</poll>`): the check re-runs until it holds or time runs out.
3. For checks that need no HTTP call: data quality, migrations, and proving that something was not written.
4. On a store data source, hook statements need `allowWrites=true`, so a production store without it refuses the seed. A JDBC data source has no such switch for hook statements: only leaving the hook out of the production profile stops it. A profile marked `"protected": true` also refuses fixture hooks and `db seed`/`db restore`, but it does not check plain hook statements.
5. `db snapshot` before the step and `db diff ... expect updated payments 1` after it: the diff is strict, so any other change fails it.

## Next

[Module 5: RPA and desktop apps](rpa-and-desktop.md). Going further: [assert database rows](../how-to/database-assertions.md), [database testing](../how-to/database-testing.md) (fixtures, diffs, the console), [query databases safely](../how-to/database-data-sources.md), [search, analytics and key-value stores](../how-to/search-and-nosql-stores.md), [Cassandra and Redis](../how-to/cassandra-and-redis.md).

---
title: Assert database rows
sidebar_position: 48
---

# Assert database rows

Check what an API call or a UI action wrote to the database: the row exists, its columns hold the right values, and an asynchronous writer gets there within a time window. The checks are read-only and run through the data sources you already declare (see [Query databases safely](database-data-sources.md)), so SQL databases and MongoDB work the same way.

## 1. Declare the data source

```json title="gatf-config.json (excerpt)"
{
  "gatfTestDataConfig": {
    "dataSourceList": [{
      "dataSourceName": "shopdb",
      "dataSourceClass": "com.gatf.executor.dataprovider.SQLDatabaseTestDataSource",
      "args": ["jdbc:postgresql://localhost:5432/app", "org.postgresql.Driver", "app", "${secret:env:SHOPDB_PASSWORD}"]
    }]
  }
}
```

## 2. Check the row an API call created

```xml title="tests/orders.xml"
<TestCases>
  <TestCase>
    <name>Create an order</name>
    <url>orders</url>
    <method>POST</method>
    <headers>
      <Content-Type>application/json</Content-Type>
    </headers>
    <content>{"email": "${buyer}", "total": 12.5}</content>
    <expectedResCode>201</expectedResCode>
    <dbAssertions>
      <DbAssertion>
        <name>order row</name>
        <dataSource>shopdb</dataSource>
        <query>select status, email, total from orders where id = :id</query>
        <binds>
          <id>$.id::long</id>
        </binds>
        <rows>== 1</rows>
        <columns>
          <column>status == NEW</column>
          <column>email == ${buyer}</column>
          <column>total == 12.5</column>
        </columns>
      </DbAssertion>
      <DbAssertion>
        <name>outbox event</name>
        <dataSource>shopdb</dataSource>
        <query>select kind from outbox where order_id = :id</query>
        <binds>
          <id>$.id::long</id>
        </binds>
        <rows>&gt;= 1</rows>
        <within>10s</within>
        <poll>500ms</poll>
      </DbAssertion>
    </dbAssertions>
  </TestCase>
  <TestCase caseType="db">
    <name>No order is left in an unknown status</name>
    <dbAssertions>
      <DbAssertion>
        <dataSource>shopdb</dataSource>
        <query>select count(*) as n from orders where status not in ('NEW', 'PAID', 'SHIPPED')</query>
        <columns>
          <column>n == 0</column>
        </columns>
      </DbAssertion>
    </dbAssertions>
  </TestCase>
</TestCases>
```

- The assertions run after the response passes its own checks; if the case already failed they are reported as skipped.
- `binds` give the query's `:name` markers their values. `$.id` reads the response JSON and keeps its type; any other value is templated (`${orderId}`); `::long`, `::int`, `::decimal`, `::double`, `::bool` and `::string` convert it (Postgres won't compare a text value with a number column). A marker with no entry takes the workflow variable of that name.
- `caseType="db"` makes a case with no HTTP call: use it for data-quality or migration checks.
- A Mongo data source takes a `collection` and a JSON filter (`find`) or pipeline (`aggregate`) as the `query`, with `":name"` string values as markers; columns may be dotted paths (`address.city`) or JSONPath (`$.items[0].sku`).

## 3. Check a row after a UI action

```sel title="checkout.sel"
open chrome
goto https://shop.example.com/checkout
click id@place-order
db query shopdb "select id from orders where email = :buyer order by id desc" into placed
db assert shopdb "select status from orders where email = :buyer" rows >= 1 column status ~ "NEW|PAID" within 5s
```

`db query` stores the rows in a script variable (`$v{placed[0].ID}`); `db assert` fails the step when the checks don't hold. See the [seleasy reference](../seleasy/REFERENCE.md#database-assertions) for every option.

## What you see when a check fails

The case fails with `DbAssertionFailed`. The report's error text shows the query (masked), the bound values, what was expected and the first rows that came back, for example `row 1: status expected == 'NEW', got 'BROKEN'`. In the web console the API result has a **Database checks** table. A polled check that never holds says `not satisfied within 10s (21 attempts)` with the last mismatch.

## Rules worth knowing

- **Read-only.** One `SELECT` / `WITH ... SELECT` / `VALUES` query per check, run in a read-only transaction that is rolled back; Mongo runs `find` or `aggregate` and refuses `$out` / `$merge`. Known side-effecting functions (`nextval`, `NEXT VALUE FOR`, `setval`, `file_write`, `csvwrite`, large-object and file I/O) are refused, because some databases (H2) ignore the read-only flag and a rollback does not undo them. For a hard guarantee, give the data source a read-only database user. Seed and clean up with data-source hooks or `dsq`.
- **The query is never templated.** `${...}` in a query stays text; values go in as binds, so a value such as `' OR 1=1 --` is compared, never executed. Expected values in `columns` do accept `${...}`.
- **Quote a value to compare text.** `zip == 1234` compares numbers (`01234` passes); `zip == '01234'` compares text. `!=` and `!~` pass on NULL.
- **The report shows binds masked**, as type and length (`id = Integer(4)`), never the value.
- **Not on gRPC or WebSocket/SSE cases yet.** Those cases refuse a `dbAssertions` block at load time; put the checks in a following `caseType="db"` case.
- **Errors fail at once.** A broken query, an unknown `:name`, an unknown data source or a custom data source without a database provider fails the check without polling.
- **Credentials are masked** in the report, logs and errors, including resolved `${secret:...}` values.
- **Narrow queries.** A check fetches at most 10000 rows and shows the first 5 (`showRows`).

The full field list is in the [case model reference](../reference/test-case-model.md).

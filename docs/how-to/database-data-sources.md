---
title: Query databases safely
sidebar_position: 30
---

# Query databases safely

Read test data from SQL or MongoDB, seed and clean up with hooks, and pass values as **bound parameters** instead of splicing them into the query text.

## 1. Start a database

```bash
docker run --rm -d --name gatf-pg -p 5432:5432 -e POSTGRES_USER=app -e POSTGRES_PASSWORD=app-local-only postgres:16
```

## 2. Declare the data source, a seed hook and a provider

```json title="gatf-config.json (excerpt)"
{
  "gatfTestDataConfig": {
    "globalVariables": { "customer": "acme" },
    "dataSourceList": [{
      "dataSourceName": "shopdb",
      "dataSourceClass": "com.gatf.executor.dataprovider.SQLDatabaseTestDataSource",
      "args": ["jdbc:postgresql://localhost:5432/app", "org.postgresql.Driver", "app", "app-local-only"],
      "poolSize": 2,
      "queryTimeoutSec": 30
    }],
    "dataSourceHooks": [{
      "hookName": "seed",
      "dataSourceName": "shopdb",
      "executeOnStart": true,
      "queryStrs": [
        "create table if not exists orders(id int primary key, customer text, status text)",
        "insert into orders values (1, 'acme', 'NEW'), (2, 'acme', 'PAID') on conflict do nothing"
      ]
    }],
    "providerTestDataList": [{
      "providerName": "acmeOrders",
      "dataSourceName": "shopdb",
      "queryStr": "select id, status from orders where customer = :customer order by id",
      "providerProperties": "orderId,orderStatus",
      "enabled": true
    }]
  }
}
```

`:customer` is a **bind marker**: GATF sends the query as a `PreparedStatement` and binds the value of the workflow variable `customer`. A value such as `' OR 1=1 --` is compared as text; it can't change the query.

## 3. Use it from seleasy

```sel title="orders.sel"
open chrome
#sql shopdb "select id, status from orders where customer = :customer" "id,status"
{
	goto https://shop.example.com/orders/${id}
}
dsq shopdb "update orders set status = 'SEEN' where customer = :customer"
```

`dsq` runs a write; the `#mongo` loop takes a single-quoted JSON filter, as in the [reference](../seleasy/REFERENCE.md#database-binds). In seleasy, `:name` resolves the same variables `${name}` would (provider columns, top-level and global variables), then script variables (`$v{name}`).

## Rules worth knowing

- **Bind, don't splice.** `${name}` inside a query is still replaced as text before the query runs. That is fine for table or column names you control, and unsafe for values: use `:name` for values.
- **Markers are recognised outside quotes and comments only.** `'10:30'`, `a::int` casts, `:=` and a `:` glued to a word are left alone. An unknown `:name` is left as text, so existing SQL keeps working, and the database reports it if it was meant as a bind. The flip side: if a variable happens to share the name of literal text (Oracle `:new` in a trigger body, a Mongo value `":admin"`), that text is bound; rename the variable.
- **Mongo binds** are whole string values: in `{"customer": ":customer"}` the value is replaced after the JSON is parsed, so a bound value can never add an operator.
- **Errors fail.** A broken query fails the step or the test case with the database's message. A failing `preExecutionDataSourceHookName` hook fails its case. Start-up, shutdown and post-execution hook errors are logged with the reason.
- **Every column type maps.** UUID, JSON, arrays, CLOB and BLOB (base64) now come back as text; Mongo sub-documents and arrays come back as JSON. Use dotted paths (`address.city`) in a `#mongo` property list.
- **Credentials are masked.** JDBC URLs, passwords and Mongo user info show as `****` in logs, reports and errors.
- **Pooling.** `poolSize` connections are opened at start and validated before each use. A query that finds none free within `newResourceCheckoutTimeMs` opens a temporary connection, closed when the query ends. Every data source is closed at shutdown.

See also: [Data-driven tests](../guide/concepts/data-providers.md), the [configuration reference](../reference/configuration.md#gatftestdatasource) and the [seleasy reference](../seleasy/REFERENCE.md#database-binds).

---
title: Database testing
sidebar_position: 55
---

# Database testing

Seed a database from fixture files, prove which rows a test changed, and put the tables back afterwards. This builds on [Query databases safely](database-data-sources.md) (data sources and bound values).

## 1. Start a database

```bash
docker run --rm -d --name gatf-pg -p 5432:5432 -e POSTGRES_USER=app -e POSTGRES_PASSWORD=app-local-only postgres:16
docker exec -i gatf-pg psql -U app -c "create table orders(id int primary key, customer text, status text); create table payments(id int primary key, order_id int, state text)"
```

## 2. Let fixtures write to the data source

Writes are off by default. Set `allowWrites: true` on the data source. Under an [environment profile](environment-profiles.md) marked `"protected": true` every fixture write is refused, whatever the data source says, so a fixture can never touch production.

```json title="gatf-config.json (excerpt)"
{
  "gatfTestDataConfig": {
    "dataSourceList": [{
      "dataSourceName": "shopdb",
      "dataSourceClass": "com.gatf.executor.dataprovider.SQLDatabaseTestDataSource",
      "args": ["jdbc:postgresql://localhost:5432/app", "org.postgresql.Driver", "app", "app-local-only"],
      "allowWrites": true
    }],
    "dataSourceHooks": [
      { "hookName": "seedShop", "dataSourceName": "shopdb", "fixture": "seed",
        "fixtureFiles": ["fixtures/shop.json"], "executeOnStart": true },
      { "hookName": "resetShop", "dataSourceName": "shopdb", "fixture": "restore" },
      { "hookName": "dropShop", "dataSourceName": "shopdb", "fixture": "teardown", "executeOnShutdown": true }
    ]
  }
}
```

`seedShop` seeds once per run and `dropShop` puts the tables back to how they were before the seed. Name `resetShop` in a case's `postExecutionDataSourceHookName` to reset the tables to the seeded state after that case.

## 3. Write a fixture

```json title="fixtures/shop.json"
{
  "orders":   [{ "id": 1, "customer": "acme", "status": "NEW" }],
  "payments": [{ "id": 10, "order_id": 1, "state": "PENDING" }]
}
```

A `.csv` file (header row; an empty unquoted field is NULL) seeds the table named after the file, and a `.sql` file runs its statements in order. Values are bound, never spliced into SQL.

## 4. Assert the row-level change in a script

```sel title="tests/checkout.sel"
db seed shopdb "fixtures/shop.json"
db snapshot shopdb tables orders,payments as before
goto https://shop.example.com/orders/1/pay
click id@pay
db diff before expect inserted orders 0, updated payments 1
db restore shopdb
```

`db diff` compares rows by primary key and is strict: every change it does not name must be zero, so the step also proves nothing else changed. On a failure it lists the expected and actual counts and the first rows involved, with secrets masked. Give a key yourself as `orders(id)` or `lines(order_id+line_no)` when a table has none.

## 5. Explore from the console

In the app, **Configuration → Data sources** lists each data source (the URL masked, never the password), with **Test connection** and a read-only **Query console**: one SELECT (or a MongoDB filter or pipeline), at most 500 rows and 60 seconds. Anything else is refused before it reaches the database.

## Limits

- Start-up seed hooks run only in a real run; validating a script, the generate gate and the debugger never write.
- A `.sql` fixture tracks the tables its `INSERT INTO`, `UPDATE`, `DELETE FROM` and `TRUNCATE TABLE` statements name (unquoted). List any other table with `tables`.
- Table names must be plain identifiers (`orders`, `shop.orders`); a quoted, case-sensitive name is not supported.
- A restore never writes generated columns. An identity column declared `GENERATED ALWAYS` can't be re-inserted, so a deleted row in such a table can't be restored.
- A restore is not one transaction. If it stops part-way, run it again: it works from a fresh diff.
- The console refuses side-effecting functions it knows (file, sequence and OS functions). Point it at a read-only database user all the same.

Syntax: [Database fixtures & state diff](../seleasy/REFERENCE.md#database-fixtures--state-diff).

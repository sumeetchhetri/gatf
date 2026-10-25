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

In the app, **Configuration → Data sources** lists each data source with its kind (`jdbc`, `mongo`, `cassandra`, `redis`, `valkey`, `opensearch`, ...; the URL masked, never the password), with **Test connection** and a read-only **Query console**: one SELECT (or a MongoDB filter or pipeline), at most 500 rows and 60 seconds. Anything else is refused before it reaches the database. The console queries jdbc and mongo data sources; check the other stores with `db` steps and [database assertions](database-assertions.md).

## 6. Other stores

The same steps and hooks work on every built-in store. A "table" is the store's unit and a "row" its record:

| Kind | Table | Row and key | Seed | Clean |
|---|---|---|---|---|
| `cassandra` | `table` (with the `keyspace` option) or `keyspace.table` | a CQL row; the partition and clustering columns | prepared `INSERT` | `DELETE` by key, or `TRUNCATE` |
| `redis`, `valkey` | one key | string `{value}`, hash `{field, value}`, list `{index, value}`, set `{member}`, zset `{member, score}` | `SET`, `HSET`, `RPUSH`, `SADD`, `ZADD` | `DEL`, `HDEL`, `SREM`, `ZREM` on the listed keys only |
| `elasticsearch`, `opensearch` | one index | a document; `_id` | `_bulk` with `refresh=true` | `_bulk` delete by `_id` |
| `clickhouse` | `table` or `db.table` | a row; only a key you name (`events(id)`) | `INSERT … FORMAT JSONEachRow` | `ALTER TABLE … DELETE` (waits for the mutation), or `TRUNCATE` |
| `dynamodb` | a table | an item; the table's key schema | `BatchWriteItem` (an unprocessed item fails the seed) | `DeleteItem` by key |
| `neo4j` | a node label, plus `<Label>:rels` for a keyed label's relationships | a node's properties; only a key you name (`Person(id)`) | `UNWIND … CREATE` | `DETACH DELETE` by key; a relationship by its ends, type and properties |

Writes need `allowWrites: true` on the data source, as above. The Redis, Valkey, search, ClickHouse, DynamoDB and Neo4j data sources also have their own `allowWrites=true` argument, the switch for hooks and `dsq`, and a fixture write needs it too. Cassandra has no such argument, so on Cassandra the data source flag alone gates fixture writes. Neo4j queries and assertions stay read-only: fixtures write through a separate path that only accepts `CREATE`, `MERGE`, `SET` and `DELETE` on nodes and relationships, never a procedure, `LOAD CSV`, schema or admin command.

One fixture per store, each seeded with `db seed {dsn} "fixtures/<file>"`:

```json title="fixtures/cache.json (redis or valkey)"
{
  "user:1":     [{ "field": "name", "value": "Ada" }, { "field": "plan", "value": "pro" }],
  "visits":     [{ "value": "41", "ttl": 3600 }],
  "queue:jobs": [{ "type": "list", "value": "a" }, { "type": "list", "value": "b" }],
  "tags:1":     [{ "member": "vip" }],
  "board":      [{ "member": "ada", "score": 10 }]
}
```

```json title="fixtures/orders-index.json (elasticsearch or opensearch)"
{ "orders": [{ "_id": "1", "customer": "acme", "total": 10 }, { "_id": "2", "customer": "zeta", "total": 5 }] }
```

```json title="fixtures/events.json (clickhouse)"
{ "events": [{ "id": 1, "kind": "signup", "at": "2026-11-23 10:00:00" }] }
```

```json title="fixtures/carts.json (dynamodb)"
{ "carts": [{ "user": "ada", "line": 1, "sku": "s1", "meta": { "gift": false } }] }
```

```json title="fixtures/people.json (neo4j)"
{ "Person": [{ "id": 1, "name": "Ann" }, { "id": 2, "name": "Bob" }] }
```

```json title="fixtures/lines.json (cassandra)"
{ "lines": [{ "cart": "c1", "line": 1, "sku": "a", "tags": ["x"] }] }
```

A script that diffs several stores after one checkout:

```sel title="tests/checkout-stores.sel"
db seed cache "fixtures/cache.json"
db seed search "fixtures/orders-index.json"
db seed graph "fixtures/people.json" tables Person(id)
db snapshot cache tables user:1,board as kv
db snapshot search tables orders as docs
db snapshot graph tables Person(id) as people
goto https://shop.example.com/orders/1/pay
click id@pay
db diff kv expect updated user:1 1
db diff docs expect updated orders 1
db diff people expect none
db teardown cache
db teardown search
db teardown graph
```

Redis/Valkey rules: a row's type is inferred (`field` makes a hash, `member` with `score` a zset, `member` a set, `value` a string) except for a list, which needs `"type": "list"`. `ttl` (seconds) is set after the write. A snapshot reads only the keys it names: no `KEYS`, `SCAN` or `FLUSH*`, ever.

Redis/Valkey TTLs: a snapshot records each key's TTL (`PTTL`). A restore or teardown puts a key's TTL back: the same expiry time with `PEXPIRE`, or `PERSIST` for a key that had none. A key whose recorded expiry has passed by then is deleted, as Redis would have done. `db diff` ignores TTLs unless the data source says `"compareTtl": true`; then a TTL that was added, removed or moved by more than a second counts as one updated row of that key, shown as `ttl: 30000 ms -> none`:

```json title="gatf-config.json (excerpt)"
{ "dataSourceName": "cache", "dataSourceClass": "com.gatf.executor.dataprovider.RedisTestDataSource",
  "args": ["nodes=localhost:6379", "allowWrites=true"], "allowWrites": true, "compareTtl": true }
```

```sel title="tests/session-ttl.sel"
db snapshot cache tables sess:1 as s
click id@remember-me
db diff s expect updated sess:1 1
```

Neo4j relationships: for each label you name with a key, `<Label>:rels` tracks the relationships from its nodes to nodes of another keyed label in the same step (`db snapshot graph tables Person(id),Company(cid) as g` also tracks `Person:rels` and `Company:rels`). A row is one relationship: `_type`, `_start` and `_end` (the two nodes' keys), `_endLabel`, and the relationship's properties. Expect them like any table (`db diff g expect inserted Person:rels 1`), and `db restore graph tables Person` restores `Person:rels` with it. A restore re-creates a deleted relationship after its nodes, deletes one the test added, and replaces one whose properties changed. Restoring a label also restores the relationships that point to it (`db restore graph tables Company` brings back a deleted company's incoming `WORKS_AT`). A node with two tracked labels has its relationships listed under the first label in the step.

## Limits

- Start-up seed hooks run only in a real run; validating a script, the generate gate and the debugger never write.
- A `.sql` fixture tracks the tables its `INSERT INTO`, `UPDATE`, `DELETE FROM` and `TRUNCATE TABLE` statements name (unquoted). List any other table with `tables`.
- Table names must be plain identifiers (`orders`, `shop.orders`); a quoted, case-sensitive name is not supported.
- A restore never writes generated columns. An identity column declared `GENERATED ALWAYS` can't be re-inserted, so a deleted row in such a table can't be restored.
- A restore is not one transaction. If it stops part-way, run it again: it works from a fresh diff.
- The console refuses side-effecting functions it knows (file, sequence and OS functions). Point it at a read-only database user all the same.
- Search indices are refreshed before each snapshot, so documents the application wrote are seen (if the user may not refresh, the snapshot reads without it); an index that doesn't exist yet is an empty snapshot. Teardown deletes an index the seed created (missing before the seed, there after it); an index that existed before the seed is only emptied back to its earlier documents.
- ClickHouse primary keys need not be unique, so GATF never assumes one: name a key (`events(id)`) to see updates, otherwise rows are compared whole and a restore empties the table and writes it back.
- Neo4j fixtures seed nodes. Relationships are tracked only between nodes of labels named with a key in the same step (two `db seed` steps don't link their labels); a relationship to or from any other node is not. Name a key (`Person(id)`) for a label that has nodes before the seed: a restore then only touches nodes that changed, and an update keeps a node's relationships and other labels. Without a key, a restore deletes every node of the label and creates the recorded ones again, so it is refused when any node of the label has a relationship or a second label. A pre-existing node that the test deletes comes back with its properties, the fixture's label and its tracked relationships only. Parallel relationships of one type between the same two nodes are told apart by their properties.
- DynamoDB sets (`SS`, `NS`, `BS`) and binary (`B`) values keep their type through a snapshot and a restore.
- Cassandra and DynamoDB seeds overwrite an existing row with the same key (they upsert); the teardown puts the original row back.
- Redis TTLs are compared to the nearest second, and only with `"compareTtl": true`; times are taken on the GATF machine's clock.
- Redis keys, Neo4j labels, search indices, MongoDB collections and ClickHouse and DynamoDB tables are case-sensitive: `User` and `user` are two tables. MongoDB collection names used to be tracked ignoring case (`Users` and `users` as one collection); they are now tracked as written. JDBC and Cassandra names are tracked ignoring case, as before. So on the case-sensitive stores one step can list `Users,users` as two tables (`db seed`, `db snapshot`, `db restore`, `db diff`). On JDBC and Cassandra such a step fails when it runs (`table users is listed twice`); listing the exact same name twice is a parse error on every store.

Syntax: [Database fixtures & state diff](../seleasy/REFERENCE.md#database-fixtures--state-diff).

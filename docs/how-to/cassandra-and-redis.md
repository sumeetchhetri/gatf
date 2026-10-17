---
title: Test against Cassandra and Redis
sidebar_position: 53
---

# Test against Cassandra and Redis

Read test data from Cassandra (or ScyllaDB) and Redis, seed them with hooks, and loop over their rows, with values **bound**, never spliced into the CQL or the Redis command.

## 1. Start the stores and get the drivers

```bash
docker run --rm -d --name gatf-cass -p 9042:9042 cassandra:4.1
docker run --rm -d --name gatf-redis -p 6379:6379 redis:7-alpine redis-server --user "default off" --user "app on >app-local-only ~* &* +@all"
```

GATF doesn't bundle the drivers. It loads them from the project class path, as it loads a JDBC driver:

- **Maven plugin:** add `org.apache.cassandra:java-driver-core` (4.x; or ScyllaDB's `com.scylladb:java-driver-core`) and `redis.clients:jedis` (5.x) as test dependencies of the project.
- **`gatf` launcher:** copy the jars with their dependencies into a folder (`mvn dependency:copy-dependencies -DoutputDirectory=drivers`) and point the data source's `driverPath` at it.

## 2. Declare the data sources, a seed hook and a provider

```json title="gatf-config.json (excerpt)"
{
  "gatfTestDataConfig": {
    "globalVariables": { "customer": "acme" },
    "dataSourceList": [{
      "dataSourceName": "cass",
      "dataSourceClass": "com.gatf.executor.dataprovider.CassandraTestDataSource",
      "args": ["contactPoints=localhost:9042", "datacenter=datacenter1", "keyspace=shop", "driverPath=drivers"]
    }, {
      "dataSourceName": "cache",
      "dataSourceClass": "com.gatf.executor.dataprovider.RedisTestDataSource",
      "args": ["nodes=localhost:6379", "user=app", "password=${secret:env:REDIS_PASSWORD}", "allowWrites=true", "driverPath=drivers"]
    }],
    "dataSourceHooks": [{
      "hookName": "seedCache",
      "dataSourceName": "cache",
      "executeOnStart": true,
      "queryStrs": ["HSET user:1 status ACTIVE name Ada", "SADD tags new vip"]
    }],
    "providerTestDataList": [{
      "providerName": "acmeOrders",
      "dataSourceName": "cass",
      "queryStr": "select id, status from orders where customer = :customer",
      "providerProperties": "orderId,orderStatus",
      "enabled": true
    }, {
      "providerName": "user1",
      "dataSourceName": "cache",
      "queryStr": "HGETALL user:1",
      "providerProperties": "status,name",
      "enabled": true
    }]
  }
}
```

Args are `key=value` pairs, and `${secret:…}` refs resolve in them. A misspelt key fails the run.

| Cassandra key | Meaning |
|---|---|
| `contactPoints` | `host[:port]` list, port 9042 by default (required) |
| `datacenter`, `keyspace` | the local data center (driver 4 needs it) and the default keyspace |
| `user`, `password` | plain-text authentication |
| `consistency` | reads, `LOCAL_ONE` by default; `writeConsistency` (hooks) is `LOCAL_QUORUM` by default |
| `pageSize`, `queryTimeoutSec` | rows fetched per page (500), statement timeout |

| Redis key | Meaning |
|---|---|
| `nodes` | `host[:port]` list, port 6379 by default (required); `rediss://` turns TLS on |
| `mode`, `master` | `standalone` (default), `sentinel` (with `master=<name>`) or `cluster` |
| `db`, `user`, `password` | database index, ACL user and password; `sentinelUser` / `sentinelPassword` / `sentinelTls` for the sentinels |
| `allowWrites` | `true` lets hooks write; without it only read commands run |
| `timeoutMs` | connect and socket timeout, 2000 by default |

**Valkey** speaks the Redis protocol, so it runs on the same provider (kind `valkey`, Jedis as the client) with the same keys and the same read and write command lists. Use `com.gatf.executor.dataprovider.ValkeyTestDataSource`, or `valkey` as the kind of a `StoreTestDataSource`; `valkey://` and `valkeys://` (TLS) prefixes work in `nodes`:

```json title="gatf-config.json (excerpt)"
{
  "gatfTestDataConfig": {
    "dataSourceList": [{
      "dataSourceName": "valkey",
      "dataSourceClass": "com.gatf.executor.dataprovider.ValkeyTestDataSource",
      "args": ["nodes=valkey://localhost:6379", "password=${secret:env:VALKEY_PASSWORD}", "allowWrites=true", "driverPath=drivers"],
      "allowWrites": true
    }]
  }
}
```

`allowWrites=true` in `args` lets hooks and `dsq` write; `"allowWrites": true` on the data source lets [fixtures](database-testing.md#6-other-stores) write. A fixture write needs both.

Both take `tls=true`, `truststore` / `truststorePassword` (a private CA), `keystore` / `keystorePassword` (client certificates) and `driverPath`. With TLS the server certificate must match the host name; `hostnameValidation=false` turns that off for a test cluster reached by IP address.

## 3. Use them from seleasy

```sel title="orders.sel"
open chrome
#sql cass "select id, status from orders where customer = :customer" "id,status"
{
	goto https://shop.example.com/orders/${id}
}
#sql cache "HGETALL user:1" "status"
{
	goto https://shop.example.com/users/1?status=${status}
}
dsq cache "SET last-run :customer"
```

The `#sql` loop reads from any of these data sources and `dsq` runs a hook statement.

## How rows look

- **Cassandra:** one row per CQL row. `uuid`, `timestamp`, `inet` and the other non-number types come back as text, `blob` as base64, and collections as lists and maps. Text values bind to the column's type (`"42"` to an `int`, `"[1,2]"` to a `list<int>`).
- **Redis:** `GET`, `HGET`, `TTL`, `EXISTS` and other single values give one row with a `value` column (none for a missing key). `HGETALL` gives one row whose columns are the hash fields. `LRANGE`, `ZRANGE`, `SMEMBERS` (sorted) and `MGET` give one row per element, with `value` and `score` columns for `WITHSCORES`.
- **Variables:** variables that all name columns or hash fields map by name; otherwise they map by position. `sourceProperties` picks the columns explicitly.

## Rules worth knowing

- **Reads only, except hooks.** Providers, loops and assertions run one CQL `SELECT`, or one Redis read command (`GET`, `MGET`, `HGET`, `HGETALL`, `LRANGE`, `SMEMBERS`, `ZRANGE`, `TTL`, `EXISTS`, ...). Hooks and `dsq` may write: any CQL statement, and on Redis only `SET`, `DEL`, `HSET`, `SADD`, `ZADD` and the other common writes, with `allowWrites=true`. `FLUSHALL`, `CONFIG`, `EVAL` and `KEYS` are always refused.
- **Bind, don't splice.** `:name` and `?` are bound. In Redis a whole argument is a marker (`HGET :key status`), and the bound value stays one argument, spaces and line breaks included. `${name}` is still replaced as text first.
- **Per-query options** go in a leading hint on CQL: `/*+ consistency=QUORUM pageSize=100 timeout=5 */ select ...`.
- **One session per data source.** Cassandra start-up is slow, so the session opens once and is shared; it closes at shutdown.
- **Credentials are masked** in logs, reports and errors, the server's error messages included. Put them in `user=` / `password=`: credentials in `contactPoints` or `nodes` are refused.
- **Connections are checked at start-up.** A wrong address or password fails the data source when the run starts, not at the first query.

To seed these stores from fixture files and diff their state, see [Database testing](database-testing.md#6-other-stores).

See also: [Query databases safely](database-data-sources.md), [Secrets](secrets.md) and the [configuration reference](../reference/configuration.md#gatftestdatasource).

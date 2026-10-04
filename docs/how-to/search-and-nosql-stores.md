---
title: Query search, analytics and key-value stores
sidebar_position: 54
---

# Query search, analytics and key-value stores

Read test data from, and check results in, Elasticsearch, OpenSearch, ClickHouse, DynamoDB and Neo4j. GATF talks to each one over its HTTP API with the JDK client: no vendor SDK, no extra jar. Values are always sent as **bound parameters**, never spliced into the query.

## 1. Start a store

```bash
docker run --rm -d --name gatf-es -p 9200:9200 -e discovery.type=single-node -e xpack.security.enabled=false \
  docker.elastic.co/elasticsearch/elasticsearch:8.15.3
```

## 2. Declare the data source, a seed hook and a provider

Every store uses one class, `com.gatf.executor.dataprovider.StoreTestDataSource`. Its `args` are the kind, the base URL, the user, the password (`""` for none, or a `${secret:...}` reference), then `key=value` options.

```json title="gatf-config.json (excerpt)"
{
  "gatfTestDataConfig": {
    "globalVariables": { "customer": "acme" },
    "dataSourceList": [{
      "dataSourceName": "search",
      "dataSourceClass": "com.gatf.executor.dataprovider.StoreTestDataSource",
      "args": ["elasticsearch", "http://localhost:9200", "", "", "allowWrites=true", "queryTimeoutSec=30"]
    }],
    "dataSourceHooks": [{
      "hookName": "seed",
      "dataSourceName": "search",
      "executeOnStart": true,
      "queryStrs": [
        "PUT /orders/_doc/1?refresh=true {\"customer\": \":customer\", \"status\": \"NEW\"}",
        "PUT /orders/_doc/2?refresh=true {\"customer\": \":customer\", \"status\": \"PAID\"}"
      ]
    }],
    "providerTestDataList": [{
      "providerName": "acmeOrders",
      "dataSourceName": "search",
      "args": ["orders"],
      "queryStr": "{\"query\": {\"term\": {\"customer.keyword\": \":customer\"}}}",
      "providerProperties": "_id,status",
      "enabled": true
    }]
  }
}
```

The provider's `args[0]` is the **target**: the index (Elasticsearch, OpenSearch) or the table (DynamoDB). `providerProperties` are the variable names; each reads the column of the same name, or the matching path in `sourceProperties` (`address.city`). Provider queries are read-only. `:customer` is a bind: the whole string value is replaced by the variable after the JSON is parsed, so a value can never add a clause.

## The stores

| Kind | URL | Read (`queryStr`) | Binds |
|---|---|---|---|
| `elasticsearch`, `opensearch` | `http://host:9200` | Query DSL `{...}` (one row per hit: `_id`, `_index`, `_score`, then the source fields); `{"size": 0, "aggs": ...}` gives one row with `_total` and one column per aggregation; `count {...}` gives `count`; `SELECT ...` runs SQL | `":name"` string values; `?` and `:name` in Elasticsearch SQL. OpenSearch SQL has no parameters, so a bound SQL query is refused |
| `clickhouse` | `http://host:8123` | One `SELECT` / `WITH` / `SHOW` / `DESCRIBE` statement; `FORMAT JSON` is added | `{name:Type}` (native), `?`, `:name` |
| `dynamodb` | `https://dynamodb.<region>.amazonaws.com` or `http://localhost:8000` | `GetItem {...}`, `Query {...}`, `Scan {...}`, `BatchGetItem {...}`, or a PartiQL `SELECT` | `":name"` values (as text, so `{"N": ":qty"}` works); a `:name` in `KeyConditionExpression` / `FilterExpression` is filled from the variable; `?` / `:name` in PartiQL |
| `neo4j` | `http://host:7474` | One read-only Cypher statement; each `RETURN` column is a column | Cypher's `$name` |

DynamoDB example, with the key value bound from a variable:

```text
Query {"KeyConditionExpression": "pk = :customer AND sk > :since"}
```

## Options

| Option | Stores | Meaning |
|---|---|---|
| `allowWrites=true` | ES, OpenSearch, ClickHouse, DynamoDB | Lets hooks and the `dsq` step write. Off by default; Neo4j never writes. |
| `queryTimeoutSec`, `connectTimeoutSec` | all | Per-request and connect timeouts in seconds. |
| `apiKey` | ES, OpenSearch | Sent as `Authorization: ApiKey ...` instead of basic auth. Masked. |
| `database` | ClickHouse, Neo4j | Database name (Neo4j default `neo4j`). |
| `setting.<name>` | ClickHouse | A ClickHouse setting on every request, e.g. `setting.max_execution_time=10`. |
| `readonlySetting=false` | ClickHouse | For a user whose profile is already `readonly=1`: send no `readonly=2` and no default setting with reads (such a user can't change settings, so leave out `setting.*` too). |
| `region`, `sessionToken` | DynamoDB | Region (taken from an AWS endpoint host when omitted) and STS session token. User and password are the access key id and secret key; when the user is empty, `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` and `AWS_SESSION_TOKEN` are used. |

## Writes for seeding

With `allowWrites=true`, a hook statement is the store's own write:

- Elasticsearch / OpenSearch: `<PUT|POST|DELETE> /<path> [json]`, or `POST /_bulk` followed by NDJSON lines. The path starts with one explicit index name (no wildcard, list or `_all`), or with `_bulk`, `_index_template` or `_component_template`; cluster settings are refused.
- ClickHouse: one SQL statement (`INSERT`, `CREATE TABLE`, ...); the count is `written_rows`.
- DynamoDB: `PutItem`, `UpdateItem`, `DeleteItem`, `BatchWriteItem`, `TransactWriteItems`, `CreateTable`, `DeleteTable`, or a PartiQL `INSERT` / `UPDATE` / `DELETE`. Unprocessed batch items fail the hook.

## Rules worth knowing

- **Read-only means read-only.** Provider queries and SQL/Cypher reads refuse anything that writes, and ClickHouse reads also carry `readonly=2`, which the server enforces. Neo4j requests carry `access-mode: READ`, which only routes in a cluster; for a server-side guarantee, give the data source a user with the `reader` role.
- **Errors fail.** An HTTP error, a store error or bad JSON fails the step or case with the store's message (shortened and masked).
- **Credentials are masked.** Passwords, API keys, secret keys and session tokens never appear in logs, reports or errors. Credentials go in headers, never in the URL; redirects are not followed.
- **Paging and counts.** A query DSL search returns `size` hits (the store's default is 10, so set `size` for more); `_total` is exact because `track_total_hits` is sent. Elasticsearch SQL cursors and DynamoDB pages are followed up to the query's row limit (a DynamoDB request with its own `Limit` reads one page); OpenSearch SQL returns its first page.

See also: [Query databases safely](database-data-sources.md) and the [configuration reference](../reference/configuration.md#gatftestdatasource).

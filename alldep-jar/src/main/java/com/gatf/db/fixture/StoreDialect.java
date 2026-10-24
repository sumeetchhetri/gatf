/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.db.fixture;

import java.util.List;
import java.util.Map;

import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.JdbcDbProvider;

/**
 * Δ201: how fixtures, snapshots and restores talk to one kind of store, entirely through the Δ184 {@link DbProvider}
 * SPI ({@code query} / {@code execute} with bound values). JDBC and MongoDB have one; a store whose provider can't
 * write rows (or has no dialect yet) gets a clear error instead of a guess.
 *
 * <p>Δ213 (E2 closed): every built-in store has one: Cassandra/ScyllaDB, Redis/Valkey, Elasticsearch/OpenSearch,
 * ClickHouse, DynamoDB and Neo4j. A "table" is the store's unit (a table, an index, a Redis key, a node label) and a
 * "row" its record (a row, a document, a hash field or list element, an item, a node).
 */
public interface StoreDialect {

    /** Rows cap for one snapshot; a bigger table is refused (snapshots are for test tables). */
    int MAX_SNAPSHOT_ROWS = 10_000;

    /** Every row of {@code table}, with {@code key} (empty = look it up; still empty = keyless). */
    TableSnapshot snapshot(DbProvider p, String table, List<String> key);

    /** Inserts one row/document; values are bound. */
    void insert(DbProvider p, String table, Map<String, Object> row);

    /** Deletes the row(s) whose {@code key} columns equal {@code row}'s. */
    void delete(DbProvider p, String table, List<String> key, Map<String, Object> row);

    /** Sets {@code columns} of the row identified by {@code key} to {@code row}'s values. */
    void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row);

    /** Deletes every row of the table. */
    void deleteAll(DbProvider p, String table);

    /** Runs one statement from a {@code .sql} fixture. */
    void statement(DbProvider p, String sql);

    /**
     * Δ213: inserts several rows of one table, in order. Stores with a batch write ({@code _bulk}, JSONEachRow,
     * BatchWriteItem, UNWIND) override it; the default is one {@link #insert} per row.
     */
    default void insertAll(DbProvider p, String table, List<Map<String, Object>> rows) {
        for (Map<String, Object> row : rows) insert(p, table, row);
    }

    /** Kinds with a dialect, for messages. */
    /**
     * Δ213: called once per table before a restore or teardown diffs it, for a store that must reset something the
     * row-by-row restore can't (Redis: a key that changed type). The default does nothing.
     */
    default void prepareRestore(DbProvider p, TableSnapshot target) {
    }

    /**
     * Δ213: whether table names ignore case, so {@code Users} and {@code users} are one tracked table (SQL). Stores
     * with case-sensitive names (Redis keys, Neo4j labels, DynamoDB tables, ...) return false. Default true.
     * Δ219: MongoDB collection names are case-sensitive too.
     */
    default boolean namesIgnoreCase() {
        return true;
    }

    /**
     * Δ219: a fresh snapshot of the same table as {@code earlier}, with its key and its recorded facts (a derived
     * table needs them to know what to read). The default is {@link #snapshot} with {@code earlier}'s key.
     */
    default TableSnapshot again(DbProvider p, TableSnapshot earlier) {
        return snapshot(p, earlier.table(), earlier.key());
    }

    /**
     * Δ219: snapshots of tables derived from the tracked ones, taken together with them (Neo4j: the relationships
     * between nodes of the tracked labels that have a key). The default is none.
     */
    default List<TableSnapshot> derived(DbProvider p, List<TableSnapshot> tracked) {
        return List.of();
    }

    /**
     * Δ219: after a restore wrote {@code target}'s rows back, puts back what the rows don't carry (Redis: the key's
     * TTL). Returns false when the table is now expected absent (a Redis key whose recorded TTL has run out, so it is
     * deleted). The default does nothing and returns true.
     */
    default boolean restoreMeta(DbProvider p, TableSnapshot target) {
        return true;
    }

    /**
     * Δ219: on teardown, drops a table the seed created ({@code before} recorded it {@link TableSnapshot#MISSING}).
     * Only search indices are dropped; the default does nothing.
     */
    default boolean dropCreated(DbProvider p, TableSnapshot before) {
        return false;
    }

    String KINDS = "jdbc, mongo, cassandra, redis, valkey, elasticsearch, opensearch, clickhouse, dynamodb and neo4j";

    /** The dialect for {@code p}'s kind. */
    static StoreDialect of(DbProvider p) {
        if (p == null) throw new DbException("The data source has no DbProvider (a custom data source); fixtures need a "
                + KINDS + " data source");
        if (p instanceof JdbcDbProvider || "jdbc".equals(p.kind())) return new JdbcDialect();
        switch (String.valueOf(p.kind())) {
        case "mongo": return new MongoDialect();
        case "cassandra": return new CassandraDialect();   // Δ213
        case "redis": case "valkey": return new RedisDialect();   // Δ213
        case "elasticsearch": case "opensearch": return new ElasticDialect();   // Δ213
        case "clickhouse": return new ClickHouseDialect();   // Δ213
        case "dynamodb": return new DynamoDialect();   // Δ213
        case "neo4j": return new Neo4jDialect();   // Δ213
        default:
            throw new DbException("Fixtures, snapshots and restores support " + KINDS + " data sources; the '" + p.kind()
                    + "' provider has no write dialect yet");
        }
    }
}

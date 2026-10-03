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

    /** The dialect for {@code p}'s kind. */
    static StoreDialect of(DbProvider p) {
        if (p == null) throw new DbException("The data source has no DbProvider (a custom data source); fixtures need a jdbc or mongo data source");
        if (p instanceof JdbcDbProvider || "jdbc".equals(p.kind())) return new JdbcDialect();
        if ("mongo".equals(p.kind())) return new MongoDialect();
        throw new DbException("Fixtures, snapshots and restores support jdbc and mongo data sources; the '" + p.kind()
                + "' provider has no write dialect yet");
    }
}

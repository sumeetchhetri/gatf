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
package com.gatf.db;

/**
 * Δ184: the database provider SPI. One instance per configured data source.
 *
 * <p>JDBC ({@link JdbcDbProvider}) and MongoDB ({@link MongoDbProvider}) are built in; the legacy
 * {@code SQLDatabaseTestDataSource} / {@code MongoDBTestDataSource} classes, the {@code #sql} / {@code #mongo} /
 * {@code #dsq} seleasy commands and the data-source hooks all run through it. A new store (Cassandra, Redis, ...)
 * implements this interface and registers through {@code META-INF/services/com.gatf.db.DbProvider}
 * (see {@link DbProviders}); the case model and the steps don't change.
 *
 * <p>Contract:
 * <ul>
 * <li>{@link #open} connects (and pools) once; {@link #close} releases everything and is idempotent.</li>
 * <li>{@link #query} returns rows and never writes when {@link DbQuery#readOnly()} is set.</li>
 * <li>{@link #execute} runs a write/DDL statement and returns the affected count, or -1 when the store can't tell.</li>
 * <li>Values are always <b>bound</b>, never spliced into the statement text.</li>
 * <li>Every failure is a {@link DbException} whose message has gone through {@link DbMask}: no URL password,
 *     user credential or bound secret ever reaches a log, report or trace.</li>
 * </ul>
 */
public interface DbProvider extends AutoCloseable {

    /** Short, stable kind name used in configs and {@link DbProviders#create(String)}: {@code jdbc}, {@code mongo}, ... */
    String kind();

    /** Connects with this configuration. Called once, before any query. */
    void open(DbConfig config);

    /** Runs a read and maps rows/documents to {@link DbResult}. */
    DbResult query(DbQuery query);

    /** Runs a write or DDL statement; the affected count, or -1 when unknown. Refused when {@code query.readOnly()}. */
    long execute(DbQuery query);

    /** A masked one-line description for logs ({@code jdbc h2db jdbc:h2:mem:x user=sa password=****}). */
    String describe();

    /** Releases connections and clients. Safe to call more than once. */
    @Override
    void close();
}

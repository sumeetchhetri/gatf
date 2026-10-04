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

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import javax.net.ssl.SSLContext;

/**
 * Δ199: {@link CqlClient} over java-driver 4 ({@code org.apache.cassandra:java-driver-core},
 * {@code com.datastax.oss:java-driver-core} or ScyllaDB's {@code com.scylladb:java-driver-core}), loaded from the
 * project class path by reflection, so GATF neither bundles (~12 MB with its dependencies) nor links against it.
 * Every call goes through the driver's public API interfaces.
 */
final class DataStaxCqlClient implements CqlClient {

    static final String ARTIFACT = "org.apache.cassandra:java-driver-core (4.x) or com.scylladb:java-driver-core";
    private static final String API = "com.datastax.oss.driver.api.core.";

    private final Object session;
    private final Class<?> syncSession;
    private final Class<?> statement;
    private final Class<?> simpleStatement;
    private final Class<?> preparedStatement;
    private final Class<?> consistencyLevel;
    private final Class<?> defaultConsistencyLevel;
    private final Class<?> pagingIterable;
    private final Class<?> columnDefinitions;
    private final Class<?> columnDefinition;
    private final Class<?> cqlIdentifier;
    private final Class<?> row;
    private final Class<?> dataType;

    DataStaxCqlClient(ClassLoader cl, Object session) {
        this.session = session;
        this.syncSession = Reflect.type(cl, API + "cql.SyncCqlSession", ARTIFACT);
        this.statement = Reflect.type(cl, API + "cql.Statement", ARTIFACT);
        this.simpleStatement = Reflect.type(cl, API + "cql.SimpleStatement", ARTIFACT);
        this.preparedStatement = Reflect.type(cl, API + "cql.PreparedStatement", ARTIFACT);
        this.consistencyLevel = Reflect.type(cl, API + "ConsistencyLevel", ARTIFACT);
        this.defaultConsistencyLevel = Reflect.type(cl, API + "DefaultConsistencyLevel", ARTIFACT);
        this.pagingIterable = Reflect.type(cl, API + "PagingIterable", ARTIFACT);
        this.columnDefinitions = Reflect.type(cl, API + "cql.ColumnDefinitions", ARTIFACT);
        this.columnDefinition = Reflect.type(cl, API + "cql.ColumnDefinition", ARTIFACT);
        this.cqlIdentifier = Reflect.type(cl, API + "CqlIdentifier", ARTIFACT);
        this.row = Reflect.type(cl, API + "data.GettableByIndex", ARTIFACT);
        this.dataType = Reflect.type(cl, API + "type.DataType", ARTIFACT);
    }

    /** Builds and connects the session (slow: once per data source). */
    static CqlClient open(DbConfig cfg) {
        ClassLoader cl = cfg.classLoader() != null ? cfg.classLoader() : Thread.currentThread().getContextClassLoader();
        Class<?> cqlSession = Reflect.type(cl, API + "CqlSession", ARTIFACT);
        Class<?> sessionBuilder = Reflect.type(cl, API + "session.SessionBuilder", ARTIFACT);
        Object builder = configure(cl, Reflect.call(cqlSession, null, "builder"), sessionBuilder, cfg);
        Thread t = Thread.currentThread();
        ClassLoader old = t.getContextClassLoader();
        try {
            t.setContextClassLoader(cl);
            return new DataStaxCqlClient(cl, Reflect.call(sessionBuilder, builder, "build"));
        } finally {
            t.setContextClassLoader(old);
        }
    }

    /** Applies contact points, local DC, keyspace, credentials, TLS and the class loader to a session builder. */
    static Object configure(ClassLoader cl, Object builder, Class<?> sb, DbConfig cfg) {
        Object b = builder;
        for (String[] hp : CassandraDbProvider.contactPoints(cfg.url())) {
            b = Reflect.call(sb, b, "addContactPoint", new Class<?>[] {InetSocketAddress.class},
                    new InetSocketAddress(hp[0], Integer.parseInt(hp[1])));
        }
        String dc = cfg.option("datacenter", null);
        if (dc != null) b = Reflect.call(sb, b, "withLocalDatacenter", new Class<?>[] {String.class}, dc);
        String ks = cfg.option("keyspace", null);
        if (ks != null) b = Reflect.call(sb, b, "withKeyspace", new Class<?>[] {String.class}, ks);
        if (cfg.user() != null && !cfg.user().isEmpty()) {
            b = Reflect.call(sb, b, "withAuthCredentials", new Class<?>[] {String.class, String.class},
                    cfg.user(), cfg.password() == null ? "" : cfg.password());
        }
        if (StoreTls.enabled(cfg)) {
            // withSslContext(ctx) would skip hostname validation; the factory with requireHostnameValidation doesn't
            Class<?> factoryApi = Reflect.type(cl, API + "ssl.SslEngineFactory", ARTIFACT);
            Object factory = Reflect.construct(Reflect.type(cl, API + "ssl.ProgrammaticSslEngineFactory", ARTIFACT),
                    new Class<?>[] {SSLContext.class, String[].class, boolean.class}, StoreTls.context(cfg), null, StoreTls.hostnameValidation(cfg));
            b = Reflect.call(sb, b, "withSslEngineFactory", new Class<?>[] {factoryApi}, factory);
        }
        return Reflect.call(sb, b, "withClassLoader", new Class<?>[] {ClassLoader.class}, cl);
    }

    private Object prepare(String cql) {
        return Reflect.call(syncSession, session, "prepare", new Class<?>[] {String.class}, cql);
    }

    @Override
    public List<String> bindTypes(String cql) {
        Object defs = Reflect.call(preparedStatement, prepare(cql), "getVariableDefinitions");
        List<String> out = new ArrayList<>();
        for (Object def : (Iterable<?>) defs) {
            Object type = Reflect.call(columnDefinition, def, "getType");
            out.add(String.valueOf(Reflect.call(dataType, type, "asCql", new Class<?>[] {boolean.class, boolean.class}, true, false)));
        }
        return out;
    }

    @Override
    public Rows execute(Request r) {
        Object st = r.values == null || r.values.isEmpty()
                ? Reflect.call(simpleStatement, null, "newInstance", new Class<?>[] {String.class}, r.cql)
                : Reflect.call(preparedStatement, prepare(r.cql), "bind", new Class<?>[] {Object[].class},
                        (Object) r.values.toArray());
        if (r.consistency != null) {
            st = Reflect.call(statement, st, "setConsistencyLevel", new Class<?>[] {consistencyLevel},
                    Reflect.enumValue(defaultConsistencyLevel, r.consistency, "consistency level"));
        }
        if (r.pageSize > 0) st = Reflect.call(statement, st, "setPageSize", new Class<?>[] {int.class}, r.pageSize);
        if (r.timeoutSec > 0) st = Reflect.call(statement, st, "setTimeout", new Class<?>[] {Duration.class}, Duration.ofSeconds(r.timeoutSec));
        Object rs = Reflect.call(syncSession, session, "execute", new Class<?>[] {statement}, st);
        List<String> cols = new ArrayList<>();
        for (Object def : (Iterable<?>) Reflect.call(pagingIterable, rs, "getColumnDefinitions")) {
            Object id = Reflect.call(columnDefinition, def, "getName");
            cols.add(String.valueOf(Reflect.call(cqlIdentifier, id, "asInternal")));
        }
        boolean applied = Boolean.TRUE.equals(Reflect.call(pagingIterable, rs, "wasApplied"));
        Iterator<?> rows = ((Iterable<?>) rs).iterator();   // the driver fetches further pages while iterating
        return new Rows() {
            @Override public List<String> columns() { return cols; }
            @Override public boolean wasApplied() { return applied; }
            @Override public Iterator<List<Object>> iterator() {
                return new Iterator<List<Object>>() {
                    @Override public boolean hasNext() { return rows.hasNext(); }
                    @Override public List<Object> next() {
                        Object rw = rows.next();
                        List<Object> vals = new ArrayList<>(cols.size());
                        for (int i = 0; i < cols.size(); i++) {
                            vals.add(Reflect.call(row, rw, "getObject", new Class<?>[] {int.class}, i));
                        }
                        return vals;
                    }
                };
            }
        };
    }

    @Override
    public void close() {
        Reflect.call(AutoCloseable.class, session, "close");
    }
}

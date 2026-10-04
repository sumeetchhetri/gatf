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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.CqlSessionBuilder;
import com.datastax.oss.driver.api.core.DefaultConsistencyLevel;
import com.datastax.oss.driver.api.core.cql.BoundStatement;
import com.datastax.oss.driver.api.core.cql.ColumnDefinition;
import com.datastax.oss.driver.api.core.cql.ColumnDefinitions;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.ResultSet;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import com.datastax.oss.driver.api.core.type.DataType;
import com.datastax.oss.driver.api.core.type.DataTypes;

/**
 * Δ199 R2: the reflective driver adapter against the <b>real</b> java-driver 4 API (a test-scope dependency) with
 * a {@code java.lang.reflect.Proxy} session, so every method name and signature it calls is checked without a
 * server. The Testcontainers run ({@code -Pdb-it}) covers the wire.
 */
class DataStaxCqlClientTest {

    @SuppressWarnings("unchecked")
    static <T> T proxy(Class<T> type, Handler h) {
        return (T) Proxy.newProxyInstance(DataStaxCqlClientTest.class.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> {
            switch (m.getName()) {
                case "hashCode": return System.identityHashCode(p);
                case "equals": return p == a[0];
                case "toString": return type.getSimpleName() + "Proxy";
                default: return h.handle(m.getName(), a);
            }
        });
    }

    interface Handler {
        Object handle(String method, Object[] args) throws Exception;
    }

    /** A session that records the statements it runs and answers with {@code columns} / {@code rows}. */
    static final class Session {
        final List<Object> executed = new ArrayList<>();
        final List<String> prepared = new ArrayList<>();
        final List<Object[]> bound = new ArrayList<>();
        final List<String> setterCalls = new ArrayList<>();
        final AtomicInteger closes = new AtomicInteger();
        List<String> columns = List.of("id", "status");
        List<List<Object>> rows = List.of(Arrays.asList(1, "ACTIVE"), Arrays.asList(2, null));
        boolean applied = true;
        final CqlSession session = proxy(CqlSession.class, (m, a) -> {
            switch (m) {
                case "prepare": prepared.add((String) a[0]); return prepared((String) a[0]);
                case "execute": executed.add(a[0]); return resultSet();
                case "close": closes.incrementAndGet(); return null;
                default: throw new UnsupportedOperationException(m);
            }
        });

        PreparedStatement prepared(String cql) {
            ColumnDefinitions vars = definitions(List.of("a", "b"), List.of(DataTypes.INT, DataTypes.listOf(DataTypes.TEXT)));
            return proxy(PreparedStatement.class, (m, a) -> {
                switch (m) {
                    case "getVariableDefinitions": return vars;
                    case "bind": bound.add((Object[]) a[0]); return boundStatement();
                    default: throw new UnsupportedOperationException(m);
                }
            });
        }

        /** A bound statement whose setters record their calls (the real one needs a live session). */
        BoundStatement boundStatement() {
            BoundStatement[] self = new BoundStatement[1];
            self[0] = proxy(BoundStatement.class, (m, a) -> {
                if (m.startsWith("set")) {
                    setterCalls.add(m + "=" + a[0]);
                    return self[0];
                }
                throw new UnsupportedOperationException(m);
            });
            return self[0];
        }

        ResultSet resultSet() {
            ColumnDefinitions defs = definitions(columns, null);
            Iterator<List<Object>> it = rows.iterator();
            return proxy(ResultSet.class, (m, a) -> {
                switch (m) {
                    case "getColumnDefinitions": return defs;
                    case "wasApplied": return applied;
                    case "iterator":
                        return new Iterator<Row>() {
                            @Override public boolean hasNext() { return it.hasNext(); }
                            @Override public Row next() {
                                List<Object> r = it.next();
                                return proxy(Row.class, (m2, a2) -> {
                                    if (m2.equals("getObject")) return r.get((Integer) a2[0]);
                                    throw new UnsupportedOperationException(m2);
                                });
                            }
                        };
                    default: throw new UnsupportedOperationException(m);
                }
            });
        }
    }

    static ColumnDefinitions definitions(List<String> names, List<DataType> types) {
        List<ColumnDefinition> defs = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String n = names.get(i);
            DataType t = types == null ? DataTypes.TEXT : types.get(i);
            defs.add(proxy(ColumnDefinition.class, (m, a) -> {
                switch (m) {
                    case "getName": return CqlIdentifier.fromInternal(n);
                    case "getType": return t;
                    default: throw new UnsupportedOperationException(m);
                }
            }));
        }
        return proxy(ColumnDefinitions.class, (m, a) -> {
            switch (m) {
                case "iterator": return defs.iterator();
                case "size": return defs.size();
                default: throw new UnsupportedOperationException(m);
            }
        });
    }

    static DataStaxCqlClient client(Session s) {
        return new DataStaxCqlClient(DataStaxCqlClientTest.class.getClassLoader(), s.session);
    }

    @Test
    void plainStatementCarriesConsistencyPageSizeAndTimeout() {
        Session s = new Session();
        CqlClient.Rows rows = client(s).execute(new CqlClient.Request("select id, status from t", List.of(), "LOCAL_ONE", 25, 4));
        SimpleStatement st = (SimpleStatement) s.executed.get(0);
        assertThat(st.getQuery()).isEqualTo("select id, status from t");
        assertThat(st.getConsistencyLevel()).isEqualTo(DefaultConsistencyLevel.LOCAL_ONE);
        assertThat(st.getPageSize()).isEqualTo(25);
        assertThat(st.getTimeout()).isEqualTo(Duration.ofSeconds(4));
        assertThat(st.getPositionalValues()).isEmpty();
        assertThat(rows.columns()).containsExactly("id", "status");
        assertThat(rows.wasApplied()).isTrue();
        List<List<Object>> got = new ArrayList<>();
        rows.iterator().forEachRemaining(got::add);
        assertThat(got).containsExactly(Arrays.asList(1, "ACTIVE"), Arrays.asList(2, null));
        assertThat(s.prepared).isEmpty();
    }

    @Test
    void valuesArePreparedAndBound() {
        Session s = new Session();
        DataStaxCqlClient c = client(s);
        assertThat(c.bindTypes("select * from t where a = ? and b = ?")).containsExactly("int", "list<text>");
        s.applied = false;
        CqlClient.Rows rows = c.execute(new CqlClient.Request("update t set x = 1 where a = ? if b = ?", List.of(7, List.of("v")), "QUORUM", 0, 0));
        assertThat(rows.wasApplied()).isFalse();
        assertThat(s.prepared).containsExactly("select * from t where a = ? and b = ?", "update t set x = 1 where a = ? if b = ?");
        assertThat(s.bound.get(0)).containsExactly(7, List.of("v"));
        assertThat(s.executed.get(0)).isInstanceOf(BoundStatement.class);
        // consistency only: page size 0 and timeout 0 keep the driver's defaults
        assertThat(s.setterCalls).containsExactly("setConsistencyLevel=QUORUM");
        c.execute(new CqlClient.Request("select a from t where a = ?", List.of(1), null, 10, 3));
        assertThat(s.setterCalls).containsExactly("setConsistencyLevel=QUORUM", "setPageSize=10", "setTimeout=PT3S");
    }

    @Test
    void providerEndToEndOverTheRealApi() {
        Session s = new Session();
        s.columns = List.of("a");
        s.rows = List.of(List.of(5));
        CassandraDbProvider p = new CassandraDbProvider(cfg -> client(s));
        p.open(DbConfig.builder("c").url("127.0.0.1").build());
        DbResult r = p.query(DbQuery.of("select a from t where a = :a and b = :b").named(Map.of("a", "5", "b", "[\"x\"]")).build());
        assertThat(r.rows()).containsExactly(Map.of("a", 5));
        assertThat(s.bound.get(0)).containsExactly(5, List.of("x"));   // coerced to int and list<text>
        p.close();
        assertThat(s.closes.get()).isEqualTo(1);
    }

    @Test
    void unknownConsistencyFromTheDriverEnumFails() {
        Session s = new Session();
        assertThatThrownBy(() -> client(s).execute(new CqlClient.Request("select 1", List.of(), "NEARLY", 0, 0)))
                .isInstanceOf(DbException.class).hasMessageContaining("NEARLY");
    }

    @Test
    void builderTakesContactPointsDatacenterKeyspaceCredentialsAndClassLoader() {
        DbConfig cfg = DbConfig.builder("c").url("127.0.0.1:19042,[::1]").user("app").password("pw-9")
                .option("datacenter", "dc1").option("keyspace", "shop").build();
        CqlSessionBuilder b = CqlSession.builder();
        Object out = DataStaxCqlClient.configure(getClass().getClassLoader(), b, com.datastax.oss.driver.api.core.session.SessionBuilder.class, cfg);
        assertThat(out).isSameAs(b);   // every with* call returned the same builder: names and signatures match
        DbConfig tls = DbConfig.builder("c").url("h").option("tls", "true").option("hostnameValidation", "false").build();
        assertThat(DataStaxCqlClient.configure(getClass().getClassLoader(), CqlSession.builder(),
                com.datastax.oss.driver.api.core.session.SessionBuilder.class, tls)).isNotNull();
        // the default: an SSL engine factory that requires hostname validation (withSslContext would not)
        DbConfig strict = DbConfig.builder("c").url("h").option("tls", "true").build();
        assertThat(StoreTls.hostnameValidation(strict)).isTrue();
        assertThat(StoreTls.hostnameValidation(tls)).isFalse();
        assertThat(DataStaxCqlClient.configure(getClass().getClassLoader(), CqlSession.builder(),
                com.datastax.oss.driver.api.core.session.SessionBuilder.class, strict)).isNotNull();
    }

    @Test
    void missingDriverSaysWhichArtifactToAdd() throws Exception {
        try (URLClassLoader empty = new URLClassLoader(new URL[0], null)) {
            DbConfig cfg = DbConfig.builder("c").url("127.0.0.1").classLoader(empty).build();
            assertThatThrownBy(() -> DataStaxCqlClient.open(cfg)).isInstanceOf(DbException.class)
                    .hasMessageContaining("com.datastax.oss.driver.api.core.CqlSession").hasMessageContaining("java-driver-core");
            assertThatThrownBy(() -> new CassandraDbProvider().open(cfg)).isInstanceOf(DbException.class).hasMessageContaining("project class path");
        }
    }

    @Test
    void reflectionErrorsAreDbExceptions() {
        assertThatThrownBy(() -> Reflect.call(String.class, "x", "noSuchMethod")).isInstanceOf(DbException.class).hasMessageContaining("Unsupported driver version");
        assertThatThrownBy(() -> Reflect.construct(String.class, new Class<?>[] {Thread.class}, (Object) null))
                .isInstanceOf(DbException.class).hasMessageContaining("constructor");
        assertThatThrownBy(() -> Reflect.call(Integer.class, null, "parseInt", new Class<?>[] {String.class}, "x"))
                .isInstanceOf(NumberFormatException.class);   // the driver's own exception, unwrapped
        assertThat(Reflect.construct(StringBuilder.class, new Class<?>[] {String.class}, "a").toString()).isEqualTo("a");
        assertThatThrownBy(() -> Reflect.call(java.util.concurrent.Callable.class, (java.util.concurrent.Callable<Object>) () -> { throw new java.io.IOException("io, password=hunter22x"); }, "call"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("IOException").hasMessageNotContaining("hunter22x");
    }
}

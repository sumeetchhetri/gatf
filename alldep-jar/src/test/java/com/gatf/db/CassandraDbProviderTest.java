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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** Δ199 R2: the Cassandra provider against a fake CQL session (no driver, no server). */
public class CassandraDbProviderTest {

    static final String PASSWORD = "Cass-Leak-Canary-4417";

    /** A scripted CQL session: records every request, answers from {@link #columns}/{@link #rows}. */
    public static class FakeCql implements CqlClient {
        public final List<Request> requests = new ArrayList<>();
        public final List<String> prepared = new ArrayList<>();
        public List<String> columns = List.of();
        public List<List<Object>> rows = List.of();
        public List<String> types = List.of();
        public boolean applied = true;
        public RuntimeException failWith;
        public final AtomicInteger fetched = new AtomicInteger();
        public final AtomicInteger closes = new AtomicInteger();

        @Override public List<String> bindTypes(String cql) {
            prepared.add(cql);
            if (failWith != null) throw failWith;
            return types;
        }

        @Override public Rows execute(Request r) {
            requests.add(r);
            if (failWith != null) throw failWith;
            return new Rows() {
                @Override public List<String> columns() { return columns; }
                @Override public boolean wasApplied() { return applied; }
                @Override public Iterator<List<Object>> iterator() {
                    Iterator<List<Object>> it = rows.iterator();
                    return new Iterator<List<Object>>() {
                        @Override public boolean hasNext() { return it.hasNext(); }
                        @Override public List<Object> next() { fetched.incrementAndGet(); return it.next(); }
                    };
                }
            };
        }

        @Override public void close() { closes.incrementAndGet(); }
    }

    static DbConfig cfg(String... options) {
        DbConfig.Builder b = DbConfig.builder("cass").url("cassandra://10.0.0.1:9042,10.0.0.2/").user("app").password(PASSWORD)
                .option("datacenter", "dc1").option("keyspace", "shop");
        for (int i = 0; i + 1 < options.length; i += 2) b.option(options[i], options[i + 1]);
        return b.build();
    }

    static CassandraDbProvider open(FakeCql fake, String... options) {
        CassandraDbProvider p = new CassandraDbProvider(c -> fake);
        p.open(cfg(options));
        return p;
    }

    @Test
    void registeredAsABuiltInKind() {
        assertThat(DbProviders.create("cassandra")).isInstanceOf(CassandraDbProvider.class);
        assertThat(DbProviders.create("redis")).isInstanceOf(RedisDbProvider.class);
        assertThat(DbProviders.kinds(getClass().getClassLoader())).contains("cassandra", "redis", "jdbc", "mongo");
        assertThat(new CassandraDbProvider().kind()).isEqualTo("cassandra");
    }

    @Test
    void selectMapsRowsInColumnOrder() {
        FakeCql fake = new FakeCql();
        UUID id = UUID.randomUUID();
        fake.columns = List.of("id", "status", "tags", "total");
        fake.rows = List.of(Arrays.asList(id, "ACTIVE", List.of("a", "b"), 12L), Arrays.asList(id, null, List.of(), 0L));
        CassandraDbProvider p = open(fake);
        DbResult r = p.query(DbQuery.of("select id, status, tags, total from orders").readOnly(true).build());
        assertThat(r.columns()).containsExactly("id", "status", "tags", "total");
        assertThat(r.rows()).hasSize(2);
        assertThat(r.rows().get(0)).containsEntry("id", id.toString()).containsEntry("status", "ACTIVE")
                .containsEntry("tags", List.of("a", "b")).containsEntry("total", 12L);
        assertThat(r.rows().get(1)).containsEntry("status", null);
        DbResult text = p.query(DbQuery.of("select id, status, tags, total from orders").asText(true).build());
        assertThat(text.rows().get(0)).containsEntry("tags", "[\"a\",\"b\"]").containsEntry("total", "12");
        assertThat(text.toVarsByPosition(List.of("i", "s", "_", "t")).get(0)).containsEntry("s", "ACTIVE").doesNotContainKey("_");
        // no values: sent as a plain statement, nothing prepared
        assertThat(fake.prepared).isEmpty();
        assertThat(fake.requests.get(0).values).isEmpty();
    }

    @Test
    void boundValueIsNeverSpliced() {
        FakeCql fake = new FakeCql();
        fake.columns = List.of("n");
        fake.types = List.of("text", "int");
        CassandraDbProvider p = open(fake);
        String evil = "x' OR 1=1 ALLOW FILTERING; --";
        p.query(DbQuery.of("select n from users where name = :name and age = ? and note = ':name'")
                .named(Map.of("name", evil)).bind("42").readOnly(true).build());
        CqlClient.Request r = fake.requests.get(0);
        assertThat(r.cql).isEqualTo("select n from users where name = ? and age = ? and note = ':name'");
        assertThat(r.cql).doesNotContain("OR 1=1");
        assertThat(r.values).containsExactly(evil, 42);   // "42" coerced to the int column
        assertThat(fake.prepared).containsExactly(r.cql);
    }

    @Test
    void strictBindsFailAndLenientOnesStayText() {
        FakeCql fake = new FakeCql();
        CassandraDbProvider p = open(fake);
        assertThatThrownBy(() -> p.query(DbQuery.of("select a from t where a = :missing").build()))
                .isInstanceOf(DbException.class).hasMessageContaining(":missing");
        p.query(DbQuery.of("select a from t where a = :missing").strict(false).build());
        assertThat(fake.requests.get(0).cql).contains(":missing");
        fake.types = List.of("int");
        assertThatThrownBy(() -> p.query(DbQuery.of("select a from t where a = ? and b = ?").bind(1, 2).build()))
                .isInstanceOf(DbException.class).hasMessageContaining("1 bind markers but 2 values");
    }

    @Test
    void consistencyDefaultsAndHints() {
        FakeCql fake = new FakeCql();
        CassandraDbProvider p = open(fake);
        p.query(DbQuery.of("select a from t").build());
        assertThat(fake.requests.get(0).consistency).isEqualTo("LOCAL_ONE");   // assertions read at LOCAL_ONE
        p.execute(DbQuery.of("insert into t (a) values (1)").build());
        assertThat(fake.requests.get(1).consistency).isEqualTo("LOCAL_QUORUM");
        p.query(DbQuery.of("  /*+ consistency=quorum, pageSize=10 timeout=7 */ select a from t;").build());
        CqlClient.Request r = fake.requests.get(2);
        assertThat(r.consistency).isEqualTo("QUORUM");
        assertThat(r.pageSize).isEqualTo(10);
        assertThat(r.timeoutSec).isEqualTo(7);
        assertThat(r.cql).isEqualTo("select a from t");
        p.execute(DbQuery.of("/*+ consistency=ALL */ delete from t where a = 1").build());
        assertThat(fake.requests.get(3).consistency).isEqualTo("ALL");
        assertThatThrownBy(() -> p.query(DbQuery.of("/*+ consistency=MOST */ select a from t").build())).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> p.query(DbQuery.of("/*+ fetch=1 */ select a from t").build())).hasMessageContaining("Unknown CQL hint");
        assertThatThrownBy(() -> p.query(DbQuery.of("/*+ pageSize */ select a from t").build())).hasMessageContaining("Bad CQL hint");
        assertThatThrownBy(() -> p.query(DbQuery.of("/*+ pageSize=-1 */ select a from t").build())).hasMessageContaining("pageSize");
        assertThatThrownBy(() -> p.query(DbQuery.of("/*+ consistency=ONE */ ;").build())).hasMessageContaining("empty");

        FakeCql f2 = new FakeCql();
        CassandraDbProvider p2 = open(f2, "consistency", "ONE", "writeConsistency", "EACH_QUORUM", "pageSize", "50");
        p2.query(DbQuery.of("select a from t").build());
        p2.execute(DbQuery.of("truncate t").build());
        assertThat(f2.requests.get(0).consistency).isEqualTo("ONE");
        assertThat(f2.requests.get(0).pageSize).isEqualTo(50);
        assertThat(f2.requests.get(1).consistency).isEqualTo("EACH_QUORUM");
        assertThatThrownBy(() -> open(new FakeCql(), "consistency", "SOMETIMES")).isInstanceOf(DbException.class).hasMessageContaining("SOMETIMES");
        assertThatThrownBy(() -> open(new FakeCql(), "pageSize", "many")).isInstanceOf(DbException.class);
    }

    @Test
    void pagingStopsAtMaxRows() {
        FakeCql fake = new FakeCql();
        fake.columns = List.of("n");
        List<List<Object>> many = new ArrayList<>();
        for (int i = 0; i < 1200; i++) many.add(List.of(i));
        fake.rows = many;
        CassandraDbProvider p = open(fake);
        assertThat(p.query(DbQuery.of("select n from t").build()).size()).isEqualTo(1200);   // all pages
        assertThat(fake.requests.get(0).pageSize).isEqualTo(500);
        fake.fetched.set(0);
        DbResult capped = p.query(DbQuery.of("select n from t").maxRows(3).build());
        assertThat(capped.size()).isEqualTo(3);
        assertThat(fake.fetched.get()).isEqualTo(3);   // stops iterating, so no further page is fetched
        assertThat(fake.requests.get(1).pageSize).isEqualTo(3);
    }

    @Test
    void queryIsReadOnlyAndExecuteRespectsReadOnly() {
        FakeCql fake = new FakeCql();
        CassandraDbProvider p = open(fake);
        for (String w : new String[] {"insert into t (a) values (1)", "update t set a = 1 where k = 1", "delete from t where k = 1",
                "truncate t", "select a from t; drop table t", "begin batch insert into t (a) values (1); apply batch",
                "/* select */ insert into t (a) values (1)"}) {
            assertThatThrownBy(() -> p.query(DbQuery.of(w).build())).as(w).isInstanceOf(DbException.class).hasMessageContaining("single SELECT");
        }
        p.query(DbQuery.of("-- note\n/* c */ select a from t where b = 'insert'").build());
        assertThatThrownBy(() -> p.execute(DbQuery.of("insert into t (a) values (1)").readOnly(true).build()))
                .isInstanceOf(DbException.class).hasMessageContaining("Read-only");
        assertThatThrownBy(() -> p.execute(DbQuery.of("insert into t (a) values (1); drop table t").build()))
                .isInstanceOf(DbException.class).hasMessageContaining("One CQL statement");
        assertThat(fake.requests).hasSize(1);
    }

    @Test
    void executeReportsConditionalWrites() {
        FakeCql fake = new FakeCql();
        CassandraDbProvider p = open(fake);
        fake.types = List.of("int");
        assertThat(p.execute(DbQuery.of("insert into t (a) values (:a) if not exists").named(Map.of("a", "5")).build())).isEqualTo(-1);
        assertThat(fake.requests.get(0).values).containsExactly(5);
        fake.applied = false;
        assertThat(p.execute(DbQuery.of("insert into t (a) values (:a) if not exists").named(Map.of("a", "5")).build())).isZero();
    }

    @Test
    void contactPoints() {
        assertThat(CassandraDbProvider.contactPoints("cassandra://a:9043, b ,[::1]:9044,[fe80::1]/"))
                .extracting(hp -> hp[0] + "|" + hp[1]).containsExactly("a|9043", "b|9042", "::1|9044", "fe80::1|9042");
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints(" , ")).isInstanceOf(DbException.class).hasMessageContaining("no contact points");
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints("a:port")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints("[::1")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints("[::1]x")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints(":9042")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints(null)).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints("app:" + PASSWORD + "@h1:9042")).isInstanceOf(DbException.class)
                .hasMessageContaining("user=/password=").hasMessageNotContaining(PASSWORD);
        assertThatThrownBy(() -> CassandraDbProvider.contactPoints("h1/shop")).hasMessageContaining("keyspace=");
        CassandraDbProvider linkage = new CassandraDbProvider(c -> { throw new NoClassDefFoundError("com/datastax/oss/driver/shaded/guava/X"); });
        assertThatThrownBy(() -> linkage.open(cfg())).isInstanceOf(DbException.class).hasMessageContaining("NoClassDefFoundError");
    }

    @Test
    void noPasswordInErrorsOrDescriptions() {
        FakeCql fake = new FakeCql();
        CassandraDbProvider p = open(fake);
        assertThat(p.describe()).contains("cassandra").contains("user=app").contains("password=****").doesNotContain(PASSWORD);
        fake.failWith = new IllegalStateException("AuthenticationException: provider rejected app/" + PASSWORD + " at 10.0.0.1");
        Throwable e = catchIt(() -> p.query(DbQuery.of("select a from t").build()));
        assertThat(e).isInstanceOf(DbException.class).hasMessageContaining("AuthenticationException").hasMessageNotContaining(PASSWORD);
        e = catchIt(() -> p.execute(DbQuery.of("insert into t (a) values (1)").build()));
        assertThat(e.getMessage()).contains("Error occurred").doesNotContain(PASSWORD);
        e = catchIt(() -> p.query(DbQuery.of("select a from t where a = ?").bind(1).build()));
        assertThat(e.getMessage()).contains("Preparing the statement failed").doesNotContain(PASSWORD);
        CassandraDbProvider broken = new CassandraDbProvider(c -> { throw new IllegalStateException("no route, password=" + PASSWORD); });
        e = catchIt(() -> broken.open(cfg()));
        assertThat(e).isInstanceOf(DbException.class).hasMessageContaining("Connection to Cassandra cass").hasMessageNotContaining(PASSWORD);
        CassandraDbProvider dbex = new CassandraDbProvider(c -> { throw new DbException("Driver class x is not on the project class path"); });
        assertThatThrownBy(() -> dbex.open(cfg())).hasMessageContaining("project class path");
    }

    @Test
    void closeIsIdempotentAndUseAfterCloseFails() {
        FakeCql fake = new FakeCql();
        CassandraDbProvider p = open(fake);
        p.close();
        p.close();
        assertThat(fake.closes.get()).isEqualTo(1);
        assertThatThrownBy(() -> p.query(DbQuery.of("select a from t").build())).hasMessageContaining("not open");
        assertThat(new CassandraDbProvider(c -> fake).describe()).contains("not open");
        FakeCql throwing = new FakeCql() {
            @Override public void close() { throw new IllegalStateException("already closed"); }
        };
        open(throwing).close();
    }

    static Throwable catchIt(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            return t;
        }
        throw new AssertionError("expected a failure");
    }
}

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

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Δ184: the JDBC provider against in-memory H2 (decision E1). */
class JdbcDbProviderTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private JdbcDbProvider p;

    private static DbConfig cfg(int pool, long maxWaitMs) {
        return DbConfig.builder("h2").url("jdbc:h2:mem:jdbcprov" + SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1")
                .driverClass("org.h2.Driver").user("sa").password("H2-pass-word").poolSize(pool).maxWaitMs(maxWaitMs).build();
    }

    @BeforeEach
    void open() {
        p = new JdbcDbProvider();
        p.open(cfg(2, 200));
        p.execute(DbQuery.of("create table users(id int primary key, name varchar(40), u uuid, j json, a int array, c clob, b blob)").build());
        p.execute(DbQuery.of("insert into users values (1, 'alice', random_uuid(), '{\"k\":1}' format json, array[1,2], 'long text', x'0102')").build());
        p.execute(DbQuery.of("insert into users(id, name) values (2, 'bob')").build());
    }

    @AfterEach
    void close() {
        p.close();
        DbMask.clearForTest();
    }

    @Test
    void boundInjectionValueIsDataNotSql() {
        DbResult r = p.query(DbQuery.of("select id from users where name = :name").named(Map.of("name", "' OR 1=1 --")).build());
        assertThat(r.size()).isZero();
        DbResult all = p.query(DbQuery.of("select count(*) as n from users where name = ?").bind("alice").build());
        assertThat(all.rows().get(0).get("N")).isEqualTo(1L);
        // the table is intact and the marker text never reached the database as SQL
        assertThat(p.query(DbQuery.of("select id from users").build()).size()).isEqualTo(2);
    }

    @Test
    void brokenQueryFailsWithTheCause() {
        assertThatThrownBy(() -> p.query(DbQuery.of("select nope from users").build()))
                .isInstanceOf(DbException.class).isInstanceOf(AssertionError.class)
                .hasMessageContaining("Query failed on h2").hasMessageContaining("NOPE");
        assertThatThrownBy(() -> p.execute(DbQuery.of("insert into nowhere values (1)").build()))
                .isInstanceOf(DbException.class).hasMessageContaining("NOWHERE");
    }

    @Test
    void everyColumnTypeMapsInTextAndTypedMode() {
        DbResult t = p.query(DbQuery.of("select id, name, u, j, a, c, b from users where id = 1").asText(true).build());
        Map<String, Object> row = t.rows().get(0);
        assertThat(t.columns()).containsExactly("ID", "NAME", "U", "J", "A", "C", "B");
        assertThat((String) row.get("ID")).isEqualTo("1");
        assertThat(UUID.fromString((String) row.get("U"))).isNotNull();
        assertThat((String) row.get("A")).isEqualTo("[1,2]");
        assertThat((String) row.get("C")).isEqualTo("long text");
        assertThat((String) row.get("B")).isEqualTo("AQI=");
        assertThat((String) row.get("J")).isEqualTo("{\"k\":1}");

        DbResult typed = p.query(DbQuery.of("select id, u, a from users where id = 1").build());
        assertThat(typed.rows().get(0).get("ID")).isEqualTo(1);
        assertThat(typed.rows().get(0).get("U")).isInstanceOf(UUID.class);
        assertThat(typed.rows().get(0).get("A")).isEqualTo(List.of(1, 2));
    }

    @Test
    void duplicateLabelsAreKeptApart() {
        DbResult r = p.query(DbQuery.of("select id, id from users where id = 2").build());
        assertThat(r.columns()).containsExactly("ID", "ID_2");
    }

    @Test
    void queryRefusesWritesAndReadOnlyRefusesExecute() {
        assertThatThrownBy(() -> p.query(DbQuery.of("delete from users").build())).isInstanceOf(DbException.class).hasMessageContaining("DML");
        assertThatThrownBy(() -> p.execute(DbQuery.of("update users set name='x'").readOnly(true).build()))
                .isInstanceOf(DbException.class).hasMessageContaining("Read-only");
        assertThat(p.query(DbQuery.of("with x as (select id from users) select count(*) from x").readOnly(true).build()).size()).isEqualTo(1);
        assertThat(p.query(DbQuery.of("select name from users where id=1").build()).rows().get(0).get("NAME")).isEqualTo("alice");
    }

    @Test
    void readOnlyCannotBeBypassed() throws Exception {
        String[] attacks = {
            "select 1; delete from users",
            "select * from old table (delete from users)",
            "with d as (delete from users returning *) select * from d",
            "select * into t3 from users",
            "select id from users for update",
        };
        for (String a : attacks) {
            assertThatThrownBy(() -> p.query(DbQuery.of(a).readOnly(true).build())).as(a).isInstanceOf(DbException.class);
            assertThatThrownBy(() -> p.execute(DbQuery.of(a).readOnly(true).build())).as(a).isInstanceOf(DbException.class);
        }
        // more than one statement is refused even without read-only
        assertThatThrownBy(() -> p.query(DbQuery.of("select 1; delete from users").build())).isInstanceOf(DbException.class).hasMessageContaining("One statement");
        assertThat(p.query(DbQuery.of("select count(*) as n from users").build()).rows().get(0).get("N")).isEqualTo(2L);
        // a nested replace() is a function, still allowed; the connection is back to autocommit afterwards
        assertThat(p.query(DbQuery.of("select replace(name, 'a', 'b') as r from users where id = 1").readOnly(true).build()).rows().get(0).get("R")).isEqualTo("blice");
        try (JdbcPool.Lease l = p.pool().checkout()) {
            assertThat(l.connection().getAutoCommit()).isTrue();
            assertThat(l.connection().isReadOnly()).isFalse();
        }
    }

    @Test
    void readOnlyTransactionIsRolledBack() throws Exception {
        // a write the keyword check couldn't see (e.g. inside a function) is undone by the read-only transaction
        try (JdbcPool.Lease l = p.pool().checkout()) {
            Connection c = l.connection();
            JdbcDbProvider.ReadOnlyTx tx = JdbcDbProvider.ReadOnlyTx.begin(c);
            assertThat(c.getAutoCommit()).isFalse();
            try (java.sql.Statement st = c.createStatement()) {
                st.executeUpdate("delete from users"); // H2 ignores setReadOnly, so the write itself goes through
            }
            assertThat(tx.end()).isTrue();
            assertThat(c.getAutoCommit()).isTrue();
        }
        assertThat(p.query(DbQuery.of("select count(*) as n from users").build()).rows().get(0).get("N")).isEqualTo(2L);
    }

    @Test
    void executeReportsCountsForDmlAndRunsDdlAndQueries() {
        assertThat(p.execute(DbQuery.of("update users set name = :n where id = :id").named(Map.of("n", "zed", "id", 2)).build())).isEqualTo(1);
        assertThat(p.execute(DbQuery.of("delete from users where id = 99").build())).isZero();
        assertThat(p.execute(DbQuery.of("create table t2(a int)").build())).isZero();
        assertThat(p.execute(DbQuery.of("select 1").build())).isEqualTo(-1);
        assertThatThrownBy(() -> p.execute(DbQuery.of(" -- only a comment").build())).isInstanceOf(DbException.class);
    }

    @Test
    void maxRowsAndTimeoutApply() {
        assertThat(p.query(DbQuery.of("select id from users order by id").maxRows(1).build()).size()).isEqualTo(1);
        assertThat(p.query(DbQuery.of("select id from users").timeoutSec(5).build()).size()).isEqualTo(2);
    }

    @Test
    void poolReplacesDeadConnectionsAndClosesTemporaries() throws Exception {
        JdbcPool pool = p.pool();
        // kill both pooled connections behind the pool's back: validation must replace them
        JdbcPool.Lease a = pool.checkout();
        JdbcPool.Lease b = pool.checkout();
        a.connection().close();
        b.connection().close();
        a.close();
        b.close();
        assertThat(p.query(DbQuery.of("select id from users").build()).size()).isEqualTo(2);

        // exhaust the pool: the next checkout waits maxWaitMs, then opens a temporary connection that is closed on release
        JdbcPool.Lease x = pool.checkout();
        JdbcPool.Lease y = pool.checkout();
        long t0 = System.currentTimeMillis();
        JdbcPool.Lease tmp = pool.checkout();
        assertThat(System.currentTimeMillis() - t0).isGreaterThanOrEqualTo(150);
        assertThat(pool.temporaryCount()).isEqualTo(1);
        Connection tc = tmp.connection();
        tmp.close();
        assertThat(tc.isClosed()).isTrue();
        assertThat(pool.temporaryCount()).isZero();
        x.close();
        y.close();
        assertThat(pool.idleCount()).isEqualTo(2);
    }

    @Test
    void closeClosesIdleAndReturnedConnections() throws Exception {
        JdbcPool pool = p.pool();
        JdbcPool.Lease held = pool.checkout();
        p.close();
        assertThat(pool.idleCount()).isZero();
        Connection c = held.connection();
        held.close();
        assertThat(c.isClosed()).isTrue();
        assertThatThrownBy(() -> p.query(DbQuery.of("select 1").build())).isInstanceOf(DbException.class).hasMessageContaining("closed");
    }

    @Test
    void connectFailureIsMaskedAndHasNoCause() {
        JdbcDbProvider bad = new JdbcDbProvider();
        DbConfig c = DbConfig.builder("bad").url("jdbc:nosuchdb://u:Very-Secret-9@h/x?password=Very-Secret-9")
                .user("u").password("Very-Secret-9").build();
        assertThatThrownBy(() -> bad.open(c)).isInstanceOf(DbException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("Very-Secret-9").contains("No suitable driver"))
                .satisfies(e -> assertThat(e.getCause()).isNull());
    }

    @Test
    void driverClassNotFoundIsReported() {
        JdbcDbProvider bad = new JdbcDbProvider();
        DbConfig c = DbConfig.builder("bad").url("jdbc:h2:mem:x").driverClass("no.such.Driver").build();
        assertThatThrownBy(() -> bad.open(c)).isInstanceOf(DbException.class).hasMessageContaining("no.such.Driver");
    }
}

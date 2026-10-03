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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbQuery;
import com.gatf.db.JdbcDbProvider;

/** Δ201: seed, snapshot, diff, restore and teardown against in-memory H2 through the JDBC provider (R2). */
class DbFixturesH2Test {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private JdbcDbProvider p;

    @BeforeEach
    void open() {
        p = new JdbcDbProvider();
        p.open(DbConfig.builder("shop").url("jdbc:h2:mem:fixtures" + SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1")
                .driverClass("org.h2.Driver").user("sa").password("Fixture-pw-1").build());
        x("create table orders(id int primary key, customer varchar(20), status varchar(10))");
        x("create table payments(id int primary key, order_id int references orders(id), state varchar(10), amount decimal(10,2))");
        x("create table audit(msg varchar(40))");   // no primary key
        x("create table lines(order_id int, line_no int, qty int)");   // no declared key
        x("insert into orders values (100, 'legacy', 'OLD')");   // pre-existing row: the pre-seed state
    }

    @AfterEach
    void close() {
        p.close();
        com.gatf.db.DbTestSupport.clearMask();
    }

    private void x(String sql) {
        p.execute(DbQuery.of(sql).build());
    }

    private long count(String sql) {
        return ((Number) p.query(DbQuery.of(sql).build()).rows().get(0).values().iterator().next()).longValue();
    }

    private DbFixtures fx(boolean allow, boolean prot) {
        return new DbFixtures(p, "shop", allow, prot ? "prod" : null, prot);
    }

    private static Fixture shopJson() {
        return FixtureLoader.parse("shop.json", "{\"orders\": [{\"id\": 1, \"customer\": \"acme\", \"status\": \"NEW\"},"
                + " {\"id\": 2, \"customer\": \"' OR 1=1 --\", \"status\": \"NEW\"}],"
                + " \"payments\": [{\"id\": 10, \"order_id\": 1, \"state\": \"PENDING\", \"amount\": 9.50}]}", null);
    }

    @Test
    void acceptSeedRunDiffOneInsertedRowAndTearDownToTheSeededState() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        assertThat(f.seed(st, shopJson(), List.of())).contains("3 row(s)").contains("[orders, payments]");
        assertThat(count("select count(*) from orders")).isEqualTo(3);
        // the bound value is data, not SQL
        assertThat(count("select count(*) from orders where customer = ''' OR 1=1 --'")).isEqualTo(1);

        Map<String, TableSnapshot> before = f.snapshot(TableSpec.parseList("orders,payments"));
        assertThat(before.get("orders").key()).containsExactly("ID");   // read from DatabaseMetaData

        // "the app" inserts an order and pays one
        x("insert into orders values (3, 'acme', 'NEW')");
        x("update payments set state = 'DONE' where id = 10");
        List<DbDiff.TableDiff> diffs = f.diff(before);
        assertThat(DiffExpect.parse("inserted orders 1, updated payments 1").check(diffs)).isEmpty();
        assertThat(DiffExpect.parse("inserted orders 1").check(diffs)).singleElement().asString().contains("STATE: PENDING -> DONE");
        assertThat(DiffExpect.parse("inserted orders 2, updated payments 1").check(diffs)).singleElement().asString().contains("ID=3");

        // restore: back to the seeded state (the inserted row goes, the payment is PENDING again)
        assertThat(f.restore(st, List.of())).contains("1 removed, 1 updated back, 0 re-inserted");
        assertThat(DiffExpect.parse("none").check(f.diff(before))).isEmpty();

        // teardown: back to the pre-seed state (only the legacy order)
        assertThat(f.teardown(st)).contains("pre-seed");
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThat(count("select count(*) from orders where id = 100")).isEqualTo(1);
        assertThat(count("select count(*) from payments")).isZero();
        assertThat(st.isEmpty()).isTrue();
        assertThat(f.teardown(st)).contains("nothing was seeded");
    }

    @Test
    void restoreReinsertsDeletedRowsParentsFirstAndDeletesChildrenFirst() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, shopJson(), List.of());
        x("delete from payments where id = 10");
        x("delete from orders where id = 1");
        x("insert into orders values (5, 'new', 'NEW')");
        x("insert into payments values (50, 5, 'X', 1.00)");   // a child of a row restore must delete
        f.restore(st, List.of());
        assertThat(count("select count(*) from orders where id in (1, 2, 100)")).isEqualTo(3);
        assertThat(count("select count(*) from orders where id = 5")).isZero();
        assertThat(count("select count(*) from payments where id = 10 and amount = 9.50")).isEqualTo(1);
        // restore just one table
        x("update orders set status = 'X' where id = 2");
        assertThat(f.restore(st, TableSpec.parseList("ORDERS"))).contains("[orders]");
        assertThatThrownBy(() -> f.restore(st, TableSpec.parseList("audit"))).isInstanceOf(DbException.class).hasMessageContaining("was not seeded");
    }

    @Test
    void writesNeedAllowWritesAndNeverRunUnderAProtectedProfile() {
        DbFixtures.State st = new DbFixtures.State();
        assertThatThrownBy(() -> fx(false, false).seed(st, shopJson(), List.of()))
                .isInstanceOf(DbException.class).hasMessageContaining("allowWrites: true");
        assertThatThrownBy(() -> fx(true, true).seed(st, shopJson(), List.of()))
                .hasMessageContaining("'prod' is marked protected");
        assertThatThrownBy(() -> fx(true, true).restore(st, List.of())).hasMessageContaining("protected");
        assertThat(fx(true, true).teardown(st)).contains("nothing was seeded");   // nothing to undo: no write, no refusal
        assertThat(count("select count(*) from orders")).isEqualTo(1);   // nothing was written
        // reads are fine under a protected profile
        assertThat(fx(false, true).snapshot(TableSpec.parseList("orders")).get("orders").rows()).hasSize(1);
        DbFixtures.State seeded = new DbFixtures.State();
        fx(true, false).seed(seeded, shopJson(), List.of());
        assertThatThrownBy(() -> fx(true, true).teardown(seeded)).hasMessageContaining("protected");
        assertThat(count("select count(*) from orders")).isEqualTo(3);
    }

    @Test
    void sqlAndCsvFixturesKeylessAndExplicitKeys() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("seed.sql", "insert into audit values ('a');\ninsert into audit values ('a');\n"
                + "update orders set status = 'TOUCHED' where id = 100;", null), TableSpec.parseList("orders"));
        f.seed(st, FixtureLoader.parse("lines.csv", "order_id,line_no,qty\n1,1,2\n1,2,5\n", null), TableSpec.parseList("lines(order_id+line_no)"));
        assertThat(st.tables()).containsExactly("audit", "orders", "lines");
        x("insert into audit values ('b')");
        x("delete from audit where msg = 'a'");
        x("update lines set qty = 9 where line_no = 2");
        Map<String, TableSnapshot> s = f.snapshot(TableSpec.parseList("lines(order_id+line_no)"));
        x("update lines set qty = 10 where line_no = 2");
        assertThat(DiffExpect.parse("updated lines 1").check(f.diff(s))).isEmpty();
        f.restore(st, List.of());
        assertThat(count("select count(*) from audit where msg = 'a'")).isEqualTo(2);
        assertThat(count("select count(*) from audit")).isEqualTo(2);
        assertThat(count("select qty from lines where line_no = 2")).isEqualTo(5);
        f.teardown(st);
        assertThat(count("select count(*) from audit")).isZero();
        assertThat(count("select count(*) from lines")).isZero();
        assertThat(count("select count(*) from orders where status = 'OLD'")).isEqualTo(1);   // the update was undone
    }

    @Test
    void identifiersAreCheckedValuesAreBound() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        assertThatThrownBy(() -> f.seed(st, FixtureLoader.parse("x.json", "{\"orders; drop table orders\": [{\"id\": 9}]}", null), List.of()))
                .hasMessageContaining("not a plain SQL identifier");
        assertThatThrownBy(() -> f.seed(st, FixtureLoader.parse("orders.json", "[{\"id) values (9); drop table orders; --\": 9}]", null), List.of()))
                .hasMessageContaining("not a plain SQL identifier");
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThatThrownBy(() -> f.snapshot(List.of())).hasMessageContaining("at least one table");
    }

    @Test
    void aFailedFixtureCanStillBeTornDown() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        Fixture bad = FixtureLoader.parse("bad.json", "{\"orders\": [{\"id\": 7, \"customer\": \"a\", \"status\": \"N\"}, {\"id\": 7, \"customer\": \"dup\", \"status\": \"N\"}]}", null);
        assertThatThrownBy(() -> f.seed(st, bad, List.of())).isInstanceOf(DbException.class);
        assertThat(count("select count(*) from orders")).isEqualTo(2);   // the first row went in
        f.teardown(st);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
    }

    @Test
    void tooBigATableIsRefused() {
        x("create table big(id int primary key)");
        x("insert into big select x from system_range(1, " + (StoreDialect.MAX_SNAPSHOT_ROWS + 1) + ")");
        assertThatThrownBy(() -> fx(true, false).snapshot(TableSpec.parseList("big"))).hasMessageContaining("more than");
    }

    // ---- blind-verifier round 1 regressions ----

    @Test
    void restoreKeepsForeignKeysValidWhenARowMovesToANewParent() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, shopJson(), List.of());
        x("insert into orders values (3, 'new', 'NEW')");
        x("update payments set order_id = 3 where id = 10");   // the payment now points at a row restore must delete
        assertThat(f.restore(st, List.of())).contains("1 removed, 1 updated back");
        assertThat(count("select order_id from payments where id = 10")).isEqualTo(1);
        assertThat(count("select count(*) from orders where id = 3")).isZero();
        x("delete from payments");
        x("delete from orders where id = 1");   // a parent and its child both gone: re-inserted parents first
        f.restore(st, List.of());
        assertThat(count("select count(*) from payments where id = 10")).isEqualTo(1);
    }

    @Test
    void generatedColumnsAreNeverWrittenBack() {
        x("create table g(id int primary key, a int, b int generated always as (a * 2))");
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("g.json", "[{\"id\": 1, \"a\": 1}, {\"id\": 2, \"a\": 5}]", null), List.of());
        x("update g set a = 7 where id = 1");
        x("delete from g where id = 2");
        f.restore(st, List.of());
        assertThat(count("select b from g where id = 1")).isEqualTo(2);
        assertThat(count("select b from g where id = 2")).isEqualTo(10);
        f.teardown(st);
        assertThat(count("select count(*) from g")).isZero();
    }

    @Test
    void aKeyThatIsNotUniqueIsRefusedBeforeAnyWrite() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        x("insert into lines values (1, 1, 2), (1, 1, 3)");
        assertThatThrownBy(() -> f.seed(st, FixtureLoader.parse("lines.csv", "order_id,line_no,qty\n2,1,1\n", null), TableSpec.parseList("lines(order_id+line_no)")))
                .isInstanceOf(DbException.class).hasMessageContaining("is not unique");
        assertThat(count("select count(*) from lines")).isEqualTo(2);   // untouched
    }

    @Test
    void sqlFixturesTrackUpdateAndDeleteTargets() {
        DbFixtures f = fx(true, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("touch.sql", "update orders set status = 'X' where id = 100; delete from audit", null), List.of());
        assertThat(st.tables()).containsExactly("orders", "audit");
        f.teardown(st);
        assertThat(count("select count(*) from orders where status = 'OLD'")).isEqualTo(1);
    }

    @Test
    void anUnqualifiedExpectationMatchesASchemaQualifiedSnapshot() {
        DbFixtures f = fx(true, false);
        Map<String, TableSnapshot> s = f.snapshot(TableSpec.parseList("PUBLIC.ORDERS"));
        x("insert into orders values (9, 'z', 'NEW')");
        assertThat(DiffExpect.parse("inserted orders 1").check(f.diff(s))).isEmpty();
        assertThat(DiffExpect.parse("inserted public.orders 1").check(f.diff(s))).isEmpty();
        assertThat(DiffExpect.parse("inserted other.orders 1").check(f.diff(s))).isNotEmpty();
    }
}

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
package com.gatf.db.check;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.db.DbConfig;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.JdbcDbProvider;
import com.gatf.db.MongoDbProvider;
import com.gatf.db.MongoDbProviderTest.FakeMongo;

/** Δ185 R1/R2: the check runner on H2 (real JDBC) and a Proxy-built Mongo client, polling with a fake clock. */
class DbCheckTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    static final String PASSWORD = "Db185-Sekr1t-pw";
    private JdbcDbProvider h2;

    @BeforeEach
    void open() {
        h2 = new JdbcDbProvider();
        h2.open(DbConfig.builder("orders").url("jdbc:h2:mem:dbcheck" + SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1")
                .driverClass("org.h2.Driver").user("sa").password(PASSWORD).build());
        h2.execute(DbQuery.of("create table orders(id int primary key, email varchar(80), status varchar(20), total decimal(10,2), shipped_at timestamp)").build());
        h2.execute(DbQuery.of("insert into orders values (1, 'a@x.io', 'PAID', 10.50, null), (2, 'b@x.io', 'NEW', 3.00, null)").build());
    }

    @AfterEach
    void close() {
        h2.close();
    }

    static Function<String, Optional<Object>> binds(Object... kv) {
        return n -> {
            for (int i = 0; i < kv.length; i += 2) if (kv[i].equals(n)) return Optional.of(kv[i + 1]);
            return Optional.empty();
        };
    }

    private static DbCheck check(String q, String rows, List<String> cols, Function<String, Optional<Object>> b) {
        return DbCheck.builder("orders", q, DbExpect.parse(rows, cols)).binds(b).build();
    }

    @Test
    void rowCheckPassesAndFailsWithARowDiff() {
        DbCheckResult ok = check("select status, total from orders where id = :id", "== 1", List.of("status == PAID", "total == 10.5"), binds("id", 1))
                .run(h2);
        assertThat(ok.passed).as(ok.detail()).isTrue();
        assertThat(ok.rowCount).isEqualTo(1);
        assertThat(ok.attempts).isEqualTo(1);
        assertThat(ok.binds).as("masked: type and length only").containsExactly(Map.entry("id", "Integer(1)"));
        assertThat(ok.rows).containsExactly(Map.of("STATUS", "PAID", "TOTAL", "10.50"));
        assertThat(ok.summary()).startsWith("db orders: ok, 1 row(s) in ");

        DbCheckResult bad = check("select status, total from orders where id = :id", "== 1", List.of("status == SHIPPED"), binds("id", 2))
                .run(h2);
        assertThat(bad.passed).isFalse();
        assertThat(bad.message).isEqualTo("row 1: status expected == 'SHIPPED', got 'NEW'");
        assertThat(bad.detail()).contains("query: select status, total from orders where id = :id", "binds: {id=Integer(1)}",
                "expected: rows == 1; status == SHIPPED", "actual: 1 row(s)", "1: {STATUS=NEW, TOTAL=3.00}",
                "- row 1: status expected == 'SHIPPED', got 'NEW'");
        Map<String, Object> m = bad.toMap();
        assertThat(m).containsEntry("dataSource", "orders").containsEntry("passed", false).containsEntry("rowCount", 1)
                .containsKeys("query", "binds", "expected", "rows", "columns", "durationMs", "queryMs", "attempts", "mismatches");
    }

    @Test
    void injectionTextIsBoundNotExecuted() {
        DbCheckResult r = check("select id from orders where email = :email", "== 0", null, binds("email", "' OR 1=1 --")).run(h2);
        assertThat(r.passed).as(r.detail()).isTrue();
        assertThat(h2.query(DbQuery.of("select count(*) as n from orders").build()).rows().get(0).get("N")).isEqualTo(2L);
    }

    @Test
    void writesAreRefusedAndBrokenQueriesFailAtOnce() {
        AtomicInteger sleeps = new AtomicInteger();
        DbCheck del = DbCheck.builder("orders", "delete from orders", DbExpect.parse("0", null)).within(5000, 10).build();
        DbCheckResult r = del.run(h2, System::currentTimeMillis, ms -> sleeps.incrementAndGet());
        assertThat(r.passed).isFalse();
        assertThat(r.message).startsWith("query failed: ").contains("Only queries that return rows");
        DbCheck sneaky = DbCheck.builder("orders", "with x as (delete from orders returning *) select * from x", DbExpect.parse("0", null)).build();
        assertThat(sneaky.run(h2).message).startsWith("query failed: ");
        assertThat(h2.query(DbQuery.of("select id from orders").build()).size()).isEqualTo(2);

        DbCheckResult broken = DbCheck.builder("orders", "select nope from orders", DbExpect.parse("1", null)).within(5000, 10).build()
                .run(h2, System::currentTimeMillis, ms -> sleeps.incrementAndGet());
        assertThat(broken.passed).isFalse();
        assertThat(broken.attempts).isEqualTo(1);
        assertThat(broken.message).contains("Query failed on orders").contains("NOPE");
        assertThat(sleeps.get()).as("a broken query is not polled").isZero();

        DbCheckResult unbound = check("select id from orders where id = :missing", "1", null, binds()).run(h2);
        assertThat(unbound.message).contains("No value bound for :missing");
        assertThat(DbCheck.builder("orders", "select 1", DbExpect.parse("1", null)).build().run(null).message).contains("no database provider");
    }

    @Test
    void pollingPassesOnceTheWriterCommitsAndTimesOutOtherwise() {
        AtomicLong now = new AtomicLong(1_000);
        AtomicInteger polls = new AtomicInteger();
        DbCheck c = DbCheck.builder("orders", "select status from orders where id = 3", DbExpect.parse("== 1", List.of("status == PAID")))
                .within(2000, 250).build();
        DbCheckResult r = c.run(h2, now::get, ms -> {
            assertThat(ms).isEqualTo(250);
            now.addAndGet(ms);
            if (polls.incrementAndGet() == 3) {
                h2.execute(DbQuery.of("insert into orders values (3, 'c@x.io', 'PAID', 1, null)").build());   // the async writer commits
            }
        });
        assertThat(r.passed).as(r.detail()).isTrue();
        assertThat(r.attempts).isEqualTo(4);
        assertThat(r.durationMs).isEqualTo(750);
        assertThat(r.expected).contains("within 2s poll 250ms");

        AtomicLong t = new AtomicLong(0);
        DbCheck never = DbCheck.builder("orders", "select status from orders where id = 9", DbExpect.parse("== 1", null)).within(1000, 300).build();
        DbCheckResult to = never.run(h2, t::get, ms -> t.addAndGet(ms));
        assertThat(to.passed).isFalse();
        assertThat(to.attempts).isEqualTo(5);   // 0, 300, 600, 900, 1000
        assertThat(to.message).isEqualTo("not satisfied within 1s (5 attempts): expected rows == 1, got 0");
        assertThat(to.durationMs).isEqualTo(1000);
    }

    @Test
    void pollingWithARealWriterThread() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        Thread writer = new Thread(() -> {
            started.countDown();
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                return;
            }
            h2.execute(DbQuery.of("update orders set status = 'SHIPPED', shipped_at = current_timestamp where id = 2").build());
        });
        writer.start();
        started.await(5, TimeUnit.SECONDS);
        DbCheckResult r = DbCheck.builder("orders", "select status, shipped_at from orders where id = :id",
                DbExpect.parse("1", List.of("status == SHIPPED", "shipped_at != null"))).binds(binds("id", 2)).within(5000, 50).build().run(h2);
        writer.join(5000);
        assertThat(r.passed).as(r.detail()).isTrue();
        assertThat(r.attempts).isGreaterThan(1);
    }

    @Test
    void sideEffectingFunctionsAreRefusedBeforeTheyRun() throws Exception {
        h2.execute(DbQuery.of("create sequence s1").build());
        java.nio.file.Path f = java.nio.file.Files.createTempFile("db185", ".txt");
        java.nio.file.Files.delete(f);
        for (String q : new String[] {"select next value for s1", "select nextval('s1')", "select s1.nextval from dual",
                "select file_write('x', '" + f + "')", "select csvwrite('" + f + "', 'select 1')", "select setval('s1', 9)"}) {
            DbCheckResult r = DbCheck.builder("orders", q, DbExpect.parse(">= 0", null)).build().run(h2);
            assertThat(r.passed).as(q).isFalse();
            assertThat(r.message).as(q).startsWith("query refused: read-only assertions don't call side-effecting functions");
            assertThat(r.attempts).isZero();
        }
        assertThat(f).doesNotExist();
        assertThat(h2.query(DbQuery.of("select next value for s1 as v").build()).rows().get(0).get("V")).isEqualTo(1L);   // never stepped
        // names inside strings, comments or as plain columns are fine
        assertThat(check("select 'nextval(' as script, 1 as file_write /* csvwrite( */", "1", null, binds()).run(h2).passed).isTrue();
        assertThat(DbCheck.sideEffect("{\"x\": \"nextval(\"}", "c")).as("Mongo queries are not SQL").isNull();
    }

    @Test
    void bindValuesNeverReachTheResult() throws Exception {
        DbCheckResult r = check("select id from orders where email = :email", "== 1", null, binds("email", "sk_live_NOT_A_REGISTERED_secret")).run(h2);
        String all = r.detail() + r.summary() + new ObjectMapper().writeValueAsString(r.toMap());
        assertThat(all).doesNotContain("sk_live_NOT_A_REGISTERED_secret").contains("email=String(31)");
    }

    @Test
    void tooManyRowsFailsInsteadOfExhaustingMemory() {
        DbProvider fake = new DbProvider() {
            public String kind() { return "fake"; }
            public void open(DbConfig c) { }
            public DbResult query(DbQuery q) {
                assertThat(q.readOnly()).isTrue();
                assertThat(q.maxRows()).isEqualTo(DbCheck.MAX_FETCH + 1);
                List<Map<String, Object>> rows = new java.util.ArrayList<>();
                for (int i = 0; i <= DbCheck.MAX_FETCH; i++) rows.add(Map.of("i", i));
                return new DbResult(List.of("i"), rows, 1);
            }
            public long execute(DbQuery q) { throw new AssertionError(); }
            public String describe() { return "fake"; }
            public void close() { }
        };
        DbCheckResult r = DbCheck.builder("big", "select * from t", DbExpect.parse(">= 1", null)).build().run(fake);
        assertThat(r.passed).isFalse();
        assertThat(r.message).contains("more than 10000 rows");
        assertThat(r.rows).hasSize(DbCheck.DEFAULT_SHOW_ROWS);
    }

    @Test
    void noPasswordInResultsEvenWhenAColumnHoldsIt() throws Exception {
        h2.execute(DbQuery.of("create table creds(id int, secret varchar(60))").build());
        h2.execute(DbQuery.of("insert into creds values (1, '" + PASSWORD + "')").build());
        DbCheckResult r = check("select secret from creds where secret = :pw", "1", List.of("secret == WRONG"), binds("pw", PASSWORD)).run(h2);
        String all = r.detail() + r.summary() + new ObjectMapper().writeValueAsString(r.toMap());
        assertThat(all).doesNotContain(PASSWORD).contains("****");
    }

    @Test
    void mongoFindAndAggregateThroughTheSpi() {
        FakeMongo fake = new FakeMongo();
        fake.docs.add(new Document("orderId", "o-1").append("status", "A")
                .append("actor", new Document("name", "admin")).append("items", List.of(new Document("sku", "X"), new Document("sku", "Y"))));
        fake.docs.add(new Document("orderId", "o-2").append("status", "B"));
        MongoDbProvider m = new MongoDbProvider(fake::client);
        m.open(DbConfig.builder("events").url("mongodb://localhost:27017").option("database", "shop").build());
        try {
            DbCheckResult r = DbCheck.builder("events", "{\"orderId\": \":id\"}",
                    DbExpect.parse("== 1", List.of("status == A", "$.actor.name ~ adm.*", "items.1.sku == Y", "$.items[0].sku == X")))
                    .target("audit").binds(binds("id", "o-1")).build().run(m);
            assertThat(r.passed).as(r.detail()).isTrue();
            assertThat(fake.lastCollection).isEqualTo("audit");
            assertThat(r.target).isEqualTo("audit");

            DbCheckResult agg = DbCheck.builder("events", "[{\"$match\": {\"status\": \"B\"}}]", DbExpect.parse("1", List.of("orderId == o-2")))
                    .target("audit").build().run(m);
            assertThat(agg.passed).as(agg.detail()).isTrue();

            DbCheckResult out = DbCheck.builder("events", "[{\"$match\": {}}, {\"$out\": \"copy\"}]", DbExpect.parse("1", null))
                    .target("audit").build().run(m);
            assertThat(out.passed).isFalse();
            assertThat(out.message).contains("$out / $merge stages are refused");
        } finally {
            m.close();
        }
    }
}

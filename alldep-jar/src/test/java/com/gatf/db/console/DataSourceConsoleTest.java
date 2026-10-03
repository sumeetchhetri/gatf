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
package com.gatf.db.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.db.DbConfig;
import com.gatf.db.DbQuery;
import com.gatf.db.JdbcDbProvider;
import com.gatf.executor.dataprovider.GatfTestDataSource;
import com.gatf.executor.dataprovider.MongoDBTestDataSource;
import com.gatf.executor.dataprovider.SQLDatabaseTestDataSource;
import com.gatf.executor.dataprovider.TestDataSource;

/** Δ201: list, test connection and the read-only query console against H2 (R2); no password in any answer. */
class DataSourceConsoleTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String PW = "Console-Pw-4242";
    private static final ObjectMapper OM = new ObjectMapper();
    private String url;
    private JdbcDbProvider keep;

    @BeforeEach
    void db() {
        url = "jdbc:h2:mem:console" + SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1";
        keep = new JdbcDbProvider();
        keep.open(DbConfig.builder("k").url(url).driverClass("org.h2.Driver").user("sa").password(PW).build());
        keep.execute(DbQuery.of("create table t(id int primary key, name varchar(20))").build());
        keep.execute(DbQuery.of("insert into t select x, 'n' || x from system_range(1, 30)").build());
    }

    @AfterEach
    void close() {
        keep.close();
        com.gatf.db.DbTestSupport.clearMask();
    }

    private GatfTestDataSource sql(String password) {
        GatfTestDataSource s = new GatfTestDataSource();
        s.setDataSourceName("shop");
        s.setDataSourceClass(SQLDatabaseTestDataSource.class.getName());
        s.setArgs(new String[] {url, "org.h2.Driver", "sa", password});
        return s;
    }

    private static DataSourceConsole.Opener opener() {
        return DataSourceConsole.opener(DataSourceConsoleTest.class.getClassLoader());
    }

    @Test
    void listNeverCarriesThePassword() throws Exception {
        GatfTestDataSource m = new GatfTestDataSource();
        m.setDataSourceName("docs");
        m.setDataSourceClass(MongoDBTestDataSource.class.getName());
        m.setArgs(new String[] {"localhost", "27017", "shop", "app", "Mongo-Pw-99"});
        m.setAllowWrites(true);
        GatfTestDataSource u = sql(PW);
        u.setArgs(new String[] {"jdbc:postgresql://db:5432/app?user=app&password=" + PW, "org.postgresql.Driver", "app", PW});
        List<Map<String, Object>> l = DataSourceConsole.list(List.of(u, m));
        String json = OM.writeValueAsString(l);
        assertThat(json).doesNotContain(PW).doesNotContain("Mongo-Pw-99");
        assertThat(l.get(0)).containsEntry("kind", "jdbc").containsEntry("hasPassword", true).containsEntry("allowWrites", false);
        assertThat((String) l.get(0).get("url")).contains("password=****");
        assertThat(l.get(1)).containsEntry("kind", "mongo").containsEntry("url", "mongodb://localhost:27017/shop").containsEntry("allowWrites", true);
        assertThat(DataSourceConsole.find(List.of(sql(PW)), "shop")).isNotNull();
        assertThat(DataSourceConsole.find(List.of(sql(PW)), "x")).isNull();
    }

    @Test
    void testConnectionReportsSuccessAndFailureWithoutThePassword() {
        Map<String, Object> ok = DataSourceConsole.test(sql(PW), opener(), 10);
        assertThat(ok).containsEntry("ok", true);
        assertThat(String.valueOf(ok.get("message"))).startsWith("Connected").doesNotContain(PW);

        GatfTestDataSource wrong = sql("Wrong-Secret-123");
        wrong.setArgs(new String[] {"jdbc:h2:tcp://127.0.0.1:1/nowhere;password=Wrong-Secret-123", "org.h2.Driver", "sa", "Wrong-Secret-123"});
        Map<String, Object> bad = DataSourceConsole.test(wrong, opener(), 10);
        assertThat(bad).containsEntry("ok", false);
        assertThat(String.valueOf(bad.get("message"))).isNotEmpty().doesNotContain("Wrong-Secret-123");

        GatfTestDataSource noDriver = sql(PW);
        noDriver.setArgs(new String[] {"jdbc:nope://x", "com.example.NoSuchDriver", "sa", PW});
        Map<String, Object> nd = DataSourceConsole.test(noDriver, opener(), 10);
        assertThat(nd).containsEntry("ok", false);
        assertThat(String.valueOf(nd.get("message"))).doesNotContain(PW);
    }

    @Test
    void consoleRefusesAnythingButASelect() {
        for (String q : new String[] {"delete from t", "update t set name = 'x'", "drop table t", "select 1; delete from t",
                "with d as (delete from t returning *) select * from d", "select * from t for update", "insert into t values (99, 'x')", " "}) {
            Map<String, Object> r = DataSourceConsole.query(sql(PW), opener(), q, null, null, null);
            assertThat(r).as(q).containsEntry("refused", true).containsKey("error");
        }
        assertThat(((Number) keep.query(DbQuery.of("select count(*) c from t").build()).rows().get(0).get("C")).intValue()).isEqualTo(30);
    }

    @Test
    void consoleCapsRowsAndMasksErrors() {
        Map<String, Object> r = DataSourceConsole.query(sql(PW), opener(), "select id, name from t order by id", null, 5, 5);
        assertThat((List<?>) r.get("rows")).hasSize(5);
        assertThat(r).containsEntry("truncated", true).containsEntry("maxRows", 5);
        assertThat(r.get("columns")).isEqualTo(List.of("ID", "NAME"));
        Map<String, Object> all = DataSourceConsole.query(sql(PW), opener(), "select id from t", null, 100000, null);
        assertThat(all).containsEntry("maxRows", DataSourceConsole.MAX_ROWS).containsEntry("truncated", false);
        assertThat((List<?>) all.get("rows")).hasSize(30);
        Map<String, Object> err = DataSourceConsole.query(sql(PW), opener(), "select nope from t where x = '" + PW + "'", null, null, null);
        assertThat(String.valueOf(err.get("error"))).isNotEmpty().doesNotContain(PW);
        assertThat(err).doesNotContainKey("refused");
    }

    @Test
    void timeoutIsReported() {
        DataSourceConsole.Opener slow = ds -> {
            Thread.sleep(5000);
            return new TestDataSource() {
                @Override public java.util.List<Map<String, String>> provide(com.gatf.executor.dataprovider.GatfTestDataProvider p, com.gatf.executor.core.AcceptanceTestContext c) { return null; }
                @Override public boolean execute(String q) { return false; }
            };
        };
        long t0 = System.nanoTime();
        Map<String, Object> r = DataSourceConsole.test(sql(PW), slow, 1);
        assertThat(r).containsEntry("ok", false);
        assertThat(String.valueOf(r.get("message"))).contains("Timed out after 1s");
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(4000);
        Map<String, Object> q = DataSourceConsole.query(sql(PW), slow, "select 1", null, null, 1);
        assertThat(String.valueOf(q.get("error"))).contains("Timed out");
    }

    @Test
    void customAndMongoNeedTheirInputs() {
        GatfTestDataSource c = new GatfTestDataSource();
        c.setDataSourceName("c");
        c.setDataSourceClass("com.example.Custom");
        c.setArgs(new String[] {"x", "TopSecretArg"});
        assertThat(DataSourceConsole.query(c, opener(), "select 1", null, null, null)).containsEntry("refused", true);
        assertThat(DataSourceConsole.describe(c)).containsEntry("kind", "custom").containsEntry("url", null);
        assertThat(String.valueOf(DataSourceConsole.test(c, opener(), 5).get("message"))).doesNotContain("TopSecretArg");
        GatfTestDataSource m = new GatfTestDataSource();
        m.setDataSourceName("m");
        m.setDataSourceClass(MongoDBTestDataSource.class.getName());
        m.setArgs(new String[] {"h", "1", "db"});
        assertThat(DataSourceConsole.query(m, opener(), "{}", " ", null, null)).containsEntry("refused", true);
    }

    // ---- blind-verifier round 1 regressions ----

    @Test
    void sideEffectFunctionsAreRefused(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) {
        keep.execute(DbQuery.of("create sequence s").build());
        String out = tmp.resolve("leak.csv").toString().replace("\\", "/");
        for (String q : new String[] {"SELECT CSVWRITE('" + out + "', 'SELECT * FROM T')", "select file_write('x', '" + out + "')",
                "select file_read('/etc/hostname')", "select next value for s", "select nextval('s')", "select set(@v, 1)",
                "select * from csvread('" + out + "')", "SELECT LOAD_FILE('/etc/passwd')", "select pg_read_file('x')",
                "select 1 into outfile '/tmp/x'", "select dbms_pipe.receive_message('a', 1) from dual"}) {
            Map<String, Object> r = DataSourceConsole.query(sql(PW), opener(), q, null, null, null);
            assertThat(r).as(q).containsEntry("refused", true);
        }
        assertThat(new java.io.File(out)).doesNotExist();
        assertThat(DataSourceConsole.query(sql(PW), opener(), "select name as set_name, 'file_write(' from t where id = 1", null, null, null))
                .doesNotContainKey("refused").doesNotContainKey("error");
        assertThat(((Number) keep.query(DbQuery.of("select next value for s").build()).rows().get(0).values().iterator().next()).intValue()).isEqualTo(1);
    }

    @Test
    void bigCellsAreCut() {
        Map<String, Object> r = DataSourceConsole.query(sql(PW), opener(), "select repeat('x', 100000) as big", null, null, null);
        @SuppressWarnings("unchecked")
        String big = (String) ((List<Map<String, Object>>) r.get("rows")).get(0).get("BIG");
        assertThat(big).hasSizeLessThan(DataSourceConsole.MAX_CELL_CHARS + 40).endsWith("(100000 chars)");
    }

    @Test
    void passwordsWithAtSignsAndMongoHostCredentialsAreMasked() throws Exception {
        GatfTestDataSource at = sql(PW);
        at.setArgs(new String[] {"jdbc:mysql://sa:p@ss-Word9@db:3306/app", "com.mysql.Driver", "sa", "p@ss-Word9"});
        GatfTestDataSource m = new GatfTestDataSource();
        m.setDataSourceName("docs");
        m.setDataSourceClass(MongoDBTestDataSource.class.getName());
        m.setArgs(new String[] {"app:Mongo-Host-Pw7@localhost", "27017", "shop"});
        String json = OM.writeValueAsString(DataSourceConsole.list(List.of(at, m)));
        assertThat(json).doesNotContain("ss-Word9").doesNotContain("Mongo-Host-Pw7");
        assertThat(String.valueOf(DataSourceConsole.test(at, opener(), 5).get("message"))).doesNotContain("ss-Word9");
    }
}

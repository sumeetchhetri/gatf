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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbQuery;
import com.gatf.db.JdbcDbProvider;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.dataprovider.GatfTestDataConfig;
import com.gatf.executor.dataprovider.GatfTestDataSource;
import com.gatf.executor.dataprovider.GatfTestDataSourceHook;
import com.gatf.executor.dataprovider.SQLDatabaseTestDataSource;
import com.gatf.executor.env.EnvProfiles;

/**
 * Δ201 accept, through the real run context (R2, H2): a suite seeds (start-up hook), runs, diff-asserts one inserted
 * row (the seleasy steps' run-time entry), resets per case (a post-execution hook) and tears down at shutdown.
 */
class DbStepsAcceptTest {

    private static final AtomicInteger SEQ = new AtomicInteger();
    @TempDir Path dir;
    private String url;
    private final Object script = new Object();

    @BeforeEach
    void setUp() throws Exception {
        EnvProfiles.reset();
        DbSteps.reset();
        url = "jdbc:h2:mem:accept" + SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1";
        Files.writeString(dir.resolve("shop.json"), "{\"orders\": [{\"id\": 1, \"customer\": \"acme\"}], \"payments\": [{\"id\": 10, \"order_id\": 1, \"state\": \"PENDING\"}]}");
        Files.writeString(dir.resolve("more.csv"), "id,customer\n2,beta\n");
    }

    @AfterEach
    void tearDown() {
        EnvProfiles.reset();
        com.gatf.db.DbTestSupport.clearMask();
    }

    private static GatfTestDataSource src(String name, String url, boolean allowWrites) {
        GatfTestDataSource s = new GatfTestDataSource();
        s.setDataSourceName(name);
        s.setDataSourceClass(SQLDatabaseTestDataSource.class.getName());
        s.setArgs(new String[] {url, "org.h2.Driver", "sa", "Accept-pw-77"});
        s.setAllowWrites(allowWrites);
        return s;
    }

    private static GatfTestDataSourceHook hook(String name, String ds, String fixture, boolean start, boolean shutdown, String... files) {
        GatfTestDataSourceHook h = new GatfTestDataSourceHook();
        h.setHookName(name);
        h.setDataSourceName(ds);
        h.setFixture(fixture);
        h.setFixtureFiles(files.length == 0 ? null : files);
        h.setExecuteOnStart(start);
        h.setExecuteOnShutdown(shutdown);
        return h;
    }

    private boolean compareTtl;

    private AcceptanceTestContext context(boolean allowWrites, GatfTestDataSourceHook... fixtureHooks) {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCasesBasePath(dir.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext(c, getClass().getClassLoader());
        GatfTestDataConfig cfg = new GatfTestDataConfig();
        List<GatfTestDataSource> list = new ArrayList<>();
        list.add(src("shop", url, allowWrites));
        list.get(0).setCompareTtl(compareTtl);   // Δ219
        cfg.setDataSourceList(list);
        List<GatfTestDataSourceHook> hooks = new ArrayList<>();
        GatfTestDataSourceHook schema = new GatfTestDataSourceHook();
        schema.setHookName("schema");
        schema.setDataSourceName("shop");
        schema.setExecuteOnStart(true);
        schema.setQueryStrs(new String[] {"create table if not exists orders(id int primary key, customer varchar(20))",
            "create table if not exists payments(id int primary key, order_id int references orders(id), state varchar(10))"});
        hooks.add(schema);
        for (GatfTestDataSourceHook h : fixtureHooks) hooks.add(h);
        cfg.setDataSourceHooks(hooks);
        ctx.handleTestDataSourcesAndHooks(cfg);
        return ctx;
    }

    private long count(String sql) {
        JdbcDbProvider p = new JdbcDbProvider();
        p.open(DbConfig.builder("check").url(url).driverClass("org.h2.Driver").user("sa").password("Accept-pw-77").build());
        try {
            return ((Number) p.query(DbQuery.of(sql).build()).rows().get(0).values().iterator().next()).longValue();
        } finally {
            p.close();
        }
    }

    private static String[] a(String... kv) {
        return kv;
    }

    @Test
    void compareTtlIsCarriedFromTheConfigToTheDataSource() {   // Δ219
        assertThat(context(true).getDSN("shop").isCompareTtl()).isFalse();
        compareTtl = true;
        AcceptanceTestContext ctx = context(true);
        assertThat(ctx.getDSN("shop").isCompareTtl()).isTrue();
        Object owner = new Object();
        DbSteps.run(ctx, owner, "snapshot", a("dsn", "shop", "tables", "orders", "name", "t"));
        assertThat(DbSteps.run(ctx, owner, "diff", a("name", "t", "expect", "none"))).contains("as expected");   // no TTLs on SQL
    }

    @Test
    void suiteSeedsRunsDiffAssertsOneInsertedRowAndTearsDown() {
        AcceptanceTestContext ctx = context(true,
                hook("seedShop", "shop", "seed", true, false, "shop.json"),
                hook("resetShop", "shop", "restore", false, false),
                hook("dropShop", "shop", "teardown", false, true));
        assertThat(count("select count(*) from orders")).isEqualTo(1);   // seeded at start-up

        // the seleasy steps, exactly as the generated code calls them
        assertThat(DbSteps.run(ctx, script, "snapshot", a("dsn", "shop", "tables", "orders,payments", "name", "before"))).contains("snapshot before");
        ctx.getSQLDSN("shop").getDbProvider().execute(DbQuery.of("insert into orders values (2, 'new')").build());
        assertThat(DbSteps.run(ctx, script, "diff", a("name", "before", "expect", "inserted orders 1"))).contains("as expected");
        assertThatThrownBy(() -> DbSteps.run(ctx, script, "diff", a("name", "before", "expect", "none")))
                .isInstanceOf(AssertionError.class).hasMessageContaining("expected inserted orders == 0 (not in the expectation), got 1").hasMessageContaining("ID=2");
        assertThatThrownBy(() -> DbSteps.run(ctx, new Object(), "diff", a("name", "before", "expect", "none"))).hasMessageContaining("no snapshot named before");

        // per case: the post-execution hook resets to the seeded state
        ctx.executeDataSourceHook("resetShop");
        assertThat(count("select count(*) from orders")).isEqualTo(1);

        // a script can seed more on top, then restore one table
        DbSteps.run(ctx, script, "seed", a("dsn", "shop", "file", "more.csv", "into", "orders"));
        assertThat(count("select count(*) from orders")).isEqualTo(2);
        ctx.getSQLDSN("shop").getDbProvider().execute(DbQuery.of("update orders set customer = 'x'").build());
        DbSteps.run(ctx, script, "restore", a("dsn", "shop", "tables", "orders"));
        assertThat(count("select count(*) from orders where customer in ('acme', 'beta')")).isEqualTo(2);

        // shutdown runs the teardown hook: back to the pre-seed state (empty tables)
        ctx.shutdown();
        assertThat(count("select count(*) from orders")).isZero();
        assertThat(count("select count(*) from payments")).isZero();
    }

    @Test
    void writesAreRefusedWithoutAllowWritesOrUnderAProtectedProfile() {
        AcceptanceTestContext ro = context(false);
        assertThatThrownBy(() -> DbSteps.run(ro, script, "seed", a("dsn", "shop", "file", "shop.json")))
                .isInstanceOf(DbException.class).hasMessageContaining("allowWrites: true");
        // reads still work
        assertThat(DbSteps.run(ro, script, "snapshot", a("dsn", "shop", "tables", "orders", "name", "s"))).contains("0 row(s)");
        ro.shutdown();

        AcceptanceTestContext prod = context(true);
        prod.getGatfExecutorConfig().setActiveProfile("prod");
        prod.getGatfExecutorConfig().setActiveProfileProtected(true);
        assertThatThrownBy(() -> DbSteps.run(prod, script, "seed", a("dsn", "shop", "file", "shop.json")))
                .hasMessageContaining("'prod' is marked protected");
        assertThatThrownBy(() -> DbSteps.run(prod, script, "restore", a("dsn", "shop"))).hasMessageContaining("protected");
        assertThat(count("select count(*) from orders")).isZero();
        prod.shutdown();
    }

    @Test
    void badStepsAndHooksFailClearly() {
        AcceptanceTestContext ctx = context(true);
        assertThatThrownBy(() -> DbSteps.run(ctx, script, "seed", a("dsn", "nope", "file", "shop.json"))).hasMessageContaining("no data source named nope");
        assertThatThrownBy(() -> DbSteps.run(ctx, script, "seed", a("dsn", "shop", "file", "missing.json"))).hasMessageContaining("not found");
        assertThatThrownBy(() -> DbSteps.run(ctx, script, "restore", a("dsn", "shop"))).hasMessageContaining("nothing was seeded");
        ctx.shutdown();
        assertThatThrownBy(() -> context(true, hook("bad", "shop", "reseed", true, false))).hasMessageContaining("seed, restore or teardown");
        assertThatThrownBy(() -> context(true, hook("bad2", "shop", "seed", false, false))).hasMessageContaining("needs fixtureFiles");
        GatfTestDataSourceHook both = hook("both", "shop", "seed", false, false, "shop.json");
        both.setQueryStrs(new String[] {"delete from orders"});
        assertThatThrownBy(() -> context(true, both)).hasMessageContaining("not queryStrs");
        // a failed start-up seed stops the run (unlike a failing query hook, which is only logged)
        assertThatThrownBy(() -> context(true, hook("bad3", "shop", "seed", true, false, "missing.json"))).hasMessageContaining("not found");
    }

    @Test
    void aValidateOnlyContextNeverSeeds() throws Exception {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCasesBasePath(dir.toString());
        c.setOutFilesBasePath(dir.toString());
        c.setOutFilesDir("out");
        c.setBaseUrl("http://localhost:1");
        GatfTestDataConfig cfg = new GatfTestDataConfig();
        List<GatfTestDataSource> list = new ArrayList<>();
        list.add(src("shop", url, true));
        cfg.setDataSourceList(list);
        List<GatfTestDataSourceHook> hooks = new ArrayList<>();
        GatfTestDataSourceHook schema = new GatfTestDataSourceHook();
        schema.setHookName("schema");
        schema.setDataSourceName("shop");
        schema.setExecuteOnStart(true);
        schema.setQueryStrs(new String[] {"create table if not exists orders(id int primary key, customer varchar(20))",
            "create table if not exists payments(id int primary key, order_id int, state varchar(10))"});
        hooks.add(schema);
        hooks.add(hook("seedShop", "shop", "seed", true, false, "shop.json"));
        cfg.setDataSourceHooks(hooks);
        c.setGatfTestDataConfig(cfg);
        AcceptanceTestContext validateOnly = new AcceptanceTestContext(c, getClass().getClassLoader());
        validateOnly.validateAndInit(true, false);   // -validate-sel, the generate gate, the debuggee
        assertThat(count("select count(*) from orders")).isZero();
    }
}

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
package com.gatf.executor.dataprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.db.DbQuery;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;

/** Δ184: data sources and hooks wired through AcceptanceTestContext: config path, hook failures, shutdown. */
class DataSourceLifecycleTest {

    /** A custom data source: used to be rejected by the getInterfaces() check (TestDataSource is a class). */
    public static class CustomSource extends TestDataSource {
        static int destroyed;
        @Override public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context) { return new ArrayList<>(); }
        @Override public boolean execute(String queryStr) { return true; }
        @Override public void destroy() { destroyed++; }
    }

    private static GatfTestDataSource src(String name, String cls, String... args) {
        GatfTestDataSource s = new GatfTestDataSource();
        s.setDataSourceName(name);
        s.setDataSourceClass(cls);
        s.setArgs(args);
        return s;
    }

    private static GatfTestDataSourceHook hook(String name, String ds, boolean onStart, String... q) {
        GatfTestDataSourceHook h = new GatfTestDataSourceHook();
        h.setHookName(name);
        h.setDataSourceName(ds);
        h.setQueryStrs(q);
        h.setExecuteOnStart(onStart);
        return h;
    }

    @Test
    void configPathHooksAndShutdown() {
        AcceptanceTestContext ctx = new AcceptanceTestContext(new GatfExecutorConfig(), getClass().getClassLoader());
        GatfTestDataConfig cfg = new GatfTestDataConfig();
        Map<String, String> globals = new HashMap<>();
        globals.put("minId", "2");
        cfg.setGlobalVariables(globals);
        GatfTestDataSource sql = src("h2", SQLDatabaseTestDataSource.class.getName(), "jdbc:h2:mem:lifecycle;DB_CLOSE_DELAY=-1", "org.h2.Driver", "sa", "");
        sql.setNewResourceCheckoutTimeMs(50);
        sql.setQueryTimeoutSec(7);
        List<GatfTestDataSource> list = new ArrayList<>();
        list.add(sql);
        list.add(src("spare", SQLDatabaseTestDataSource.class.getName(), "jdbc:h2:mem:lifecycle2;DB_CLOSE_DELAY=-1", "org.h2.Driver", "sa", ""));
        list.add(src("custom", CustomSource.class.getName(), "x"));
        cfg.setDataSourceList(list);
        List<GatfTestDataSourceHook> hooks = new ArrayList<>();
        hooks.add(hook("seed", "h2", true, "create table t(id int)", "insert into t values (1),(2),(3)", "delete from t where id = 99"));
        hooks.add(hook("broken", "h2", true, "insert into missing values (1)"));
        hooks.add(hook("pre", "h2", false, "insert into nowhere values (1)"));
        hooks.add(hook("noop", "h2", false, "delete from t where id = 99"));
        hooks.add(hook("bound", "h2", false, "delete from t where id < :minId"));
        cfg.setDataSourceHooks(hooks);
        GatfTestDataProvider prov = new GatfTestDataProvider();
        prov.setProviderName("ids");
        prov.setDataSourceName("h2");
        prov.setQueryStr("select id from t where id >= :minId order by id");
        prov.setProviderProperties("id");
        prov.setEnabled(true);
        List<GatfTestDataProvider> provs = new ArrayList<>();
        provs.add(prov);
        cfg.setProviderTestDataList(provs);

        // startup hooks: "seed" works (a zero-row delete is no longer a failure), "broken" is logged, not fatal
        ctx.handleTestDataSourcesAndHooks(cfg);
        assertThat(ctx.getDSN("custom")).isInstanceOf(CustomSource.class);
        SQLDatabaseTestDataSource h2 = ctx.getSQLDSN("h2");
        assertThat(h2.getNewResourceCheckoutTimeMs()).isEqualTo(50);
        assertThat(h2.getQueryTimeoutSec()).isEqualTo(7);
        // the config provider bound :minId from the global variables
        assertThat(ctx.getProviderTestDataMap("ids")).containsExactly(Map.of("id", "2"), Map.of("id", "3"));

        // a failing hook used by a case fails loudly
        assertThatThrownBy(() -> ctx.executeDataSourceHook("pre")).isInstanceOf(AssertionError.class).hasMessageContaining("NOWHERE");
        // a zero-row delete used to count as a failed hook
        ctx.executeDataSourceHook("noop");

        // hooks bind :name from workflow variables (minId = 2 deletes id 1)
        ctx.executeDataSourceHook("bound");
        assertThat(h2.provide("select id from t order by id", "id", null)).containsExactly(Map.of("id", "2"), Map.of("id", "3"));

        // live (per test case) binds see the case's own variables
        com.gatf.executor.core.TestCase tc = new com.gatf.executor.core.TestCase();
        Map<String, String> carried = new HashMap<>();
        carried.put("minId", "3");
        tc.setCarriedOverVariables(carried);
        GatfTestDataProvider live = new GatfTestDataProvider();
        live.setQueryStr("select id from t where id >= :minId");
        live.setProviderProperties("id");
        assertThat(h2.provide(live, ctx, SQLDatabaseTestDataSource.workflowBinds(ctx, tc))).containsExactly(Map.of("id", "3"));
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);   // as during a run
        assertThat(h2.provide(live, ctx, SQLDatabaseTestDataSource.workflowBinds(ctx, tc))).containsExactly(Map.of("id", "3"));

        // shutdown closes every data source once, including the ones without hooks
        CustomSource.destroyed = 0;
        SQLDatabaseTestDataSource spare = ctx.getSQLDSN("spare");
        ctx.shutdown();
        assertThat(CustomSource.destroyed).isEqualTo(1);
        assertThat(h2.getDbProvider()).isNull();
        assertThat(spare.getDbProvider()).isNull();
        assertThatThrownBy(() -> spare.provide("select 1", "a", null)).isInstanceOf(AssertionError.class).hasMessageContaining("not initialised");
        assertThat(DbQuery.of("x").build().text()).isEqualTo("x");
    }
}

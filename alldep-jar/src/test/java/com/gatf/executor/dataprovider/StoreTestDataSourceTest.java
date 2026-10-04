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

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.gatf.db.DbException;
import com.gatf.db.ElasticDbProvider;
import com.gatf.db.FakeHttpStore;

/** Δ200 R2: the generic store data source (provider loop form + hooks) against a fake Elasticsearch. */
public class StoreTestDataSourceTest {

    static StoreTestDataSource ds(FakeHttpStore store, String... options) {
        String[] args = new String[4 + options.length];
        args[0] = "elasticsearch";
        args[1] = store.url();
        args[2] = "elastic";
        args[3] = "Ds-Secret-6610";
        System.arraycopy(options, 0, args, 4, options.length);
        StoreTestDataSource ds = new StoreTestDataSource();
        ds.setDataSourceName("search");
        ds.setArgs(args);
        ds.init();
        return ds;
    }

    static GatfTestDataProvider provider(String query, String target, String vars, String props) {
        GatfTestDataProvider p = new GatfTestDataProvider();
        p.setProviderName("hits");
        p.setDataSourceName("search");
        p.setQueryStr(query);
        if (target != null) p.setArgs(new String[] {target});
        p.setProviderProperties(vars);
        p.setSourceProperties(props);
        return p;
    }

    @Test
    void providerRowsMapByNameOrPathAndBindWorkflowValues() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200,
                "{\"hits\":{\"hits\":[{\"_id\":\"1\",\"_source\":{\"status\":\"NEW\",\"address\":{\"city\":\"Pune\"}}}]}}"))) {
            StoreTestDataSource ds = ds(store);
            assertThat(ds.getDbProvider()).isInstanceOf(ElasticDbProvider.class);
            List<Map<String, String>> rows = ds.provide(provider("{\"query\":{\"term\":{\"customer\":\":c\"}}}", "orders", "_id,status", null),
                    null, n -> n.equals("c") ? Optional.of("acme") : Optional.empty());
            assertThat(rows).containsExactly(Map.of("_id", "1", "status", "NEW"));
            assertThat(store.last().body).contains("\"customer\":\"acme\"");
            rows = ds.provide(provider("{\"query\":{\"match_all\":{}}}", "orders", "city", "address.city"), null);
            assertThat(rows).containsExactly(Map.of("city", "Pune"));
            assertThatThrownBy(() -> ds.provide(provider("{}", "orders", "", null), null)).hasMessageContaining("variable name");
            assertThatThrownBy(() -> ds.provide(provider("{}", "orders", "a,b", "x"), null)).hasMessageContaining("sizes don't match");
            ds.destroy();
            assertThat(ds.getDbProvider()).isNull();
            assertThatThrownBy(() -> ds.provide(provider("{}", "orders", "a", null), null)).hasMessageContaining("not initialised");
        }
    }

    @Test
    void hooksNeedAllowWritesAndFailLoudly() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(201, "{\"result\":\"created\"}"))) {
            StoreTestDataSource ro = ds(store);
            assertThatThrownBy(() -> ro.execute("PUT /orders/_doc/1 {}")).isInstanceOf(DbException.class).hasMessageContaining("allowWrites");
            ro.destroy();
            StoreTestDataSource rw = ds(store, "allowWrites=true");
            assertThat(rw.execute("PUT /orders/_doc/1 {\"status\":\"NEW\"}")).isTrue();
            assertThat(store.last().method).isEqualTo("PUT");
            rw.destroy();
        }
    }

    @Test
    void unknownKindAndBadArgsFailAtInit() {
        StoreTestDataSource ds = new StoreTestDataSource();
        ds.setDataSourceName("x");
        ds.setArgs(new String[] {"couchbase", "http://localhost:8091"});
        assertThatThrownBy(ds::init).isInstanceOf(DbException.class).hasMessageContaining("No database provider for kind 'couchbase'");
        ds.setArgs(new String[] {"neo4j", "http://localhost:7474", "", "", "database=../x"});
        assertThatThrownBy(ds::init).hasMessageContaining("invalid database name");
        assertThat(ds.getDbProvider()).isNull();
    }
}

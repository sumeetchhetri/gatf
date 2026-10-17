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

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.executor.dataprovider.CassandraTestDataSource;
import com.gatf.executor.dataprovider.GatfTestDataSource;
import com.gatf.executor.dataprovider.RedisTestDataSource;
import com.gatf.executor.dataprovider.StoreTestDataSource;
import com.gatf.executor.dataprovider.ValkeyTestDataSource;

/** Δ213: the data-source list names the store kinds (Valkey among them); the query console still runs jdbc and mongo only. */
class DataSourceConsoleStoresTest {

    private static GatfTestDataSource ds(String name, Class<?> c, String... args) {
        GatfTestDataSource s = new GatfTestDataSource();
        s.setDataSourceName(name);
        s.setDataSourceClass(c.getName());
        s.setArgs(args);
        return s;
    }

    @Test
    void storeKindsAreListedButNotQueried() {
        GatfTestDataSource v = ds("cache", ValkeyTestDataSource.class, "nodes=localhost:6379", "password=Valkey-Pw-77", "allowWrites=true");
        assertThat(DataSourceConsole.kind(v)).isEqualTo("valkey");
        assertThat(DataSourceConsole.kind(ds("r", RedisTestDataSource.class, "nodes=h"))).isEqualTo("redis");
        assertThat(DataSourceConsole.kind(ds("c", CassandraTestDataSource.class, "contactPoints=h"))).isEqualTo("cassandra");
        assertThat(DataSourceConsole.kind(ds("s", StoreTestDataSource.class, " OpenSearch ", "http://h:9200"))).isEqualTo("opensearch");
        assertThat(DataSourceConsole.kind(ds("s", StoreTestDataSource.class, "kv-test", "http://h"))).isEqualTo("custom");
        assertThat(DataSourceConsole.kind(ds("s", StoreTestDataSource.class))).isEqualTo("custom");
        Map<String, Object> d = DataSourceConsole.describe(v);
        assertThat(d).containsEntry("kind", "valkey").containsEntry("url", null);
        assertThat(String.valueOf(d)).doesNotContain("Valkey-Pw-77");
        Map<String, Object> q = DataSourceConsole.query(v, x -> { throw new AssertionError("must not open"); }, "GET a", null, null, null);
        assertThat(q).containsEntry("refused", true);
        assertThat(String.valueOf(q.get("error"))).contains("jdbc or mongo").contains("valkey data sources are checked with db steps");
    }

    @Test
    void valkeyDataSourceUsesTheValkeyKindWithRedisArgs() {
        ValkeyTestDataSource v = new ValkeyTestDataSource();
        v.setDataSourceName("cache");
        Map<String, String> a = v.parseArgs(new String[] {"nodes=valkey://h:6380", "mode=standalone", "allowWrites=true"});
        assertThat(a).containsEntry("nodes", "valkey://h:6380");
        assertThat(v.config(a).option("allowWrites", null)).isEqualTo("true");
    }
}

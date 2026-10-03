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

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ184: kind lookup and ServiceLoader discovery, the seam Tier 5 stores (Δ199) plug into. */
class DbProvidersTest {

    /** A toy key-value store as a Tier 5 provider would look: no JDBC, no Mongo. */
    public static class KvProvider implements DbProvider {
        final Map<String, String> data = new LinkedHashMap<>();
        boolean closed;

        @Override public String kind() { return "kv-test"; }
        @Override public void open(DbConfig config) { data.put("greeting", config.option("seed", "none")); }
        @Override public DbResult query(DbQuery q) {
            String key = String.valueOf(q.named().apply("key").orElse(q.text()));
            List<Map<String, Object>> rows = new ArrayList<>();
            if (data.containsKey(key)) rows.add(Map.of("value", data.get(key)));
            return new DbResult(List.of("value"), rows, 0);
        }
        @Override public long execute(DbQuery q) {
            if (q.readOnly()) throw new DbException("read-only");
            data.put(q.target(), q.text());
            return 1;
        }
        @Override public String describe() { return "kv-test"; }
        @Override public void close() { closed = true; }
    }

    @Test
    void builtInKinds() {
        assertThat(DbProviders.create("jdbc")).isInstanceOf(JdbcDbProvider.class);
        assertThat(DbProviders.create(" Mongo ")).isInstanceOf(MongoDbProvider.class);
        assertThat(DbProviders.kinds(getClass().getClassLoader())).contains("jdbc", "mongo");
        assertThatThrownBy(() -> DbProviders.create("no-such-store")).isInstanceOf(DbException.class).hasMessageContaining("known: ");
    }

    @Test
    void serviceLoaderDiscoversANewStore(@TempDir Path dir) throws Exception {
        Path svc = dir.resolve("META-INF/services/com.gatf.db.DbProvider");
        Files.createDirectories(svc.getParent());
        Files.write(svc, (KvProvider.class.getName() + "\n").getBytes(StandardCharsets.UTF_8));
        try (URLClassLoader cl = new URLClassLoader(new URL[] {dir.toUri().toURL()}, getClass().getClassLoader())) {
            assertThat(DbProviders.kinds(cl)).contains("kv-test");
            DbProvider p = DbProviders.create("kv-test", cl);
            p.open(DbConfig.builder("kv").url("kv://local").option("seed", "hi").build());
            assertThat(p.query(DbQuery.of("greeting").build()).rows()).containsExactly(Map.of("value", "hi"));
            assertThat(p.query(DbQuery.of("x").named(Map.of("key", "greeting")).build()).toVarsByPosition(List.of("g")))
                    .containsExactly(Map.of("g", "hi"));
            assertThatThrownBy(() -> p.execute(DbQuery.of("v").target("k").readOnly(true).build())).isInstanceOf(DbException.class);
            p.close();
        }
    }
}

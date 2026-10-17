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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * Δ184: provider lookup by kind. {@code jdbc} and {@code mongo} are built in; a Tier 5 store adds a class that
 * implements {@link DbProvider} with a public no-arg constructor and lists it in
 * {@code META-INF/services/com.gatf.db.DbProvider} (on the GATF or the project class path). A built-in kind can't
 * be replaced that way, so a stray jar can't hijack JDBC.
 */
public final class DbProviders {

    private static final Map<String, Supplier<DbProvider>> BUILT_IN = new TreeMap<>();

    static {
        BUILT_IN.put("jdbc", JdbcDbProvider::new);
        BUILT_IN.put("mongo", MongoDbProvider::new);
        BUILT_IN.put("cassandra", CassandraDbProvider::new);   // Δ199: driver from the project class path
        BUILT_IN.put("redis", RedisDbProvider::new);           // Δ199: Jedis from the project class path
        BUILT_IN.put("elasticsearch", ElasticDbProvider::new);   // Δ200
        BUILT_IN.put("opensearch", () -> new ElasticDbProvider(true));   // Δ200
        BUILT_IN.put("clickhouse", ClickHouseDbProvider::new);   // Δ200
        BUILT_IN.put("dynamodb", DynamoDbProvider::new);   // Δ200
        BUILT_IN.put("neo4j", Neo4jDbProvider::new);   // Δ200
        BUILT_IN.put("valkey", () -> new RedisDbProvider("valkey"));   // Δ213: the Redis provider; Jedis from the project class path
    }

    private DbProviders() {
    }

    /** A new, unopened provider for {@code kind}, searching built-ins, then {@code ServiceLoader} on {@code cl}. */
    public static DbProvider create(String kind, ClassLoader cl) {
        String k = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT);
        Supplier<DbProvider> s = BUILT_IN.get(k);
        if (s != null) return s.get();
        for (DbProvider p : loader(cl)) {
            if (k.equals(p.kind())) return p;
        }
        throw new DbException("No database provider for kind '" + kind + "'; known: " + kinds(cl));
    }

    public static DbProvider create(String kind) {
        return create(kind, Thread.currentThread().getContextClassLoader());
    }

    /** Built-in and discovered kinds, sorted. */
    public static List<String> kinds(ClassLoader cl) {
        List<String> out = new ArrayList<>(BUILT_IN.keySet());
        for (DbProvider p : loader(cl)) {
            if (!out.contains(p.kind())) out.add(p.kind());
        }
        Collections.sort(out);
        return out;
    }

    private static ServiceLoader<DbProvider> loader(ClassLoader cl) {
        return cl == null ? ServiceLoader.load(DbProvider.class) : ServiceLoader.load(DbProvider.class, cl);
    }
}

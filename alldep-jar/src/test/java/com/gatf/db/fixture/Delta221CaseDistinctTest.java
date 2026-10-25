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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.db.DbException;
import com.gatf.db.DbProvider;

/**
 * Δ221: `Users,users` in one step is two tables on a store whose names are case-sensitive (MongoDB, Redis/Valkey,
 * search, DynamoDB, Neo4j, ClickHouse) and the same table, refused with the old message, on SQL and Cassandra.
 */
class Delta221CaseDistinctTest {

    /** An in-memory store: tables by their exact name; {@code ignoreCase} plays the dialect's namesIgnoreCase. */
    static final class MemDialect implements StoreDialect {
        final boolean ignoreCase;
        final Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();

        MemDialect(boolean ignoreCase) {
            this.ignoreCase = ignoreCase;
        }

        private List<Map<String, Object>> t(String table) {
            return tables.computeIfAbsent(table, k -> new ArrayList<>());
        }

        @Override public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map<String, Object> r : t(table)) rows.add(new LinkedHashMap<>(r));
            return new TableSnapshot(table, List.of("id", "v"), List.of("id"), rows);
        }
        @Override public void insert(DbProvider p, String table, Map<String, Object> row) { t(table).add(new LinkedHashMap<>(row)); }
        @Override public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
            t(table).removeIf(r -> r.get("id").equals(row.get("id")));
        }
        @Override public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
            for (Map<String, Object> r : t(table)) if (r.get("id").equals(row.get("id"))) for (String c : columns) r.put(c, row.get(c));
        }
        @Override public void deleteAll(DbProvider p, String table) { t(table).clear(); }
        @Override public void statement(DbProvider p, String sql) { throw new UnsupportedOperationException(sql); }
        @Override public boolean namesIgnoreCase() { return ignoreCase; }
    }

    static DbFixtures fixtures(MemDialect d) {
        return new DbFixtures(null, d, "store", true, null, false);
    }

    static Map<String, Object> row(int id, String v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("v", v);
        return m;
    }

    @Test
    void parseAcceptsACaseVariantAndRefusesTheSameSpelling() {
        assertThat(TableSpec.parseList("Users,users")).extracting(t -> t.table).containsExactly("Users", "users");
        assertThat(DbStepSpec.parse("snapshot m tables Users,users as s").tables).hasSize(2);
        assertThat(DiffExpect.parse("inserted Users 1, inserted users 0").items()).hasSize(2);
        assertThatThrownBy(() -> TableSpec.parseList("users, users")).isInstanceOf(IllegalArgumentException.class).hasMessage("table users is listed twice");
        assertThatThrownBy(() -> DbStepSpec.parse("diff s expect inserted users 1, inserted users 2")).hasMessage("db diff: inserted users is given twice");
    }

    @Test
    void caseSensitiveStoreTracksBothTables() {
        MemDialect d = new MemDialect(false);
        d.insert(null, "Users", row(1, "a"));
        d.insert(null, "users", row(1, "b"));
        DbFixtures f = fixtures(d);
        Map<String, TableSnapshot> before = f.snapshot(TableSpec.parseList("Users,users"));
        assertThat(before.keySet()).containsExactly("Users", "users");
        d.insert(null, "users", row(2, "c"));
        List<DbDiff.TableDiff> diffs = f.diff(before);
        DiffExpect e = DiffExpect.parse("inserted users 1, inserted Users 0");
        e.checkDistinct(f.namesIgnoreCase());
        assertThat(e.check(diffs, f.namesIgnoreCase())).isEmpty();
        // the change is on `users` only: expecting it on `Users` fails, case-sensitively
        assertThat(DiffExpect.parse("inserted Users 1").check(diffs, false)).anySatisfy(m -> assertThat(m).contains("expected inserted Users == 1, got 0"));
        // seed + restore with both spellings
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("t.json", "{\"Users\": [{\"id\": 5, \"v\": \"x\"}], \"users\": [{\"id\": 6, \"v\": \"y\"}]}", null),
                TableSpec.parseList("Users(id),users(id)"));
        d.deleteAll(null, "Users");
        f.restore(st, TableSpec.parseList("Users,users"));
        assertThat(d.tables.get("Users")).extracting(r -> r.get("id")).contains(5);
    }

    @Test
    void sqlAndCassandraStillRefuseACaseVariant() {
        DbFixtures f = fixtures(new MemDialect(true));
        assertThatThrownBy(() -> f.snapshot(TableSpec.parseList("Users,users"))).isInstanceOf(DbException.class).hasMessage("table users is listed twice");
        assertThatThrownBy(() -> f.restore(new DbFixtures.State(), TableSpec.parseList("orders,ORDERS"))).isInstanceOf(DbException.class).hasMessage("table ORDERS is listed twice");
        assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("t.json", "{\"a\": [{\"id\": 1, \"v\": \"x\"}]}", null), TableSpec.parseList("a,A")))
                .isInstanceOf(DbException.class).hasMessage("table A is listed twice");
        assertThatThrownBy(() -> DiffExpect.parse("deleted Users 1, deleted users 1").checkDistinct(f.namesIgnoreCase())).hasMessage("db diff: deleted users is given twice");
        // a case variant still names one table in a SQL diff
        assertThat(DiffExpect.sameTable("users", "PUBLIC.USERS", true)).isTrue();
        assertThat(DiffExpect.sameTable("users", "shop.Users", false)).isFalse();
        assertThat(DiffExpect.sameTable("users", "shop.users", false)).isTrue();
    }

    @Test
    void theRealDialectsSayWhichStoresAreCaseSensitive() {
        assertThat(new MongoDialect().namesIgnoreCase()).isFalse();
        assertThat(new RedisDialect().namesIgnoreCase()).isFalse();
        assertThat(new Neo4jDialect().namesIgnoreCase()).isFalse();
        assertThat(new DynamoDialect().namesIgnoreCase()).isFalse();
        assertThat(new ElasticDialect().namesIgnoreCase()).isFalse();
        assertThat(new JdbcDialect().namesIgnoreCase()).isTrue();
        assertThat(new CassandraDialect().namesIgnoreCase()).isTrue();
    }
}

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
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.MongoDbProvider;
import com.gatf.db.MongoDbProviderTest.FakeMongo;

/** Δ201: fixtures, diff and restore on MongoDB through the real provider over a Proxy client (R2). */
class MongoFixturesTest {

    @AfterEach
    void clear() {
        com.gatf.db.DbTestSupport.clearMask();
    }

    private static MongoDbProvider open(FakeMongo fake) {
        MongoDbProvider p = new MongoDbProvider(fake::client);
        p.open(DbConfig.builder("m").url("mongodb://h:1/").option("database", "shop").build());
        return p;
    }

    @Test
    void seedDiffRestoreTeardown() {
        FakeMongo fake = new FakeMongo();
        fake.docs.add(new Document("_id", 100).append("s", "OLD"));
        MongoDbProvider p = open(fake);
        DbFixtures f = new DbFixtures(p, "m", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("orders.json", "[{\"_id\": 1, \"s\": \"NEW\", \"tags\": [\"x\"]}, {\"_id\": 2, \"s\": \"$where\"}]", null), List.of());
        assertThat(fake.docs).hasSize(3);
        assertThat(fake.docs.get(2).get("s")).isEqualTo("$where");   // a value stays a value
        assertThat(fake.docs.get(1).get("tags")).isEqualTo(List.of("x"));

        Map<String, TableSnapshot> before = f.snapshot(TableSpec.parseList("orders"));
        fake.docs.add(new Document("_id", 3).append("s", "NEW"));
        fake.docs.get(1).put("s", "PAID");
        assertThat(DiffExpect.parse("inserted orders 1, updated orders 1").check(f.diff(before))).isEmpty();

        f.restore(st, List.of());
        assertThat(DiffExpect.parse("none").check(f.diff(before))).isEmpty();
        f.teardown(st);
        assertThat(fake.docs).extracting(d -> d.get("_id")).containsExactly(100);
    }

    @Test
    void writesAreBoundAndSqlIsRefused() {
        List<String> texts = new ArrayList<>();
        DbProvider spy = new DbProvider() {
            @Override public String kind() { return "mongo"; }
            @Override public void open(DbConfig config) { }
            @Override public DbResult query(DbQuery query) { return new DbResult(List.of(), List.of(), 0); }
            @Override public long execute(DbQuery q) { texts.add(q.text()); return 1; }
            @Override public String describe() { return "spy"; }
            @Override public void close() { }
        };
        DbFixtures f = new DbFixtures(spy, "m", true, null, false);
        f.seed(new DbFixtures.State(), FixtureLoader.parse("c.json", "{\"orders\": [{\"_id\": 1, \"note\": \"}) ; db.x.remove({\"}]}", null), List.of());
        assertThat(texts).containsExactly("db.orders.insert({\"_id\":\":v0\",\"note\":\":v1\"})");
        assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("s.sql", "insert into t values (1)", null), List.of()))
                .isInstanceOf(DbException.class).hasMessageContaining("need a jdbc data source");
        assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("x.json", "{\"a.b\": [{\"k\": 1}]}", null), List.of()))
                .hasMessageContaining("not a plain name");
    }

    @Test
    void otherStoresAndCustomSourcesGetAClearError() {
        DbProvider other = new DbProvider() {
            @Override public String kind() { return "kv-test"; }   // Δ213: redis has a dialect now
            @Override public void open(DbConfig config) { }
            @Override public DbResult query(DbQuery query) { return null; }
            @Override public long execute(DbQuery q) { return 0; }
            @Override public String describe() { return "kv-test"; }
            @Override public void close() { }
        };
        assertThatThrownBy(() -> new DbFixtures(other, "r", true, null, false)).hasMessageContaining("'kv-test' provider has no write dialect");
        assertThatThrownBy(() -> new DbFixtures(null, "c", true, null, false)).hasMessageContaining("custom data source");
    }
}

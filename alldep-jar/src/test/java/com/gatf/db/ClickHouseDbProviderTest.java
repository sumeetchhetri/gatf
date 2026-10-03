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

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/** Δ200 R1 binder + R2 provider against a fake ClickHouse HTTP endpoint. */
public class ClickHouseDbProviderTest {

    static final String DATA = "{\"meta\":[{\"name\":\"id\",\"type\":\"UInt64\"},{\"name\":\"status\",\"type\":\"String\"}],"
            + "\"data\":[{\"id\":1,\"status\":\"NEW\"},{\"id\":2,\"status\":\"PAID\"}],\"rows\":2}";

    static Map<String, String> query(String pathAndQuery) {
        Map<String, String> m = new LinkedHashMap<>();
        String q = pathAndQuery.substring(pathAndQuery.indexOf('?') + 1);
        for (String p : q.split("&")) {
            int eq = p.indexOf('=');
            m.put(URLDecoder.decode(p.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(p.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    static ClickHouseDbProvider open(FakeHttpStore store, String... options) {
        DbConfig.Builder b = DbConfig.builder("ch").url(store.url()).user("default").password("ch-Secret-913").option("database", "shop");
        for (String o : options) {
            int eq = o.indexOf('=');
            b.option(o.substring(0, eq), o.substring(eq + 1));
        }
        ClickHouseDbProvider p = new ClickHouseDbProvider();
        p.open(b.build());
        return p;
    }

    @Test
    void binderRewritesMarkersOutsideLiteralsAndKeepsNativePlaceholders() {
        Map<String, Object> vars = Map.of("c", "acme", "n", 5, "since", "2026-01-01");
        ClickHouseDbProvider.Bound b = ClickHouseDbProvider.bind(
                "select '?', ':c', x::String, a := 1, 10:30 from t -- :c ?\n where c = :c and n > ? and d >= {since:Date} and ok = ?",
                Arrays.asList(3L, true), n -> Optional.ofNullable(vars.get(n)), true);
        assertThat(b.sql).isEqualTo("select '?', ':c', x::String, a := 1, 10:30 from t -- :c ?\n where c = {gatf_p1:String} "
                + "and n > {gatf_p2:Int64} and d >= {since:Date} and ok = {gatf_p3:Bool}");
        assertThat(b.params).containsEntry("param_gatf_p1", "acme").containsEntry("param_gatf_p2", "3")
                .containsEntry("param_since", "2026-01-01").containsEntry("param_gatf_p3", "true");
        assertThatThrownBy(() -> ClickHouseDbProvider.bind("select {nope:String}", null, n -> Optional.empty(), true))
                .isInstanceOf(DbException.class).hasMessageContaining("{nope:String}");
        assertThatThrownBy(() -> ClickHouseDbProvider.bind("select ?, ?", List.of(1), null, true)).hasMessageContaining("more ? markers");
        assertThatThrownBy(() -> ClickHouseDbProvider.bind("select ?", List.of(1, 2), null, true)).hasMessageContaining("2 values");
        // lenient: an unknown :name stays text
        assertThat(ClickHouseDbProvider.bind("select :x", null, n -> Optional.empty(), false).sql).isEqualTo("select :x");
    }

    @Test
    void parameterValuesAreEscapedAndTyped() {
        assertThat(ClickHouseDbProvider.text("a\tb\nc\\d")).isEqualTo("a\\tb\\nc\\\\d");
        assertThat(ClickHouseDbProvider.text(null)).isEqualTo("\\N");
        assertThat(ClickHouseDbProvider.text(new java.math.BigDecimal("1E+3"))).isEqualTo("1000");
        assertThat(ClickHouseDbProvider.type(null)).isEqualTo("Nullable(String)");
        assertThat(ClickHouseDbProvider.type(1.5)).isEqualTo("Float64");
        assertThat(ClickHouseDbProvider.type("x")).isEqualTo("String");
    }

    @Test
    void readRunsReadonlyWithParamsAndJsonFormatAndAPassingAndFailingAssertion() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, DATA));
             ClickHouseDbProvider p = open(store, "setting.max_execution_time=10")) {
            String evil = "x' OR 1=1 --";
            DbResult r = p.query(DbQuery.of("SELECT id, status FROM orders WHERE customer = :c ORDER BY id;").named(Map.of("c", evil)).build());
            FakeHttpStore.Seen s = store.last();
            Map<String, String> qp = query(s.pathAndQuery);
            assertThat(qp).containsEntry("database", "shop").containsEntry("readonly", "2")
                    .containsEntry("max_execution_time", "10").containsEntry("output_format_json_quote_64bit_integers", "0")
                    .containsEntry("param_gatf_p1", evil);
            assertThat(s.body).isEqualTo("SELECT id, status FROM orders WHERE customer = {gatf_p1:String} ORDER BY id\nFORMAT JSON");
            assertThat(s.body).doesNotContain("OR 1=1");
            assertThat(s.headers).containsEntry("x-clickhouse-user", "default").containsEntry("x-clickhouse-key", "ch-Secret-913");
            assertThat(s.pathAndQuery).doesNotContain("ch-Secret-913");
            assertThat(r.columns()).containsExactly("id", "status");
            assertThat(r.rows().get(0)).containsEntry("id", 1).containsEntry("status", "NEW");
            assertThat(r.size() == 2).isTrue();                       // passes
            assertThat("PAID".equals(r.rows().get(0).get("status"))).isFalse();   // fails
        }
    }

    @Test
    void userFormatsComeBackAsLinesAndReadonlySettingCanBeOff() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, "1\tNEW\n2\tPAID\n"));
             ClickHouseDbProvider p = open(store, "readonlySetting=false")) {
            DbResult r = p.query(DbQuery.of("select id, status from orders format TSV").maxRows(1).build());
            assertThat(r.rows()).containsExactly(Map.of("line", "1\tNEW"));
            assertThat(query(store.last().pathAndQuery)).doesNotContainKey("readonly");
        }
    }

    @Test
    void writesAreRefusedInQueryAndNeedAllowWrites() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, "")
                .header("X-ClickHouse-Summary", "{\"read_rows\":\"0\",\"written_rows\":\"2\"}"))) {
            try (ClickHouseDbProvider p = open(store)) {
                assertThatThrownBy(() -> p.query(DbQuery.of("insert into orders values (1)").build())).hasMessageContaining("single read statement");
                assertThatThrownBy(() -> p.query(DbQuery.of("select 1; drop table orders").build())).hasMessageContaining("single read statement");
                assertThatThrownBy(() -> p.execute(DbQuery.of("insert into orders values (1)").build())).hasMessageContaining("allowWrites=true");
                assertThat(store.seen).isEmpty();
            }
            try (ClickHouseDbProvider p = open(store, "allowWrites=true")) {
                assertThat(p.execute(DbQuery.of("insert into orders (id, status) values (?, :s)").bind(7).named(Map.of("s", "NEW")).build())).isEqualTo(2);
                assertThat(store.last().body).isEqualTo("insert into orders (id, status) values ({gatf_p1:Int64}, {gatf_p2:String})");
                assertThat(query(store.last().pathAndQuery)).doesNotContainKey("readonly").containsEntry("param_gatf_p1", "7");
                assertThatThrownBy(() -> p.execute(DbQuery.of("insert into a values (1); insert into a values (2)").build())).hasMessageContaining("One statement");
            }
        }
    }

    @Test
    void serverErrorsAndBadSettingsFail() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(404,
                "Code: 60. DB::Exception: Table shop.nope does not exist. (UNKNOWN_TABLE)"));
             ClickHouseDbProvider p = open(store)) {
            assertThatThrownBy(() -> p.query(DbQuery.of("select * from nope").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining("HTTP 404").hasMessageContaining("UNKNOWN_TABLE");
        }
        for (String bad : new String[] {"setting.readonly=0", "setting.param_x=1", "setting.a b=1", "setting.database=x"}) {
            assertThatThrownBy(() -> new ClickHouseDbProvider().open(DbConfig.builder("ch").url("http://127.0.0.1:1")
                    .option(bad.substring(0, bad.indexOf('=')), "1").build())).hasMessageContaining("setting not allowed");
        }
    }

    @Test
    void readonlyProfileSendsNoSettingsAndWideIntsBecomeNumbers() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200,
                "{\"meta\":[{\"name\":\"n\",\"type\":\"UInt64\"},{\"name\":\"m\",\"type\":\"Nullable(Int128)\"},{\"name\":\"s\",\"type\":\"String\"}],"
                + "\"data\":[{\"n\":\"18446744073709551615\",\"m\":\"-3\",\"s\":\"7\"}]}"));
             ClickHouseDbProvider p = open(store, "readonlySetting=false")) {
            DbResult r = p.query(DbQuery.of("select n, m, s from t").build());
            Map<String, String> qp = query(store.last().pathAndQuery);
            assertThat(qp).containsOnlyKeys("database");
            assertThat(r.rows().get(0)).containsEntry("n", new java.math.BigInteger("18446744073709551615"))
                    .containsEntry("m", -3L).containsEntry("s", "7");
        }
    }

    @Test
    void explicitJsonFormatCommentsAndBackslashLiterals() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, DATA));
             ClickHouseDbProvider p = open(store)) {
            assertThat(p.query(DbQuery.of("SELECT id, status FROM orders FORMAT JSON").build()).columns()).containsExactly("id", "status");
            assertThat(store.last().body).isEqualTo("SELECT id, status FROM orders FORMAT JSON");
            p.query(DbQuery.of("SELECT id, status FROM orders -- FORMAT CSV").build());
            assertThat(store.last().body).endsWith("\nFORMAT JSON");
            p.query(DbQuery.of("SELECT 'a\\'' AS s, :v AS v").named(Map.of("v", "x")).build());
            assertThat(store.last().body).startsWith("SELECT 'a\\'' AS s, {gatf_p1:String} AS v");
            assertThatThrownBy(() -> p.query(DbQuery.of("SELECT 'x\\'' INTO OUTFILE 'y' --'").build())).hasMessageContaining("single read statement");
        }
        assertThat(ClickHouseDbProvider.codeOnly("select 'a\\'b' /* x */, \"c\"")).isEqualTo("select ''  , q");
    }
}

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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.db.DbException;
import com.gatf.db.DbMask;

/** Δ201: the row-level diff engine, the expectation grammar and its strict check (R1, no database). */
class DbDiffTest {

    @AfterEach
    void clear() {
        com.gatf.db.DbTestSupport.clearMask();
    }

    static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    static TableSnapshot snap(String table, List<String> key, List<Map<String, Object>> rows) {
        List<String> cols = new ArrayList<>();
        for (Map<String, Object> r : rows) for (String c : r.keySet()) if (!cols.contains(c)) cols.add(c);
        return new TableSnapshot(table, cols, key, rows);
    }

    @Test
    void insertedUpdatedDeletedByKey() {
        TableSnapshot before = snap("orders", List.of("ID"), List.of(row("ID", 1, "S", "NEW"), row("ID", 2, "S", "NEW"), row("ID", 3, "S", "X")));
        TableSnapshot after = snap("ORDERS", List.of("ID"), List.of(row("ID", 1L, "S", "NEW"), row("ID", 2, "S", "PAID"), row("ID", 4, "S", "NEW")));
        DbDiff.TableDiff d = DbDiff.table(before, after);
        assertThat(d.inserted).containsExactly(row("ID", 4, "S", "NEW"));
        assertThat(d.deleted).containsExactly(row("ID", 3, "S", "X"));
        assertThat(d.updated).hasSize(1);
        assertThat(d.updated.get(0).columns).containsExactly("S");
        assertThat(d.updated.get(0).before.get("S")).isEqualTo("NEW");
        assertThat(d.toString()).isEqualTo("orders: inserted 1, updated 1, deleted 1");
    }

    @Test
    void numbersCompareByValueAndNullIsNotAbsent() {
        TableSnapshot a = snap("t", List.of("k"), List.of(row("k", 1, "v", new BigDecimal("1.50"), "n", null)));
        TableSnapshot b = snap("t", List.of("k"), List.of(row("k", 1L, "v", 1.5d, "n", null)));
        assertThat(DbDiff.table(a, b).isEmpty()).isTrue();
        TableSnapshot c = snap("t", List.of("k"), List.of(row("k", 1, "v", new BigDecimal("1.5"))));   // "n" absent (a Mongo doc without it)
        assertThat(DbDiff.table(a, c).updated.get(0).columns).containsExactly("n");
        assertThat(TableSnapshot.norm(new byte[] {1, 2})).isEqualTo("b:AQI=");
        assertThat(TableSnapshot.norm(0.0d)).isEqualTo(TableSnapshot.norm(0));
    }

    @Test
    void keylessTableIsAMultiset() {
        TableSnapshot a = snap("log", List.of(), List.of(row("m", "x"), row("m", "x"), row("m", "y")));
        TableSnapshot b = snap("log", List.of(), List.of(row("m", "x"), row("m", "z"), row("m", "y"), row("m", "y")));
        DbDiff.TableDiff d = DbDiff.table(a, b);
        assertThat(d.inserted).containsExactlyInAnyOrder(row("m", "z"), row("m", "y"));
        assertThat(d.deleted).containsExactly(row("m", "x"));
        assertThat(d.updated).isEmpty();
    }

    @Test
    void compositeKeyResolvesIgnoringCase() {
        assertThat(TableSnapshot.resolve("lines", List.of("ORDER_ID", "LINE_NO", "QTY"), List.of("order_id", "line_no"))).containsExactly("ORDER_ID", "LINE_NO");
        assertThatThrownBy(() -> TableSnapshot.resolve("lines", List.of("A"), List.of("b"))).isInstanceOf(DbException.class).hasMessageContaining("Key column b");
        TableSnapshot a = snap("lines", List.of("o", "l"), List.of(row("o", 1, "l", 1, "q", 2), row("o", 1, "l", 2, "q", 2)));
        TableSnapshot b = snap("lines", List.of("o", "l"), List.of(row("o", 1, "l", 1, "q", 3), row("o", 1, "l", 2, "q", 2)));
        assertThat(DbDiff.table(a, b).updated).hasSize(1);
        assertThatThrownBy(() -> DbDiff.table(a, snap("other", List.of("o"), List.of()))).hasMessageContaining("Cannot diff");
    }

    @Test
    void expectationGrammar() {
        DiffExpect e = DiffExpect.parse("inserted orders 1, updated payments >= 2,deleted audit=0");
        assertThat(e.toSpec()).isEqualTo("inserted orders == 1, updated payments >= 2, deleted audit == 0");
        assertThat(DiffExpect.parse("none").items()).isEmpty();
        assertThatThrownBy(() -> DiffExpect.parse("added orders 1")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("can't read");
        assertThatThrownBy(() -> DiffExpect.parse("inserted orders 1, inserted orders 2")).hasMessageContaining("given twice");
        // Δ221: a case variant is checked where the dialect is known (DiffExpect.checkDistinct), with the same message
        assertThatThrownBy(() -> DiffExpect.parse("inserted orders 1, inserted ORDERS 2").checkDistinct(true)).hasMessage("db diff: inserted ORDERS is given twice");
        assertThatThrownBy(() -> DiffExpect.parse(" ")).hasMessageContaining("needs an expectation");
    }

    @Test
    void checkIsStrictAndNamesTheRows() {
        TableSnapshot o1 = snap("orders", List.of("id"), List.of(row("id", 1)));
        TableSnapshot o2 = snap("orders", List.of("id"), List.of(row("id", 1), row("id", 2)));
        TableSnapshot p1 = snap("payments", List.of("id"), List.of(row("id", 7, "state", "PENDING")));
        TableSnapshot p2 = snap("payments", List.of("id"), List.of(row("id", 7, "state", "DONE")));
        List<DbDiff.TableDiff> diffs = List.of(DbDiff.table(o1, o2), DbDiff.table(p1, p2));
        assertThat(DiffExpect.parse("inserted orders 1, updated payments 1").check(diffs)).isEmpty();
        assertThat(DiffExpect.parse("inserted orders >= 1, updated payments >= 0").check(diffs)).isEmpty();
        // an unmentioned change fails
        List<String> bad = DiffExpect.parse("inserted orders 1").check(diffs);
        assertThat(bad).singleElement().asString().contains("updated payments == 0 (not in the expectation), got 1").contains("state: PENDING -> DONE");
        // a wrong count lists the rows; an unknown table is reported
        assertThat(DiffExpect.parse("inserted orders 2, updated payments 1").check(diffs)).singleElement().asString()
                .contains("expected inserted orders == 2, got 1").contains("{id=2}");
        assertThat(DiffExpect.parse("inserted ghosts 0, inserted orders 1, updated payments 1").check(diffs)).singleElement().asString().contains("ghosts is not in the snapshot");
        assertThat(DiffExpect.parse("none").check(diffs)).hasSize(2);
    }

    @Test
    void failureRowsAreMasked() {
        DbMask.register("tok-SECRET-123");
        TableSnapshot a = snap("users", List.of("id"), List.of());
        TableSnapshot b = snap("users", List.of("id"), List.of(row("id", 1, "api_key", "tok-SECRET-123", "url", "jdbc:x://u:pw-9@h/db")));
        List<String> bad = DiffExpect.parse("none").check(List.of(DbDiff.table(a, b)));
        assertThat(bad.get(0)).doesNotContain("tok-SECRET-123").doesNotContain("pw-9");
    }

    @Test
    void tableSpecs() {
        List<TableSpec> t = TableSpec.parseList("orders, lines(order_id + line_no),shop.audit");
        assertThat(t).extracting(s -> s.table).containsExactly("orders", "lines", "shop.audit");
        assertThat(t.get(1).key).containsExactly("order_id", "line_no");
        assertThat(TableSpec.toSpec(t)).isEqualTo("orders,lines(order_id+line_no),shop.audit");
        assertThat(TableSpec.parseList(null)).isEmpty();
        assertThatThrownBy(() -> TableSpec.parseList("orders; drop table x")).hasMessageContaining("can't read table");
        assertThatThrownBy(() -> TableSpec.parseList("a,a")).hasMessageContaining("listed twice");
        // Δ221: a case variant is checked where the dialect is known (TableSpec.checkDistinct), with the same message
        assertThatThrownBy(() -> TableSpec.checkDistinct(TableSpec.parseList("a,A"), true)).hasMessage("table A is listed twice");
    }
}

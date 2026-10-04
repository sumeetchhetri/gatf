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
package com.gatf.db.check;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.db.DbException;
import com.gatf.db.DbResult;

/** Δ185 R1: row-count and column matchers, pure. */
class DbExpectTest {

    @SafeVarargs
    static DbResult result(Map<String, Object>... rows) {
        List<String> cols = new ArrayList<>();
        for (Map<String, Object> r : rows) for (String k : r.keySet()) if (!cols.contains(k)) cols.add(k);
        return new DbResult(cols, Arrays.asList(rows), 2);
    }

    static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static List<String> eval(String rows, List<String> cols, DbResult r) {
        return DbExpect.parse(rows, cols).evaluate(r, null);
    }

    @Test
    void rowCounts() {
        DbResult one = result(row("ID", 1));
        DbResult none = result();
        assertThat(eval("== 1", null, one)).isEmpty();
        assertThat(eval("1", null, one)).isEmpty();
        assertThat(eval("==1", null, one)).isEmpty();
        assertThat(eval("= 1", null, one)).isEmpty();
        assertThat(eval(">= 1", null, one)).isEmpty();
        assertThat(eval("> 0", null, one)).isEmpty();
        assertThat(eval("!= 0", null, one)).isEmpty();
        assertThat(eval("<= 1", null, one)).isEmpty();
        assertThat(eval("< 1", null, none)).isEmpty();
        assertThat(eval("==0", null, none)).isEmpty();
        assertThat(eval("== 0", null, one)).containsExactly("expected rows == 0, got 1");
        assertThat(eval("> 1", null, one)).containsExactly("expected rows > 1, got 1");
        for (String bad : new String[] {"", "x", "== -1", "=> 1", "== 1.5", "== 99999999999"}) {
            if (bad.isEmpty()) continue;
            assertThatThrownBy(() -> DbExpect.rowCount(bad)).as(bad).isInstanceOf(DbException.class);
        }
        assertThatThrownBy(() -> DbExpect.parse(" ", Collections.emptyList())).isInstanceOf(DbException.class)
                .hasMessageContaining("needs a row count");
    }

    @Test
    void columnOperatorsNullsQuotesAndNumbers() {
        DbResult r = result(row("STATUS", "PAID", "TOTAL", new BigDecimal("10.50"), "SHIPPED_AT", null, "EMAIL", "a@example.com", "NOTE", "null"));
        assertThat(eval(null, List.of(
                "status == PAID",
                "status == 'PAID'",
                "status != NEW",
                "total == 10.5",
                "total >= 10",
                "total < 11",
                "total <= 10.50",
                "shipped_at == null",
                "email != null",
                "email ~ .*@example\\.com",
                "email !~ .*@other\\.com",
                "note == 'null'",
                "note != null",
                "status == \"PAID\""), r)).isEmpty();
        assertThat(eval(null, List.of("status == NEW"), r)).containsExactly("row 1: status expected == 'NEW', got 'PAID'");
        assertThat(eval(null, List.of("shipped_at != null"), r)).containsExactly("row 1: shipped_at expected != null, got null");
        assertThat(eval(null, List.of("note == null"), r)).containsExactly("row 1: note expected == null, got 'null'");
        assertThat(eval(null, List.of("total > 11"), r)).containsExactly("row 1: total expected > '11', got '10.50'");
        assertThat(eval(null, List.of("status > 1"), r)).containsExactly("row 1: status expected > '1', got 'PAID' (not a number)");
        assertThat(eval(null, List.of("email ~ example"), r)).as("regex matches the whole value").hasSize(1);
        // a quoted value compares as text: leading zeros and trailing zeros matter
        DbResult z = result(row("ZIP", "01234", "VER", "1.10", "NIL", null));
        assertThat(eval(null, List.of("zip == 1234", "ver == 1.1", "zip == '01234'", "ver != '1.1'", "nil !~ x", "nil != x"), z)).isEmpty();
        assertThat(eval(null, List.of("zip == '1234'"), z)).containsExactly("row 1: zip expected == '1234', got '01234'");
    }

    @Test
    void everyRowIsCheckedAndMismatchesAreCapped() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 15; i++) rows.add(row("ID", i, "STATE", i == 3 ? "OK" : "BAD"));
        DbResult r = new DbResult(List.of("ID", "STATE"), rows, 1);
        List<String> f = eval(null, List.of("state == OK"), r);
        assertThat(f).hasSize(DbExpect.MAX_FAILURES + 1);
        assertThat(f.get(0)).isEqualTo("row 1: state expected == 'OK', got 'BAD'");
        assertThat(f.get(f.size() - 1)).isEqualTo("... and 4 more mismatch(es)");
    }

    @Test
    void columnsByLabelPathOrJsonPath() {
        Map<String, Object> doc = row("_id", "o1", "status", "A",
                "address", row("city", "Pune"),
                "items", List.of(row("sku", "A-1", "qty", 2), row("sku", "B-2", "qty", 5)));
        DbResult r = result(doc);
        assertThat(eval("1", List.of("address.city == Pune", "items.1.sku == B-2", "$.items[0].qty == 2",
                "$.items[?(@.sku == 'B-2')].qty == '[5]'", "address.zip == null", "$.missing == null", "STATUS == A"), r)).isEmpty();
        assertThat(eval(null, List.of("nosuch == 1"), r)).containsExactly("row 1: no column nosuch (columns: _id, status, address, items)");
        assertThat(eval(null, List.of("address.city == Mumbai"), r)).containsExactly("row 1: address.city expected == 'Mumbai', got 'Pune'");
        // a dotted name whose first part is no column is a typo, not a null
        assertThat(eval(null, List.of("o.status != BROKEN"), result(row("STATUS", "PAID")))).containsExactly("row 1: no column o.status (columns: STATUS)");
    }

    @Test
    void noRowsFailColumnChecksUnlessZeroRowsWereExpected() {
        DbResult none = result();
        assertThat(eval(null, List.of("status == PAID"), none)).containsExactly("column status: no rows to check");
        assertThat(eval("== 0", List.of("status == PAID"), none)).isEmpty();
        assertThat(eval(">= 1", List.of("status == PAID"), none)).containsExactly("expected rows >= 1, got 0", "column status: no rows to check");
    }

    @Test
    void expectedValuesAreTemplatedNotTheColumns() {
        DbResult r = result(row("STATUS", "PAID", "ID", 42));
        DbExpect e = DbExpect.parse(null, List.of("id == ${orderId}", "status ~ ${p}"));
        assertThat(e.evaluate(r, s -> s.replace("${orderId}", "42").replace("${p}", "PA.*"))).isEmpty();
        assertThat(e.evaluate(r, s -> s.replace("${orderId}", "43").replace("${p}", "PA.*"))).containsExactly("row 1: id expected == '43', got '42'");
        DbExpect bad = DbExpect.parse(null, List.of("status ~ ${p}"));
        assertThat(bad.evaluate(r, s -> "(")).singleElement().asString().contains("bad regular expression");
    }

    @Test
    void syntaxErrorsNameTheProblem() {
        assertThatThrownBy(() -> DbExpect.column("status")).hasMessageContaining("<column> <op> <value>");
        assertThatThrownBy(() -> DbExpect.column("status === x")).hasMessageContaining("op one of");
        assertThatThrownBy(() -> DbExpect.column("status ==")).hasMessageContaining("has no value");
        assertThatThrownBy(() -> DbExpect.column("total > null")).hasMessageContaining("null only works with == and !=");
        assertThatThrownBy(() -> DbExpect.column("email ~ (")).hasMessageContaining("bad regular expression");
        assertThat(DbExpect.column("$.a[?(@.b == 'x y')].c == 'p q'").toString()).isEqualTo("$.a[?(@.b == 'x y')].c == 'p q'");
        assertThat(DbExpect.column("s == 'it\\'s'").toString()).isEqualTo("s == 'it's'");
        assertThat(DbExpect.parse("== 1", List.of("a == b")).describe()).containsExactly("rows == 1", "a == b");
    }
}

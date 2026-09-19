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

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

/** Δ184: {@link SqlBinder} rewrites markers to {@code ?} and never splices a value into the text. */
class SqlBinderTest {

    private static Function<String, Optional<Object>> vars(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return n -> m.containsKey(n) ? Optional.of(m.get(n) == null ? DbValues.NULL : m.get(n)) : Optional.empty();
    }

    @Test
    void namedMarkersBecomePlaceholdersInOrder() {
        SqlBinder.Bound b = SqlBinder.bind("select * from t where a = :a and b in (:b, :a)", null, vars("a", 1, "b", "x"), true);
        assertThat(b.sql).isEqualTo("select * from t where a = ? and b in (?, ?)");
        assertThat(b.values).containsExactly(1, "x", 1);
    }

    @Test
    void injectionValueIsBoundNotSpliced() {
        String evil = "' OR 1=1 --";
        SqlBinder.Bound b = SqlBinder.bind("select id from users where name = :name", null, vars("name", evil), true);
        assertThat(b.sql).isEqualTo("select id from users where name = ?").doesNotContain("OR 1=1");
        assertThat(b.values).containsExactly(evil);
    }

    @Test
    void markersInsideLiteralsCommentsAndQuotedNamesAreIgnored() {
        String sql = "select ':a', \"col:a\", `x:a`, $$ :a ? $$, E'it\\'s :a' -- :a ?\n"
                + "/* :a ? /* nested :a */ still */ from t where x = :a";
        SqlBinder.Bound b = SqlBinder.bind(sql, Arrays.asList(), vars("a", 5), true);
        assertThat(b.values).containsExactly(5);
        assertThat(b.sql).endsWith("where x = ?").contains("':a'").contains("$$ :a ? $$").contains("-- :a ?");
    }

    @Test
    void castsAssignmentsAndGluedColonsAreNotMarkers() {
        SqlBinder.Bound b = SqlBinder.bind("select a::int, @v := 1, '10:30', x from jdbc:t where t = 10:30", null, vars("int", 1, "30", 2), true);
        assertThat(b.noBinds()).isTrue();
        assertThat(b.sql).isEqualTo("select a::int, @v := 1, '10:30', x from jdbc:t where t = 10:30");
    }

    @Test
    void strictUnknownNameFailsLenientKeepsText() {
        assertThatThrownBy(() -> SqlBinder.bind("select :missing", null, vars(), true))
                .isInstanceOf(DbException.class).hasMessageContaining(":missing");
        SqlBinder.Bound b = SqlBinder.bind("create trigger t before insert on x for each row begin set :new.a = 1; end", null, vars(), false);
        assertThat(b.noBinds()).isTrue();
        assertThat(b.sql).contains(":new.a");
    }

    @Test
    void positionalBindsNeedExactCount() {
        SqlBinder.Bound b = SqlBinder.bind("insert into t values (?, ?)", List.of(1, "a"), null, true);
        assertThat(b.values).containsExactly(1, "a");
        assertThatThrownBy(() -> SqlBinder.bind("select ?, ?", List.of(1), null, true)).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> SqlBinder.bind("select ?", List.of(1, 2), null, true)).isInstanceOf(DbException.class);
    }

    @Test
    void withoutPositionalListQuestionMarksStayForTheDriver() {
        SqlBinder.Bound b = SqlBinder.bind("select doc ? 'k' from t", null, vars(), true);
        assertThat(b.noBinds()).isTrue();
        assertThat(b.sql).isEqualTo("select doc ? 'k' from t");
    }

    @Test
    void jsonbOperatorsAreNotPositionalMarkers() {
        SqlBinder.Bound b = SqlBinder.bind("select 1 from t where d ?| array['a'] and d ?& array['b'] and d ?? 'c' and id = ?", List.of(7), null, true);
        assertThat(b.values).containsExactly(7);
        assertThat(b.sql).contains("?|").contains("?&").contains("??");
    }

    @Test
    void nullBindIsSqlNull() {
        SqlBinder.Bound b = SqlBinder.bind("update t set a = :v", null, vars("v", null), true);
        assertThat(b.values).hasSize(1).containsNull();
    }

    @Test
    void unterminatedLiteralDoesNotLoop() {
        SqlBinder.Bound b = SqlBinder.bind("select 'abc :a", null, vars("a", 1), true);
        assertThat(b.noBinds()).isTrue();
    }
}

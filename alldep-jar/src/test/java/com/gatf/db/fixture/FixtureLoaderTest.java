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
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.db.DbException;
import com.gatf.db.SqlScript;

/** Δ201: fixture files (SQL, JSON, CSV) into ordered operations. */
class FixtureLoaderTest {

    @Test
    void sqlSplitsOnTopLevelSemicolonsOnly() {
        Fixture f = FixtureLoader.parse("seed.sql", "-- a comment; not a split\n"
                + "insert into orders(id, note) values (1, 'a;b');\n"
                + "/* block ; */ INSERT INTO shop.payments values (2, $$x;y$$);\n"
                + "update orders set note = 'c' where id = 1;\n  ;\n-- trailing comment only\n", null);
        assertThat(f.ops()).hasSize(3);
        assertThat(f.ops().get(0).statement).endsWith("\ninsert into orders(id, note) values (1, 'a;b')");   // a leading comment is kept, harmlessly
        assertThat(f.ops().get(1).statement).contains("$$x;y$$");
        assertThat(f.tables()).containsExactly("orders", "shop.payments");
        assertThat(f.rowCount()).isZero();
        assertThat(SqlScript.writeTarget("update orders set x = 1")).isEqualTo("orders");
        assertThat(SqlScript.writeTarget("DELETE FROM shop.audit where 1=1")).isEqualTo("shop.audit");
        assertThat(SqlScript.writeTarget("select 1")).isNull();
        assertThat(SqlScript.writeTarget("insert into \"Quoted\" values (1)")).isNull();
        assertThat(SqlScript.writeTarget("MERGE INTO t USING s ON (1=1)")).isEqualTo("t");
    }

    @Test
    void jsonObjectOfTablesKeepsOrderAndTypes() {
        Fixture f = FixtureLoader.parse("fixtures/shop.json", "{\"orders\": [{\"id\": 1, \"total\": 9.50, \"tags\": [\"a\"], \"meta\": {\"k\": true}, \"gone\": null}],"
                + " \"payments\": {\"id\": 10, \"order_id\": 1}}", null);
        assertThat(f.tables()).containsExactly("orders", "payments");
        Map<String, Object> row = f.ops().get(0).row;
        assertThat(row.keySet()).containsExactly("id", "total", "tags", "meta", "gone");
        assertThat(row.get("id")).isEqualTo(1);
        assertThat((BigDecimal) row.get("total")).isEqualByComparingTo("9.50");   // exact decimal, not a double
        assertThat(row.get("tags")).isEqualTo(List.of("a"));
        assertThat(row.get("gone")).isNull();
        assertThat(f.rowCount()).isEqualTo(2);
    }

    @Test
    void jsonArrayUsesTheFileNameOrTheIntoTable() {
        assertThat(FixtureLoader.parse("data/orders.json", "[{\"id\":1},{\"id\":2}]", null).tables()).containsExactly("orders");
        assertThat(FixtureLoader.parse("data/orders.json", "[{\"id\":1}]", "archive").tables()).containsExactly("archive");
        assertThatThrownBy(() -> FixtureLoader.parse("x.json", "[1]", null)).isInstanceOf(DbException.class).hasMessageContaining("not an object");
        assertThatThrownBy(() -> FixtureLoader.parse("x.json", "{\"t\": 5}", null)).hasMessageContaining("array of rows");
        assertThatThrownBy(() -> FixtureLoader.parse("x.json", "{bad", null)).hasMessageContaining("not valid JSON");
    }

    @Test
    void csvQuotingNullsAndBom() {
        Fixture f = FixtureLoader.parse("customers.csv", "﻿id,name,note\r\n1,\"Smith, J\",\r\n2,\"say \"\"hi\"\"\",\"\"\n\n", null);
        assertThat(f.tables()).containsExactly("customers");
        assertThat(f.ops()).hasSize(2);
        assertThat(f.ops().get(0).row).containsEntry("id", "1").containsEntry("name", "Smith, J").containsEntry("note", null);
        assertThat(f.ops().get(1).row).containsEntry("name", "say \"hi\"").containsEntry("note", "");
        assertThat(FixtureLoader.parseCsv("a,b\n\"x\ny\",2")).containsExactly(Arrays.asList("a", "b"), Arrays.asList("x\ny", "2"));
        assertThatThrownBy(() -> FixtureLoader.parse("t.csv", "a,b\n1\n", null)).hasMessageContaining("line 2 has 1 fields");
        assertThatThrownBy(() -> FixtureLoader.parse("t.csv", "a,b\n\"1,2\n", null)).hasMessageContaining("unterminated");
        assertThatThrownBy(() -> FixtureLoader.parse("t.csv", "a,,b\n", null)).hasMessageContaining("empty column name");
    }

    @Test
    void unknownExtensionAndEmptySqlAreRefused() {
        assertThatThrownBy(() -> FixtureLoader.parse("t.xml", "<x/>", null)).hasMessageContaining(".sql, .json or .csv");
        assertThatThrownBy(() -> FixtureLoader.parse("t.sql", "-- nothing\n", null)).hasMessageContaining("no statements");
    }
}

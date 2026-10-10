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

import org.junit.jupiter.api.Test;

/** Δ201: the {@code db seed|restore|teardown|snapshot|diff} grammar (R1). */
class DbStepSpecTest {

    @Test
    void parsesEveryVerbAndRoundTrips() {
        String[] in = {
            "seed shopdb \"fixtures/orders.json\"",
            "seed \"${dsn}\" 'fx/c.csv' into customers tables orders, lines(order_id + line_no)",
            "restore shopdb",
            "restore shopdb tables orders,payments",
            "teardown shopdb",
            "snapshot shopdb tables orders, payments(id) as before",
            "diff before expect inserted orders 1, updated payments >= 1",
            "diff before expect none",
        };
        for (String s : in) {
            DbStepSpec a = DbStepSpec.parse(s);
            DbStepSpec b = DbStepSpec.parse(a.toCmd());
            assertThat(b.toCmd()).as(s).isEqualTo(a.toCmd());
        }
        DbStepSpec seed = DbStepSpec.parse(in[1]);
        assertThat(seed.dsn).isEqualTo("${dsn}");
        assertThat(seed.file).isEqualTo("fx/c.csv");
        assertThat(seed.into).isEqualTo("customers");
        assertThat(seed.tables).hasSize(2);
        assertThat(DbStepSpec.parse(in[5]).name).isEqualTo("before");
        assertThat(DbStepSpec.parse(in[6]).expect.toSpec()).isEqualTo("inserted orders == 1, updated payments >= 1");
        assertThat(DbStepSpec.matches("db seed x y")).isTrue();
        assertThat(DbStepSpec.matches("DB Diff a expect none")).isTrue();
        assertThat(DbStepSpec.matches("db query x \"select 1\"")).isFalse();   // Δ185's family
        assertThat(DbStepSpec.matches("dbx seed")).isFalse();
    }

    @Test
    void mistakesFailAtParseTime() {
        assertThatThrownBy(() -> DbStepSpec.parse("drop shopdb")).hasMessageContaining("expected seed");
        assertThatThrownBy(() -> DbStepSpec.parse("seed shopdb")).hasMessageContaining("usage db seed");
        assertThatThrownBy(() -> DbStepSpec.parse("seed shopdb f.json extra")).hasMessageContaining("unexpected 'extra'");
        assertThatThrownBy(() -> DbStepSpec.parse("seed shopdb f.json into bad;name")).hasMessageContaining("bad table name");
        assertThatThrownBy(() -> DbStepSpec.parse("restore shopdb orders")).hasMessageContaining("usage db restore");
        assertThatThrownBy(() -> DbStepSpec.parse("teardown shopdb now")).hasMessageContaining("usage db teardown");
        assertThatThrownBy(() -> DbStepSpec.parse("snapshot shopdb tables orders")).hasMessageContaining("usage db snapshot");
        assertThatThrownBy(() -> DbStepSpec.parse("snapshot shopdb tables orders as a b")).hasMessageContaining("usage db snapshot");
        assertThatThrownBy(() -> DbStepSpec.parse("diff before inserted orders 1")).hasMessageContaining("usage db diff");
        assertThatThrownBy(() -> DbStepSpec.parse("diff before expect added orders 1")).hasMessageContaining("can't read");
        assertThatThrownBy(() -> DbStepSpec.parse("seed shopdb \"f.json")).hasMessageContaining("unterminated quote");
        assertThatThrownBy(() -> DbStepSpec.parse("")).hasMessageContaining("expected seed");
    }
}

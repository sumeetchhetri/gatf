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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Δ199 R1: CQL bind coercion and read normalisation. */
class CqlValuesTest {

    @Test
    void textBindsBecomeTheColumnType() {
        assertThat(CqlValues.coerce("42", "int", ":id")).isEqualTo(42);
        assertThat(CqlValues.coerce(" 7 ", "bigint", ":n")).isEqualTo(7L);
        assertThat(CqlValues.coerce("3", "smallint", ":n")).isEqualTo((short) 3);
        assertThat(CqlValues.coerce("3", "tinyint", ":n")).isEqualTo((byte) 3);
        assertThat(CqlValues.coerce("123456789012345678901234567890", "varint", ":n")).isEqualTo(new BigInteger("123456789012345678901234567890"));
        assertThat(CqlValues.coerce("1.5", "float", ":n")).isEqualTo(1.5f);
        assertThat(CqlValues.coerce("1.5", "double", ":n")).isEqualTo(1.5d);
        assertThat(CqlValues.coerce("1.50", "decimal", ":n")).isEqualTo(new BigDecimal("1.50"));
        assertThat(CqlValues.coerce("TRUE", "boolean", ":b")).isEqualTo(true);
        assertThat(CqlValues.coerce("false", "boolean", ":b")).isEqualTo(false);
        UUID u = UUID.randomUUID();
        assertThat(CqlValues.coerce(u.toString(), "uuid", ":u")).isEqualTo(u);
        assertThat(CqlValues.coerce(u.toString(), "timeuuid", ":u")).isEqualTo(u);
        assertThat(CqlValues.coerce("2026-11-16", "date", ":d")).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(CqlValues.coerce("10:30:00", "time", ":t")).isEqualTo(LocalTime.of(10, 30));
        assertThat(CqlValues.coerce("x", "text", ":s")).isEqualTo("x");
        assertThat(CqlValues.coerce(5, "varchar", ":s")).isEqualTo("5");
        assertThat(CqlValues.coerce("x", "ascii", ":s")).isEqualTo("x");
        assertThat(CqlValues.coerce(null, "int", ":s")).isNull();
        assertThat(CqlValues.coerce(DbValues.NULL, "int", ":s")).isNull();
        assertThat(CqlValues.coerce("x", null, ":s")).isEqualTo("x");
        assertThat(CqlValues.coerce("1y2mo", "duration", ":d")).isEqualTo("1y2mo");   // the driver judges unknown types
    }

    @Test
    void numbersConvertBetweenWidths() {
        assertThat(CqlValues.coerce(7L, "int", ":n")).isEqualTo(7);
        assertThat(CqlValues.coerce(7, "bigint", ":n")).isEqualTo(7L);
        assertThat(CqlValues.coerce(7, "varint", ":n")).isEqualTo(BigInteger.valueOf(7));
        assertThat(CqlValues.coerce(2, "decimal", ":n")).isEqualTo(new BigDecimal("2"));
        assertThat(CqlValues.coerce(2, "double", ":n")).isEqualTo(2d);
        assertThat(CqlValues.coerce(2, "float", ":n")).isEqualTo(2f);
        assertThat(CqlValues.coerce(2, "smallint", ":n")).isEqualTo((short) 2);
        assertThat(CqlValues.coerce(true, "boolean", ":n")).isEqualTo(true);
        assertThatThrownBy(() -> CqlValues.coerce(1L << 40, "int", ":n")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CqlValues.coerce(70000, "smallint", ":n")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CqlValues.coerce(300, "tinyint", ":n")).isInstanceOf(DbException.class);
    }

    @Test
    void timestampsAcceptCommonForms() {
        Instant t = Instant.parse("2026-11-16T10:00:00Z");
        assertThat(CqlValues.coerce("2026-11-16T10:00:00Z", "timestamp", ":t")).isEqualTo(t);
        assertThat(CqlValues.coerce("2026-11-16T15:30:00+05:30", "timestamp", ":t")).isEqualTo(t);
        assertThat(CqlValues.coerce("2026-11-16 10:00:00", "timestamp", ":t")).isEqualTo(t);
        assertThat(CqlValues.coerce(String.valueOf(t.toEpochMilli()), "timestamp", ":t")).isEqualTo(t);
        assertThat(CqlValues.coerce("2026-11-16", "timestamp", ":t")).isEqualTo(Instant.parse("2026-11-16T00:00:00Z"));
    }

    @Test
    void blobsInetAndCollections() throws Exception {
        assertThat(CqlValues.coerce("0xCAFE", "blob", ":b")).isEqualTo(ByteBuffer.wrap(new byte[] {(byte) 0xca, (byte) 0xfe}));
        assertThat(CqlValues.coerce("yv4=", "blob", ":b")).isEqualTo(ByteBuffer.wrap(new byte[] {(byte) 0xca, (byte) 0xfe}));
        assertThat(CqlValues.coerce(new byte[] {1}, "blob", ":b")).isEqualTo(ByteBuffer.wrap(new byte[] {1}));
        assertThat(CqlValues.coerce("10.0.0.1", "inet", ":i")).isEqualTo(InetAddress.getByName("10.0.0.1"));
        // a host name would be resolved through DNS; only literals bind
        assertThatThrownBy(() -> CqlValues.coerce("example.com", "inet", ":i")).isInstanceOf(DbException.class);
        assertThat(CqlValues.coerce("[1, \"2\"]", "list<int>", ":l")).isEqualTo(List.of(1, 2));
        assertThat(CqlValues.coerce("[\"a\", \"a\", \"b\"]", "frozen<set<text>>", ":s")).isEqualTo(new LinkedHashSet<>(List.of("a", "b")));
        assertThat(CqlValues.coerce("{\"a\": \"1\"}", "map<text, int>", ":m")).isEqualTo(Map.of("a", 1));
        assertThat(CqlValues.coerce(List.of("3"), "list<bigint>", ":l")).isEqualTo(List.of(3L));
        assertThat(CqlValues.coerce(Map.of("k", "[1]"), "map<text, frozen<list<int>>>", ":m")).isEqualTo(Map.of("k", List.of(1)));
        assertThat(CqlValues.coerce(7, "list<int>", ":l")).isEqualTo(7);
        assertThat(CqlValues.coerce(7, "map<text, int>", ":l")).isEqualTo(7);
        assertThat(CqlValues.coerce("{}", "map<text>", ":l")).isEqualTo("{}");
        assertThat(CqlValues.splitTopLevel("text, frozen<map<text, int>>")).containsExactly("text", "frozen<map<text, int>>");
    }

    @Test
    void badValuesFailWithoutShowingTheValue() {
        assertThatThrownBy(() -> CqlValues.coerce("s3cret-not-a-number", "int", ":pin"))
                .isInstanceOf(DbException.class).hasMessageContaining(":pin").hasMessageContaining("String(19)")
                .hasMessageNotContaining("s3cret");
        assertThatThrownBy(() -> CqlValues.coerce("maybe", "boolean", ":b")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CqlValues.coerce("0xABC", "blob", ":b")).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> CqlValues.coerce("[1,", "list<int>", ":b")).isInstanceOf(DbException.class);
    }

    @Test
    void readValuesNormalise() throws Exception {
        assertThat(CqlValues.normalize(null)).isNull();
        assertThat(CqlValues.normalize(5)).isEqualTo(5);
        assertThat(CqlValues.normalize("s")).isEqualTo("s");
        assertThat(CqlValues.normalize(true)).isEqualTo(true);
        UUID u = UUID.randomUUID();
        assertThat(CqlValues.normalize(u)).isEqualTo(u.toString());
        assertThat(CqlValues.normalize(Instant.parse("2026-11-16T10:00:00Z"))).isEqualTo("2026-11-16T10:00:00Z");
        assertThat(CqlValues.normalize(InetAddress.getByName("127.0.0.1"))).isEqualTo("127.0.0.1");
        ByteBuffer b = ByteBuffer.wrap(new byte[] {(byte) 0xca, (byte) 0xfe});
        assertThat(CqlValues.normalize(b)).isEqualTo("yv4=");
        assertThat(b.remaining()).isEqualTo(2);   // not consumed
        assertThat(CqlValues.normalize(Set.of(u))).isEqualTo(List.of(u.toString()));
        assertThat(CqlValues.normalize(new TreeMap<>(Map.of(1, LocalDate.of(2026, 1, 2))))).isEqualTo(Map.of("1", "2026-01-02"));
        assertThat(DbValues.asString(CqlValues.normalize(List.of(1, 2)))).isEqualTo("[1,2]");
    }

    @Test
    void consistencyNamesAreChecked() {
        assertThat(CqlValues.consistency(" local_quorum ", "x")).isEqualTo("LOCAL_QUORUM");
        assertThatThrownBy(() -> CqlValues.consistency("MOSTLY", "x")).isInstanceOf(DbException.class).hasMessageContaining("LOCAL_ONE");
        assertThatThrownBy(() -> CqlValues.consistency(null, "x")).isInstanceOf(DbException.class);
    }
}

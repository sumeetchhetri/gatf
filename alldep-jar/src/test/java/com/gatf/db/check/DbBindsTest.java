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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.gatf.db.DbException;
import com.gatf.db.DbValues;

/** Δ185 R1: bind sources (response JSONPath, templates, type suffixes, fallback), pure. */
class DbBindsTest {

    private static final String BODY = "{\"id\": 42, \"code\": \"A-1\", \"price\": 9.5, \"ok\": true, \"none\": null,"
            + " \"items\": [{\"sku\": \"X\", \"qty\": 2}], \"tags\": [\"a\", \"b\"]}";

    @Test
    void responseJsonPathKeepsTheJsonType() {
        Map<String, String> src = new LinkedHashMap<>();
        src.put("id", "$.id");
        src.put("code", "$.code");
        src.put("price", "$.price");
        src.put("ok", "$.ok");
        src.put("none", "$.none");
        src.put("qty", "$.items[?(@.sku == 'X')].qty");
        src.put("tags", "$.tags");
        src.put("idText", "$.id::string");
        Function<String, Optional<Object>> b = DbBinds.of(src, BODY, null, null);
        assertThat(b.apply("id")).contains(42);
        assertThat(b.apply("code")).contains("A-1");
        assertThat(b.apply("price")).contains(9.5);
        assertThat(b.apply("ok")).contains(true);
        assertThat(b.apply("none")).contains(DbValues.NULL);
        assertThat(b.apply("qty")).contains(2);
        assertThat(b.apply("tags")).contains("[\"a\",\"b\"]");
        assertThat(b.apply("idText")).contains("42");
        assertThat(b.apply("other")).isEmpty();
    }

    @Test
    void templatesTypeSuffixesAndFallback() {
        Map<String, String> src = new LinkedHashMap<>();
        src.put("id", "${orderId}::int");
        src.put("big", "${n}::long");
        src.put("amt", "12.30::decimal");
        src.put("d", "1.5::double");
        src.put("flag", "1::bool");
        src.put("lit", "plain text");
        AtomicInteger templated = new AtomicInteger();
        Function<String, Optional<Object>> b = DbBinds.of(src, null, s -> {
            templated.incrementAndGet();
            return s.replace("${orderId}", "7").replace("${n}", "9000000000");
        }, n -> n.equals("fromVars") ? Optional.of("v") : Optional.empty());
        assertThat(b.apply("id")).contains(7);
        assertThat(b.apply("id")).as("resolved once per check").contains(7);
        assertThat(b.apply("big")).contains(9_000_000_000L);
        assertThat(b.apply("amt")).contains(new BigDecimal("12.30"));
        assertThat(b.apply("d")).contains(1.5d);
        assertThat(b.apply("flag")).contains(Boolean.TRUE);
        assertThat(b.apply("lit")).contains("plain text");
        assertThat(b.apply("fromVars")).contains("v");
        assertThat(b.apply("nothing")).isEmpty();
        assertThat(templated.get()).isEqualTo(2);
    }

    @Test
    void badSourcesFailWithTheBindName() {
        Map<String, String> src = new LinkedHashMap<>();
        src.put("a", "$.nope");
        src.put("b", "abc::int");
        src.put("c", "$.id");
        src.put("d", "maybe::bool");
        assertThatThrownBy(() -> DbBinds.of(src, BODY, null, null).apply("a")).isInstanceOf(DbException.class)
                .hasMessageContaining("bind :a: $.nope not found in the response");
        assertThatThrownBy(() -> DbBinds.of(src, BODY, null, null).apply("b")).hasMessageContaining("bind :b: 'abc' is not a valid int");
        assertThatThrownBy(() -> DbBinds.of(src, "", null, null).apply("c")).hasMessageContaining("needs a JSON response body");
        assertThatThrownBy(() -> DbBinds.of(src, BODY, null, null).apply("d")).hasMessageContaining("is not a valid bool");
    }
}

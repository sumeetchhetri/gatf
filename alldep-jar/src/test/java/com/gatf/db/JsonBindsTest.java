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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/** Δ200 R1: whole-value JSON binds. */
public class JsonBindsTest {

    static JsonNode bind(String json, Map<String, ?> vars, boolean strict, boolean asText) {
        return JsonBinds.bind(HttpDbProvider.parse(json, "t"), DbQuery.of(json).named(vars).strict(strict).build(), asText);
    }

    @Test
    void onlyWholeStringValuesBindAndTypesSurvive() {
        Map<String, Object> vars = new HashMap<>();
        vars.put("n", 5);
        vars.put("s", "{\"$gt\": 1}");
        vars.put("l", List.of(1, 2));
        vars.put("z", null);
        JsonNode out = bind("{\":n\": \":n\", \"a\": [\":s\", \"x :s\"], \"l\": \":l\", \"z\": \":z\", \"keep\": \":nope\"}", vars, false, false);
        assertThat(out.toString()).isEqualTo("{\":n\":5,\"a\":[\"{\\\"$gt\\\": 1}\",\"x :s\"],\"l\":[1,2],\"z\":null,\"keep\":\":nope\"}");
        assertThat(bind("{\"N\": \":n\"}", vars, true, true).toString()).isEqualTo("{\"N\":\"5\"}");
        assertThatThrownBy(() -> bind("{\"a\": \":nope\"}", vars, true, false)).isInstanceOf(DbException.class).hasMessageContaining(":nope");
        assertThatThrownBy(() -> JsonBinds.refusePositional(DbQuery.of("{}").bind(1).build(), "X")).hasMessageContaining("named binds");
    }

    @Test
    void javaValuesBecomeJson() {
        assertThat(JsonBinds.value(true).toString()).isEqualTo("true");
        assertThat(JsonBinds.value(1.5f).toString()).isEqualTo("1.5");
        assertThat(JsonBinds.value(new java.math.BigDecimal("2.50")).toString()).isEqualTo("2.50");
        assertThat(JsonBinds.value(Map.of("k", "v")).toString()).isEqualTo("{\"k\":\"v\"}");
        assertThat(JsonBinds.value(null).isNull()).isTrue();
    }
}

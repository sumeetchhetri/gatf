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
package com.gatf.protocol.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Δ166: json subset / regex / text matching of WebSocket messages and SSE data. */
class MessageMatcherTest {

    @Test
    void jsonIsASubsetMatch() {
        MessageMatcher m = MessageMatcher.of("json", "{\"type\":\"joined\",\"room\":\"lobby\"}");
        assertThat(m.matches("{\"type\":\"joined\",\"room\":\"lobby\",\"users\":2}")).isTrue();
        assertThat(m.matches("{\"type\":\"joined\",\"room\":\"other\"}")).isFalse();
        assertThat(m.matches("{\"type\":\"joined\"}")).isFalse();             // missing field
        assertThat(m.matches("not json")).isFalse();
        assertThat(m.matches("{\"type\":\"joined\",\"room\":\"lobby\"} trailing")).isFalse();   // strict JSON
        assertThat(m.matches("[1,2]")).isFalse();
        assertThat(m.matches(null)).isFalse();
    }

    @Test
    void jsonNestedArraysAndNumbers() {
        MessageMatcher m = MessageMatcher.of("json", "{\"a\":{\"b\":[1,{\"c\":true}]},\"n\":1.0}");
        assertThat(m.matches("{\"a\":{\"b\":[1,{\"c\":true,\"d\":0}],\"x\":1},\"n\":1}")).isTrue();
        assertThat(m.matches("{\"a\":{\"b\":[1,{\"c\":true},3]},\"n\":1}")).isFalse();   // array length differs
        assertThat(m.matches("{\"a\":{\"b\":[1,{\"c\":false}]},\"n\":1}")).isFalse();
        assertThat(m.matches("{\"a\":{\"b\":[1,{\"c\":true}]},\"n\":\"1\"}")).isFalse();  // string is not a number
        assertThat(MessageMatcher.of("json", "\"hi\"").matches("\"hi\"")).isTrue();
        assertThat(MessageMatcher.of("json", "null").matches("null")).isTrue();
    }

    @Test
    void regexFindsAndTextContains() {
        assertThat(MessageMatcher.of("regex", "echo: hel+o").matches("echo: helllo world")).isTrue();
        assertThat(MessageMatcher.of("regex", "^hello$").matches("say hello")).isFalse();
        assertThat(MessageMatcher.of("regex", "a.b").matches("a\nb")).isTrue();          // DOTALL
        assertThat(MessageMatcher.of("text", "lo w").matches("hello world")).isTrue();
        assertThat(MessageMatcher.of((String) null, "x.y").matches("xzy")).isFalse();    // text is literal
        assertThat(MessageMatcher.of("TEXT", "x").mode()).isEqualTo(MessageMatcher.Mode.TEXT);
    }

    @Test
    void badPatternsAreRejectedUpFront() {
        assertThatThrownBy(() -> MessageMatcher.of("regex", "(")).hasMessageContaining("invalid regex");
        assertThatThrownBy(() -> MessageMatcher.of("json", "{nope")).hasMessageContaining("invalid JSON");
        assertThatThrownBy(() -> MessageMatcher.of("json", "")).hasMessageContaining("invalid JSON");
        assertThatThrownBy(() -> MessageMatcher.of("xpath", "x")).hasMessageContaining("unknown match mode");
        assertThatThrownBy(() -> MessageMatcher.of("text", null)).hasMessageContaining("missing pattern");
    }

    @Test
    void hugeMessagesAreNotParsedAsJson() {
        StringBuilder b = new StringBuilder("{\"a\":\"");
        while (b.length() <= MessageMatcher.MAX_JSON_CHARS) b.append("xxxxxxxxxx");
        b.append("\"}");
        assertThat(MessageMatcher.of("json", "{}").matches(b.toString())).isFalse();
    }

    @Test
    void describeMasksSecrets() {
        assertThat(MessageMatcher.of("json", "{\"token\":\"abc\"}").describe()).isEqualTo("json {\"token\":\"****\"}");
    }
}

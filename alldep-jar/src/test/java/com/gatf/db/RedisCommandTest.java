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

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/** Δ199 R1: Redis command parsing and binding. */
class RedisCommandTest {

    @Test
    void splitsQuotesAndUppercasesTheName() {
        RedisCommand c = RedisCommand.parse("  hget  user:1   status ", null, null, true);
        assertThat(c.name).isEqualTo("HGET");
        assertThat(c.args).containsExactly("user:1", "status");
        assertThat(c.isRead()).isTrue();
        assertThat(c.isWrite()).isFalse();
        c = RedisCommand.parse("SET \"a key\" 'it''s' \"x\\\"y\\n\\t\\r\\\\\" ab\"c d\"e", null, null, true);
        assertThat(c.args).containsExactly("a key", "its", "x\"y\n\t\r\\", "abc de");
        assertThat(c.isWrite()).isTrue();
        assertThat(RedisCommand.parse("get ''", null, null, true).args).containsExactly("");
    }

    @Test
    void bindsWholeArgumentsOnly() {
        String evil = "x\r\nFLUSHALL\r\n other";
        RedisCommand c = RedisCommand.parse("HGET :key ? ':key' \":key\" pre:key", List.of(evil), n -> Optional.of("user:" + n), true);
        // each bound value is one argument as is: a CRLF or a space can't add an argument or a command
        assertThat(c.args).containsExactly("user:key", evil, ":key", ":key", "pre:key");
        assertThat(RedisCommand.parse("GET :n", null, n -> Optional.of(7), true).args)
                .containsExactly("7");
    }

    @Test
    void strictAndLenientNames() {
        assertThatThrownBy(() -> RedisCommand.parse("GET :missing", null, n -> Optional.empty(), true))
                .isInstanceOf(DbException.class).hasMessageContaining(":missing");
        assertThat(RedisCommand.parse("GET :missing", null, n -> Optional.empty(), false).args).containsExactly(":missing");
        assertThat(RedisCommand.parse("GET :missing", null, null, false).args).containsExactly(":missing");
        assertThat(RedisCommand.parse("GET :x", null, n -> null, false).args).containsExactly(":x");
        assertThatThrownBy(() -> RedisCommand.parse("GET :n", null, n -> Optional.of(DbValues.NULL), true)).hasMessageContaining("null");
    }

    @Test
    void positionalCountsMustMatch() {
        assertThat(RedisCommand.parse("GET ?", null, null, true).args).containsExactly("?");   // no values: text
        assertThatThrownBy(() -> RedisCommand.parse("HGET ? ?", List.of("a"), null, true)).hasMessageContaining("more ? markers");
        assertThatThrownBy(() -> RedisCommand.parse("GET ?", List.of("a", "b"), null, true)).hasMessageContaining("2 values");
        assertThat(RedisCommand.parse("GET ? '?'", List.of(5L), null, true).args).containsExactly("5", "?");
    }

    @Test
    void malformedCommandsFail() {
        assertThatThrownBy(() -> RedisCommand.parse("   ", null, null, true)).hasMessageContaining("empty");
        assertThatThrownBy(() -> RedisCommand.parse("GET \"open", null, null, true)).hasMessageContaining("Unterminated");
        assertThatThrownBy(() -> RedisCommand.parse("GET 'open", null, null, true)).hasMessageContaining("Unterminated");
        assertThatThrownBy(() -> RedisCommand.parse("\"G T\" k", null, null, true)).hasMessageContaining("command name");
        assertThatThrownBy(() -> RedisCommand.parse("? k", List.of("GET"), null, true)).hasMessageContaining("command name");
    }

    @Test
    void toStringNeverShowsArguments() {
        RedisCommand c = RedisCommand.parse("GET :k", null, n -> Optional.of("session:Bound-Secret-Token-9"), true);
        assertThat(c.toString()).isEqualTo("GET [1 args]");
        assertThat(RedisCommand.parse("PING", null, null, true).toString()).isEqualTo("PING [0 args]");
    }
}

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

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Δ184: URL/credential masking (the Δ174 seam, wired in Δ174b) and value mapping. */
class DbMaskTest {

    @AfterEach
    void clear() {
        DbMask.clearForTest();
    }

    @Test
    void masksUrlPasswordsInEveryCommonForm() {
        assertThat(DbMask.mask("jdbc:postgresql://db:5432/app?user=app&password=Hunter2&ssl=true"))
                .isEqualTo("jdbc:postgresql://db:5432/app?user=app&password=****&ssl=true");
        assertThat(DbMask.mask("jdbc:sqlserver://h;databaseName=x;password={a;b};user=sa")).doesNotContain("a;b").contains("password=****");
        assertThat(DbMask.mask("jdbc:mysql://root:Hunter2@db/app")).isEqualTo("jdbc:mysql://root:****@db/app");
        assertThat(DbMask.mask("mongodb://u%40x:p%3Aw@h:27017/?maxPoolSize=2")).isEqualTo("mongodb://u%40x:****@h:27017/?maxPoolSize=2");
        assertThat(DbMask.mask("jdbc:oracle:thin:scott/tiger@//h:1521/x")).isEqualTo("jdbc:oracle:thin:scott/****@//h:1521/x");
        assertThat(DbMask.mask("PWD=abc;Uid=x")).isEqualTo("PWD=****;Uid=x");
    }

    @Test
    void masksJsonKeysPassKeysAndOnlyWholeSecrets() {
        assertThat(DbMask.mask("{\"user\":\"a\",\"password\":\"p\\\"w\",\"x\":1}")).isEqualTo("{\"user\":\"a\",\"password\":\"****\",\"x\":1}");
        assertThat(DbMask.mask("pass=abc;user=x")).isEqualTo("pass=****;user=x");
        assertThat(DbMask.mask("db_password=abc")).isEqualTo("db_password=****");
        DbMask.register("test");
        assertThat(DbMask.mask("testdb on latest: bad password test")).isEqualTo("testdb on latest: bad password ****");
    }

    @Test
    void registeredSecretsAreMaskedAnywhere() {
        DbMask.register("s3cr3t-Pw");
        DbMask.register("ab"); // too short to mask safely
        assertThat(DbMask.mask("login failed for s3cr3t-Pw (ab)")).isEqualTo("login failed for **** (ab)");
        assertThat(DbMask.mask(null)).isNull();
    }

    @Test
    void dbExceptionMasksMessageAndCauseChain() {
        DbMask.register("TopSecret1");
        DbException e = new DbException("connect jdbc:x://u:TopSecret1@h failed",
                new SQLException("bad password TopSecret1", new IllegalStateException("url=jdbc:h2:mem:x;PASSWORD=TopSecret1")));
        assertThat(e.getMessage()).doesNotContain("TopSecret1").contains("SQLException").contains("IllegalStateException");
        assertThat(e.getCause()).isNull();
        assertThat(DbMask.bindPreview("TopSecret1")).isEqualTo("String(10)");
    }

    @Test
    void configToStringNeverShowsThePassword() {
        DbConfig c = DbConfig.builder("ds").url("jdbc:h2:mem:x;PASSWORD=pw123456").user("sa").password("pw123456").build();
        assertThat(c.toString()).doesNotContain("pw123456").contains("password=****");
        assertThat(DbMask.mask("echo pw123456")).isEqualTo("echo ****");
    }

    @Test
    void valuesMapToTextAndJson() {
        assertThat(DbValues.asString(new byte[] {1, 2, 3})).isEqualTo("AQID");
        assertThat(DbValues.asString(List.of(1, "a"))).isEqualTo("[1,\"a\"]");
        assertThat(DbValues.asString(Map.of("k", List.of(true)))).isEqualTo("{\"k\":[true]}");
        assertThat(DbValues.asString(new org.bson.Document("a", 1).append("b", new org.bson.Document("c", "d"))))
                .isEqualTo("{\"a\": 1, \"b\": {\"c\": \"d\"}}");
        org.bson.types.ObjectId oid = new org.bson.types.ObjectId();
        assertThat(DbValues.asString(oid)).isEqualTo(oid.toHexString());
        assertThat(DbValues.asString(null)).isNull();
        Map<String, Object> doc = new org.bson.Document("a", new org.bson.Document("b", List.of("x", "y")));
        assertThat(DbValues.path(doc, "a.b.1")).containsExactly("y");
        assertThat(DbValues.path(doc, "a.c")).isNull();
    }
}

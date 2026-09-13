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

import org.junit.jupiter.api.Test;

/** Δ184: statement classification that replaced {@code startsWith("select ")}. */
class SqlKindTest {

    @Test
    void queriesTheOldPrefixTestMissed() {
        assertThat(SqlKind.of("SELECT\n1")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("   select 1")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("-- pick one\n/* c */ select 1")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("(select 1) union (select 2)")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("with x as (select 1 as a) select a from x")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("WITH RECURSIVE r(n) AS (VALUES (1) UNION ALL SELECT n+1 FROM r WHERE n < 3) SELECT n FROM r")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("values (1),(2)")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("show tables")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("explain select 1")).isEqualTo(SqlKind.QUERY);
    }

    @Test
    void writeBehindWithIsNotAQuery() {
        assertThat(SqlKind.of("with d as (select id from t where old) delete from t where id in (select id from d)")).isEqualTo(SqlKind.DML);
        assertThat(SqlKind.of("WITH x AS (SELECT 1) INSERT INTO t SELECT * FROM x")).isEqualTo(SqlKind.DML);
    }

    @Test
    void writesDdlOtherAndEmpty() {
        assertThat(SqlKind.of("insert into t values (1)")).isEqualTo(SqlKind.DML);
        assertThat(SqlKind.of("update t set a=1")).isEqualTo(SqlKind.DML);
        assertThat(SqlKind.of(" delete from t")).isEqualTo(SqlKind.DML);
        assertThat(SqlKind.of("merge into t using s on (1=1) when matched then update set a=1")).isEqualTo(SqlKind.DML);
        assertThat(SqlKind.of("create table t(a int)")).isEqualTo(SqlKind.DDL);
        assertThat(SqlKind.of("truncate table t")).isEqualTo(SqlKind.DDL);
        assertThat(SqlKind.of("call proc()")).isEqualTo(SqlKind.OTHER);
        assertThat(SqlKind.of("selectx from t")).isEqualTo(SqlKind.OTHER);
        assertThat(SqlKind.of("  -- nothing\n /* at all */ ")).isEqualTo(SqlKind.EMPTY);
        assertThat(SqlKind.of(null)).isEqualTo(SqlKind.EMPTY);
    }

    @Test
    void keywordsInsideLiteralsDoNotCount() {
        assertThat(SqlKind.of("with x as (select 'delete' as w) select w from x")).isEqualTo(SqlKind.QUERY);
        assertThat(SqlKind.of("/* delete */ select 1")).isEqualTo(SqlKind.QUERY);
    }
}

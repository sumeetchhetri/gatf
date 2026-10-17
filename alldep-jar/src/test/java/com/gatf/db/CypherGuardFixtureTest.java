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

/** Δ213: the fixture-only Cypher check, next to the read-only one it leaves unchanged. */
class CypherGuardFixtureTest {

    @Test
    void fixtureStatementsPassAndStayRefusedOnTheReadPath() {
        for (String ok : new String[] {
                "UNWIND $rows AS r CREATE (n:`Person`) SET n = r",
                "MATCH (n:`Person`) WHERE n.`id` = $k0 DETACH DELETE n",
                "MERGE (n:`Person` {`id`: $k0}) SET n = $props",
                "MATCH (n:`Person`) DETACH DELETE n",
                "MATCH (a:P {id: 1}), (b:P {id: 2}) CREATE (a)-[:KNOWS]->(b)",
                "MATCH (n:P) DELETE n"}) {
            assertThat(CypherGuard.fixtureWriteReason(ok)).as(ok).isNull();
            assertThat(CypherGuard.writeReason(ok)).as(ok).isNotNull();
        }
    }

    @Test
    void fixturePathRefusesSchemaAdminProceduresAndMore() {
        String[][] refused = {
                {"CREATE INDEX FOR (n:P) ON (n.id)", "schema or admin"},
                {"CREATE CONSTRAINT c FOR (n:P) REQUIRE n.id IS UNIQUE", "schema or admin"},
                {"CREATE /* x */ DATABASE other", "schema or admin"},
                {"CREATE OR REPLACE DATABASE other", "schema or admin"},
                {"CREATE USER bob SET PASSWORD 'x'", "schema or admin"},
                {"DROP INDEX i", "DROP"},
                {"CALL db.labels()", "CALL"},
                {"MATCH (n) CALL { WITH n DETACH DELETE n }", "CALL"},
                {"CALL apoc.periodic.iterate('a', 'b', {})", "CALL"},
                {"LOAD CSV FROM 'file:///x' AS r CREATE (:P)", "LOAD"},
                {"MATCH (n) FOREACH (x IN [1] | CREATE (:P))", "FOREACH"},
                {"MATCH (n) REMOVE n.id", "REMOVE"},
                {"CREATE (:P); MATCH (n) DETACH DELETE n", "more than one statement"},
                {"STOP DATABASE neo4j", "administration"},
                {"MATCH (n) RETURN apoc.cypher.runFirstColumnSingle('MATCH (m) DETACH DELETE m', {})", "may write"},
                {"GRANT ROLE admin TO bob", "GRANT"}};
        for (String[] r : refused) assertThat(CypherGuard.fixtureWriteReason(r[0])).as(r[0]).isNotNull().containsIgnoringCase(r[1]);
    }

    @Test
    void unicodeSpacesDoNotHideTheWordAfterCreate() {
        for (String sp : new String[] {"\u00a0", "\u2007", "\u202f", "\u3000", "\u200b\u00a0"}) {
            assertThat(CypherGuard.fixtureWriteReason("CREATE" + sp + "INDEX idx FOR (n:L) ON (n.p)")).as(sp).contains("schema or admin");
            assertThat(CypherGuard.fixtureWriteReason("CREATE" + sp + "CONSTRAINT c FOR (n:L) REQUIRE n.p IS UNIQUE")).as(sp).isNotNull();
            assertThat(CypherGuard.fixtureWriteReason("USE system CREATE" + sp + "USER bob SET PASSWORD 'x'")).as(sp).isNotNull();
        }
        assertThat(CypherGuard.fixtureWriteReason("UNWIND $rows AS r CREATE\u00a0(n:`P`) SET n = r")).isNull();
    }

    @Test
    void readPathIsUnchanged() {
        assertThat(CypherGuard.writeReason("MATCH (n:P) WHERE n.set = 1 RETURN n {set: 1}")).isNull();
        assertThat(CypherGuard.writeReason("CREATE (n)")).contains("CREATE");
        assertThat(CypherGuard.writeReason("MERGE (n)")).contains("MERGE");
        assertThat(CypherGuard.writeReason("CALL db.labels()")).isNull();
    }
}

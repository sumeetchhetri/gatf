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

/** Δ200 R1: the Cypher read-only scanner and parameter finder. */
public class CypherGuardTest {

    @Test
    void readsPass() {
        for (String ok : new String[] {
                "MATCH (n:Person {name: $name}) RETURN n",
                "MATCH (n:Delete)-[:SET]->(m) WHERE n.set = 1 AND n.remove IS NULL RETURN m.create AS create_",
                "MATCH p=(start)-[*1..3]->(end) RETURN length(p)",
                "RETURN {set: 1, delete: 2} AS m",
                "MATCH (n) WHERE n.name = 'CREATE (x)' RETURN n // DELETE n",
                "MATCH (n) /* MERGE (m) */ RETURN `DETACH DELETE` AS x",
                "CALL db.labels() YIELD label RETURN label",
                "CALL { MATCH (n) RETURN n } RETURN count(*)",
                "WITH $list AS l UNWIND l AS x RETURN x;",
                "SHOW INDEXES"}) {
            assertThat(CypherGuard.writeReason(ok)).as(ok).isNull();
        }
    }

    @Test
    void writesAreRefused() {
        assertThat(CypherGuard.writeReason("CREATE (n:Person {name: 'x'})")).contains("CREATE");
        assertThat(CypherGuard.writeReason("MATCH (n) DETACH DELETE n")).contains("DETACH");
        assertThat(CypherGuard.writeReason("match (n) set n.x = 1 return n")).contains("SET");
        assertThat(CypherGuard.writeReason("MATCH (n) REMOVE n:Tag")).contains("REMOVE");
        assertThat(CypherGuard.writeReason("MERGE (n:A)")).contains("MERGE");
        assertThat(CypherGuard.writeReason("LOAD CSV FROM 'file:///etc/passwd' AS l RETURN l")).contains("LOAD");
        assertThat(CypherGuard.writeReason("MATCH (n) FOREACH (x IN [1] | SET n.y = x)")).contains("FOREACH");
        assertThat(CypherGuard.writeReason("CALL { MATCH (n) DELETE n } IN TRANSACTIONS")).contains("DELETE");
        assertThat(CypherGuard.writeReason("CALL apoc.cypher.runWrite('CREATE (n)', {})")).contains("apoc.cypher.runWrite");
        assertThat(CypherGuard.writeReason("CALL dbms.killQueries(['q'])")).contains("dbms.killQueries");
        assertThat(CypherGuard.writeReason("DROP INDEX x")).contains("DROP");
        assertThat(CypherGuard.writeReason("MATCH (n) RETURN n; MATCH (m) RETURN m")).contains("more than one");
        assertThat(CypherGuard.writeReason("  // nothing\n")).contains("empty");
        assertThat(CypherGuard.writeReason("MATCH (n) RETURN n /* unterminated DELETE")).isNull();
    }

    @Test
    void paramsSkipStringsAndComments() {
        assertThat(CypherGuard.params("MATCH (n {id: $id}) WHERE n.x = '$notParam' AND n.y = $`odd name` // $nope\nRETURN $id, $limit"))
                .containsExactly("id", "odd name", "limit");
        assertThat(CypherGuard.params("RETURN \"it\\\"s $x\" AS s, $0")).containsExactly("0");
    }

    @Test
    void adminCommandsGqlInsertAndApocWritesAreRefused() {
        for (String bad : new String[] {"INSERT (n:Person {name:'x'})", "STOP DATABASE neo4j", "start database neo4j",
                "USE system STOP DATABASE neo4j", "USE `system` START DATABASE x", "ENABLE SERVER 'x'",
                "DEALLOCATE DATABASES FROM SERVER 'x'", "REALLOCATE DATABASES", "DRYRUN REALLOCATE DATABASES",
                "RETURN apoc.cypher.runFirstColumnSingle('CREATE (n) RETURN n', {})", "CALL apoc.periodic.iterate('a','b',{})",
                "RETURN gds.graph.drop('g')", "MATCH (n) WITH n CALL db.createLabel('X') RETURN n"}) {
            assertThat(CypherGuard.writeReason(bad)).as(bad).isNotNull();
        }
        for (String ok : new String[] {"MATCH p=(start)-[*]->(stop) RETURN start, stop", "RETURN apoc.text.join(['a'], ',')",
                "RETURN date.truncate('day', date()) AS d", "MATCH (n) RETURN n.enable, n.start"}) {
            assertThat(CypherGuard.writeReason(ok)).as(ok).isNull();
        }
    }
}

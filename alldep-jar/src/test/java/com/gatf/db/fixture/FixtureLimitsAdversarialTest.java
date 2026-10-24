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
import static org.assertj.core.api.Assertions.assertThatCode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.db.DbConfig;
import com.gatf.db.HttpDbProvider;
import com.gatf.db.Neo4jDbProvider;

/** Δ219 blind-verifier round: adversarial relationship cases (parallel relationships, two tracked labels, restore by end label). */
class FixtureLimitsAdversarialTest {

    static final ObjectMapper JSON = new ObjectMapper();

    /** A tiny graph: nodes keyed by "id", each with a label set; relationships in creation order. */
    static final class Graph implements HttpDbProvider.Transport {
        final List<Map<String, Object>> nodes = new ArrayList<>();   // {labels:Set, props:Map}
        final List<Object[]> rels = new ArrayList<>();               // {startNode, type, endNode, props}

        Map<String, Object> node(int id, String... labels) {
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("labels", new LinkedHashSet<>(List.of(labels)));
            n.put("props", new LinkedHashMap<>(Map.of("id", id)));
            nodes.add(n);
            return n;
        }

        @SuppressWarnings("unchecked")
        static boolean has(Map<String, Object> n, String l) { return ((Set<String>) n.get("labels")).contains(l); }
        @SuppressWarnings("unchecked")
        static Map<String, Object> props(Map<String, Object> n) { return (Map<String, Object>) n.get("props"); }
        static int id(Map<String, Object> n) { return ((Number) props(n).get("id")).intValue(); }

        Map<String, Object> find(String label, int id) {
            for (Map<String, Object> n : nodes) if (has(n, label) && id(n) == id) return n;
            return null;
        }

        void rel(Map<String, Object> a, String type, Map<String, Object> b, Map<String, Object> props) {
            rels.add(new Object[] {a, type, b, new LinkedHashMap<>(props)});
        }

        static final Pattern RELREAD = Pattern.compile("MATCH \\(a:`(\\w+)`\\)-\\[r\\]->\\(b\\) WHERE (.*) RETURN.*");
        static final Pattern RELMATCH = Pattern.compile("MATCH \\(a:`(\\w+)`\\)-\\[r:`(\\w+)`\\]->\\(b:`(\\w+)`\\) WHERE a.`id` = \\$k0 AND b.`id` = \\$k1.*");
        static final Pattern RELCREATE = Pattern.compile("MATCH \\(a:`(\\w+)`\\) WHERE a.`id` = \\$k0 MATCH \\(b:`(\\w+)`\\) WHERE b.`id` = \\$k1 CREATE \\(a\\)-\\[r:`(\\w+)`\\]->\\(b\\) SET r = \\$props");

        @Override
        @SuppressWarnings("unchecked")
        public HttpDbProvider.Response send(HttpDbProvider.Request r) {
            try {
                JsonNode st = JSON.readTree(r.bodyText()).at("/statements/0");
                String c = st.get("statement").asText();
                Map<String, Object> ps = st.has("parameters") ? JSON.convertValue(st.get("parameters"), Map.class) : Map.of();
                List<Object> rows = new ArrayList<>();
                List<String> cols = List.of();
                Matcher m;
                if ((m = RELREAD.matcher(c)).matches()) {
                    cols = List.of("a", "t", "p", "bl", "b");
                    List<String> ends = new ArrayList<>();
                    Matcher e = Pattern.compile("b:`(\\w+)`").matcher(m.group(2));
                    while (e.find()) ends.add(e.group(1));
                    List<String> notA = new ArrayList<>();
                    Matcher na = Pattern.compile("NOT a:`(\\w+)`").matcher(m.group(2));
                    while (na.find()) notA.add(na.group(1));
                    for (Object[] x : rels) {
                        Map<String, Object> a = (Map<String, Object>) x[0], b = (Map<String, Object>) x[2];
                        if (!has(a, m.group(1)) || ends.stream().noneMatch(l -> has(b, l)) || notA.stream().anyMatch(l -> has(a, l))) continue;
                        rows.add(List.of(props(a), x[1], x[3], new ArrayList<>((Set<String>) b.get("labels")), props(b)));
                    }
                } else if (c.startsWith("MATCH (n:`") && c.contains("RETURN properties(n)")) {
                    cols = List.of("n");
                    String l = c.substring(10, c.indexOf('`', 10));
                    for (Map<String, Object> n : nodes) if (has(n, l)) rows.add(List.of(props(n)));
                } else if ((m = RELCREATE.matcher(c)).matches()) {
                    Map<String, Object> a = find(m.group(1), ((Number) ps.get("k0")).intValue());
                    Map<String, Object> b = find(m.group(2), ((Number) ps.get("k1")).intValue());
                    if (a != null && b != null) rel(a, m.group(3), b, (Map<String, Object>) ps.get("props"));
                } else if ((m = RELMATCH.matcher(c)).matches()) {
                    int ka = ((Number) ps.get("k0")).intValue(), kb = ((Number) ps.get("k1")).intValue();
                    boolean del = c.endsWith("DELETE r");
                    for (Iterator<Object[]> it = rels.iterator(); it.hasNext();) {
                        Object[] x = it.next();
                        Map<String, Object> a = (Map<String, Object>) x[0], b = (Map<String, Object>) x[2];
                        if (!has(a, m.group(1)) || id(a) != ka || !x[1].equals(m.group(2)) || !has(b, m.group(3)) || id(b) != kb) continue;
                        if (del && !x[3].equals(ps.get("props"))) continue;
                        if (del) it.remove(); else x[3] = new LinkedHashMap<>((Map<String, Object>) ps.get("props"));
                        break;   // LIMIT 1: the first match
                    }
                } else if (c.startsWith("UNWIND")) {
                    String l = c.substring(c.indexOf("(n:`") + 4, c.indexOf("`)"));
                    for (Object row : (List<Object>) ps.get("rows")) node(((Number) ((Map<String, Object>) row).get("id")).intValue(), l);
                } else if (c.contains("DETACH DELETE n")) {
                    String l = c.substring(10, c.indexOf('`', 10));
                    Map<String, Object> n = find(l, ((Number) ps.get("k0")).intValue());
                    nodes.remove(n);
                    rels.removeIf(x -> x[0] == n || x[2] == n);
                } else {
                    throw new IllegalStateException("fake graph: unexpected " + c);
                }
                StringBuilder data = new StringBuilder();
                for (Object row : rows) data.append(data.length() > 0 ? "," : "").append("{\"row\":").append(JSON.writeValueAsString(row)).append('}');
                String body = "{\"results\":[{\"columns\":" + JSON.writeValueAsString(cols) + ",\"data\":[" + data + "],\"stats\":{}}],\"errors\":[]}";
                return new HttpDbProvider.Response(200, Map.of(), body.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        List<String> relText() {
            List<String> out = new ArrayList<>();
            for (Object[] x : rels) out.add(id((Map<String, Object>) x[0]) + "-" + x[1] + x[3] + "->" + id((Map<String, Object>) x[2]));
            return out;
        }
    }

    static DbFixtures fixtures(Graph g) {
        Neo4jDbProvider p = new Neo4jDbProvider(g);
        p.open(DbConfig.builder("g").url("http://store:7474").option("allowWrites", "true").build());
        return new DbFixtures(p, "g", true, null, false);
    }

    /** Two parallel KNOWS 1->2 ({w:1}, {w:2}); the test changes the second one's property; restore should put {w:2} back. */
    @Test
    void parallelRelationshipPropertyChangeIsRestored() {
        Graph g = new Graph();
        Map<String, Object> a = g.node(1, "Person");
        Map<String, Object> b = g.node(2, "Person");
        g.rel(a, "KNOWS", b, Map.of("w", 1));
        g.rel(a, "KNOWS", b, Map.of("w", 2));
        DbFixtures f = fixtures(g);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("g.json", "{\"Person\": [{\"id\": 3}]}", null), TableSpec.parseList("Person(id)"));
        ((Map<String, Object>) g.rels.get(1)[3]).put("w", 3);
        assertThatCode(() -> f.teardown(st)).doesNotThrowAnyException();
        assertThat(g.relText()).containsExactlyInAnyOrder("1-KNOWS{w=1}->2", "1-KNOWS{w=2}->2");
    }

    /** A node carrying two tracked keyed labels: its relationship is tracked twice and re-created twice. */
    @Test
    void relationshipOfANodeWithTwoTrackedLabelsIsRestoredOnce() {
        Graph g = new Graph();
        Map<String, Object> a = g.node(1, "Person", "Employee");
        Map<String, Object> b = g.node(2, "Person");
        g.rel(a, "KNOWS", b, Map.of());
        DbFixtures f = fixtures(g);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("g.json", "{\"Person\": [{\"id\": 3}]}", null), TableSpec.parseList("Person(id),Employee(id)"));
        g.rels.clear();   // the test removes the relationship
        assertThatCode(() -> f.teardown(st)).doesNotThrowAnyException();
        assertThat(g.relText()).containsExactly("1-KNOWS{}->2");
    }

    /** Restoring only the end label (Company) loses the Person->Company relationship its deleted node had. */
    @Test
    void restoringTheEndLabelBringsBackIncomingRelationships() {
        Graph g = new Graph();
        Map<String, Object> a = g.node(1, "Person");
        Map<String, Object> c = g.node(7, "Company");
        g.rel(a, "WORKS_AT", c, Map.of());
        DbFixtures f = fixtures(g);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("g.json", "{\"Person\": [{\"id\": 3}], \"Company\": [{\"id\": 8}]}", null),
                TableSpec.parseList("Person(id),Company(id)"));
        g.nodes.remove(c);   // DETACH DELETE of the company
        g.rels.clear();
        f.restore(st, TableSpec.parseList("Company"));
        assertThat(g.relText()).containsExactly("1-WORKS_AT{}->7");
    }
}

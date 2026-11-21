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
package com.gatf.rerun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Δ235: a --last-failed run's results merged into the earlier report. */
class RerunReportTest {

    static final ObjectMapper OM = new ObjectMapper();

    static JsonNode earlier() throws Exception {
        return OM.readTree(Paths.get(RerunReportTest.class.getResource("/rerun/results-mixed.json").toURI()).toFile());
    }

    static String row(String suite, String name, String status) {
        return "{\"suite\": \"" + suite + "\", \"name\": \"" + name + "\", \"status\": \"" + status + "\", \"softFailures\": 0}";
    }

    static JsonNode rerun(String... rows) throws Exception {
        return OM.readTree("{\"dir\": \"/p/out\", \"summary\": {\"total\": " + rows.length + ", \"passed\": 0, \"failed\": 0, \"degraded\": 0, \"flaky\": 0,"
                + " \"skipped\": 0, \"softFailures\": 0, \"durationMs\": 50, \"workers\": 1, \"shard\": null}, \"tests\": [" + String.join(",", rows) + "]}");
    }

    static JsonNode find(JsonNode merged, String suite, String name) {
        for (JsonNode t : merged.path("tests")) if (t.path("suite").asText().equals(suite) && t.path("name").asText().equals(name)) return t;
        return null;
    }

    @Test
    void reRunTestsReplaceTheirEarlierEntryInPlaceAndAreMarked() throws Exception {
        ObjectNode m = RerunReport.merge(earlier(), rerun(row("users.xml", "Get user", "passed"), row("orders.xml", "List (page 2)", "failed")),
                Collections.<String, RerunScope.Plan>emptyMap(), "out/gatf-results.json");
        assertEquals(11, m.path("tests").size());
        JsonNode gu = m.path("tests").get(1);
        assertEquals("Get user", gu.path("name").asText());
        assertEquals("passed", gu.path("status").asText());
        assertTrue(gu.path("rerun").asBoolean());
        assertFalse(m.path("tests").get(0).has("rerun"), "not re-run: kept and unmarked");
        JsonNode s = m.path("summary");
        assertEquals(11, s.path("total").asInt());
        assertEquals(4, s.path("passed").asInt());
        assertEquals(3, s.path("failed").asInt());     // List (page 2), shop.sel and its cart row
        assertEquals(1, s.path("degraded").asInt());   // the counter the report already had keeps its name
        assertFalse(s.has("warned"));
        assertEquals(50, s.path("durationMs").asInt());
        assertEquals("out/gatf-results.json", s.path("rerun").path("from").asText());
        assertEquals(2, s.path("rerun").path("tests").asInt());
        assertTrue(s.path("rerun").path("merged").asBoolean());
    }

    @Test
    void aSubtestSkippedByThePlanKeepsItsEarlierResult() throws Exception {
        RerunScope.Plan p = RerunScope.plan(Arrays.asList("beforeEach", "{", "}", "subtest \"search\"", "{", "}", "subtest \"cart\"", "{", "}",
                "subtest \"checkout\"", "{", "}"), new LinkedHashSet<String>(Arrays.asList("cart (1)", "checkout")), true);
        Map<String, RerunScope.Plan> plans = new LinkedHashMap<String, RerunScope.Plan>();
        plans.put("ui/shop.sel", p);
        ObjectNode m = RerunReport.merge(earlier(), rerun(row("ui/shop.sel", "[chrome]", "passed"), row("ui/shop.sel", "[chrome] search (1)", "skipped"),
                row("ui/shop.sel", "[chrome] cart (1)", "passed"), row("ui/shop.sel", "[chrome] checkout (1)", "passed")), plans, "r.json");
        JsonNode search = find(m, "ui/shop.sel", "[chrome] search (1)");
        assertEquals("passed", search.path("status").asText(), "the earlier pass stands");
        assertFalse(search.has("rerun"));
        assertTrue(find(m, "ui/shop.sel", "[chrome] cart (1)").path("rerun").asBoolean());
        assertTrue(find(m, "ui/shop.sel", "[chrome]").path("rerun").asBoolean());
        // the earlier "checkout" (never reached) row stays; the re-run reached it as "checkout (1)": appended, marked
        assertEquals("skipped", find(m, "ui/shop.sel", "[chrome] checkout").path("status").asText());
        assertTrue(find(m, "ui/shop.sel", "[chrome] checkout (1)").path("rerun").asBoolean());
        assertEquals(12, m.path("tests").size());
        assertEquals(3, m.path("summary").path("rerun").path("tests").asInt());
    }

    @Test
    void withoutAnEarlierJsonEveryTestIsMarked() throws Exception {
        ObjectNode m = RerunReport.merge(null, rerun(row("a.xml", "x", "passed"), row("a.xml", "y", "failed")), null, "gatf-junit.xml");
        assertEquals(2, m.path("tests").size());
        for (JsonNode t : m.path("tests")) assertTrue(t.path("rerun").asBoolean());
        assertEquals(1, m.path("summary").path("failed").asInt());
        assertFalse(m.path("summary").path("rerun").path("merged").asBoolean());
    }

    @Test
    void aRerunMarkFromAnOlderMergeIsDroppedWhenTheTestDidNotRunAgain() throws Exception {
        ObjectNode older = (ObjectNode) OM.readTree("{\"summary\": {}, \"tests\": [" + row("a.xml", "x", "passed").replace("}", ", \"rerun\": true}")
                + "," + row("a.xml", "y", "failed") + "]}");
        ObjectNode m = RerunReport.merge(older, rerun(row("a.xml", "y", "passed")), null, "r.json");
        assertFalse(find(m, "a.xml", "x").has("rerun"));
        assertTrue(find(m, "a.xml", "y").path("rerun").asBoolean());
        assertEquals(2, m.path("summary").path("passed").asInt());
        assertEquals(0, m.path("summary").path("failed").asInt());
    }

    @Test
    void warnedAndDegradedRowsCountTogetherAcrossTheRename() throws Exception {
        ObjectNode older = (ObjectNode) OM.readTree("{\"summary\": {}, \"tests\": [" + row("a.sel", "[chrome]", "degraded") + "," + row("b.sel", "[chrome]", "failed") + "]}");
        ObjectNode m = RerunReport.merge(older, OM.readTree("{\"summary\": {\"warned\": 0}, \"tests\": [" + row("b.sel", "[chrome]", "warned") + "]}"), null, "r.json");
        assertEquals(2, m.path("summary").path("warned").asInt());
        assertEquals(0, m.path("summary").path("failed").asInt());
        ObjectNode d = RerunReport.merge(older, rerun(row("b.sel", "[chrome]", "warned")), null, "r.json");
        assertEquals(2, d.path("summary").path("degraded").asInt(), "a pre-rename summary keeps its counter name");
    }

    @Test
    void newTestsAreAppendedInRunOrder() throws Exception {
        ObjectNode m = RerunReport.merge(earlier(), rerun(row("users.xml", "Login", "passed"), row("users.xml", "Get user", "passed")), null, "r.json");
        List<String> names = new ArrayList<String>();
        for (JsonNode t : m.path("tests")) names.add(t.path("name").asText());
        assertEquals("Login", names.get(names.size() - 1));
        assertEquals(12, names.size());
        assertTrue(find(m, "users.xml", "Login").path("rerun").asBoolean());
    }
}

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

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ235: the report of a {@code --last-failed} run, merged into the earlier one, so {@code gatf-results.json} still
 * lists the whole suite:
 * <ul>
 *  <li>a test the re-run ran replaces the earlier entry, marked {@code "rerun": true};</li>
 *  <li>a subtest the re-run skipped because it was not selected ({@link RerunScope}) keeps its earlier entry;</li>
 *  <li>a test the earlier report did not have (a new dependency, a renamed case) is appended, marked;</li>
 *  <li>every other earlier test is kept as it was.</li>
 * </ul>
 * The summary counts are recomputed over the merged tests; {@code summary.rerun} says where the earlier report came
 * from and how many tests ran again. Without an earlier JSON (the selection came from a JUnit file) every test of the
 * re-run is marked and nothing else changes. Pure.
 */
public final class RerunReport {

    /** Status counters that the summary holds (whichever of them it has, plus failed/passed/skipped/flaky). */
    static final List<String> COUNTED = Arrays.asList("passed", "failed", "warned", "degraded", "flaky", "skipped", "timedOut");

    private RerunReport() {}

    /**
     * @param earlier the earlier {@code gatf-results.json} (null: mark only)
     * @param rerun   this run's {@code gatf-results.json}
     * @param plans   the subtest plans of this run by script path ({@link RerunScope#plansByScript()})
     * @param source  where the earlier report was read from
     */
    public static ObjectNode merge(JsonNode earlier, JsonNode rerun, Map<String, RerunScope.Plan> plans, String source) {
        ObjectNode out = rerun != null && rerun.isObject() ? ((ObjectNode) rerun).deepCopy() : JsonNodeFactory.instance.objectNode();
        ArrayNode now = out.path("tests").isArray() ? (ArrayNode) out.get("tests") : out.putArray("tests");
        Map<String, ObjectNode> fresh = new LinkedHashMap<String, ObjectNode>();
        int ran = 0;
        for (JsonNode t : now) {
            if (!t.isObject()) continue;
            ObjectNode o = (ObjectNode) t;
            if (skipped(o, plans)) {
                fresh.put(key(o), null);   // not selected: the earlier result stands (or the skip row, if there is none)
                continue;
            }
            o.put("rerun", true);
            fresh.put(key(o), o);
            ran++;
        }
        ArrayNode merged = JsonNodeFactory.instance.arrayNode();
        Set<String> used = new LinkedHashSet<String>();
        if (earlier != null && earlier.path("tests").isArray()) {
            for (JsonNode t : earlier.path("tests")) {
                if (!t.isObject()) continue;
                String k = key(t);
                ObjectNode r = fresh.get(k);
                if (r != null) {
                    if (used.add(k)) merged.add(r);   // the re-run's result, in the earlier position
                    continue;
                }
                ObjectNode keep = ((ObjectNode) t).deepCopy();   // not re-run (or skipped by the plan): the earlier result
                keep.remove("rerun");
                merged.add(keep);
                used.add(k);
            }
        }
        for (JsonNode t : now) {
            if (!t.isObject()) continue;
            String k = key(t);
            if (!used.add(k)) continue;
            merged.add(t);   // new since the earlier report (marked), or a plan skip with no earlier entry (unmarked)
        }
        out.set("tests", merged);
        ObjectNode sum = out.path("summary").isObject() ? (ObjectNode) out.get("summary") : out.putObject("summary");
        recount(sum, merged);
        ObjectNode rr = sum.putObject("rerun");
        rr.put("from", source);
        rr.put("tests", ran);
        rr.put("merged", earlier != null && earlier.path("tests").isArray());
        return out;
    }

    static String key(JsonNode t) {
        return t.path("suite").asText("").replace('\\', '/') + '\u0000' + t.path("name").asText("");
    }

    /** A UI row the re-run skipped only because its subtest was not selected. */
    static boolean skipped(JsonNode t, Map<String, RerunScope.Plan> plans) {
        if (plans == null || plans.isEmpty() || !"skipped".equals(t.path("status").asText(""))) return false;
        RerunScope.Plan p = plans.get(t.path("suite").asText("").replace('\\', '/'));
        String sub = FailedSelection.subtestOf(t.path("name").asText(""));
        return p != null && sub != null && RerunScope.skippedByPlan(p, sub);
    }

    static void recount(ObjectNode sum, ArrayNode tests) {
        Map<String, Integer> c = new LinkedHashMap<String, Integer>();
        int soft = 0;
        for (JsonNode t : tests) {
            String st = t.path("status").asText("");
            if (st.equalsIgnoreCase("degraded") || st.equalsIgnoreCase("warned")) st = "warned";   // either side of the Δ234 rename
            c.merge(st, 1, Integer::sum);
            soft += t.path("softFailures").asInt(0);
        }
        if (sum.has("degraded")) c.put("degraded", c.getOrDefault("warned", 0));   // the summary keeps its own spelling
        sum.put("total", tests.size());
        for (String k : COUNTED) {
            if (sum.has(k) || k.equals("passed") || k.equals("failed") || k.equals("skipped") || k.equals("flaky")) {
                sum.put(k, c.getOrDefault(k, 0));
            }
        }
        if (sum.has("softFailures")) sum.put("softFailures", soft);
    }
}

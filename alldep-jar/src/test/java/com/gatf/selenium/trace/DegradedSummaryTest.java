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
package com.gatf.selenium.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ221: the coordinator's degraded map across distributed nodes, and its one line (the SPA's degradedLine). */
class DegradedSummaryTest {

    @Test
    void nodeFeaturesAreTaggedAndMergedWithTheCoordinators() {
        Map<String, Map<String, String>> nodes = new LinkedHashMap<>();
        nodes.put("node-2", Map.of("CPU_PROFILE", "Profiler.start: method not found"));
        nodes.put("node-1", Map.of("ROUTE", "Fetch.enable: method not found", "CPU_PROFILE", "Profiler.start: gone"));
        Map<String, String> m = DegradedSummary.merge(Map.of("COVERAGE", "Profiler.startPreciseCoverage: method not found"), nodes);
        assertThat(m).containsExactly(
                Map.entry("COVERAGE", "Profiler.startPreciseCoverage: method not found"),
                Map.entry("CPU_PROFILE@node-1", "Profiler.start: gone"),
                Map.entry("CPU_PROFILE@node-2", "Profiler.start: method not found"),
                Map.entry("ROUTE@node-1", "Fetch.enable: method not found"));
        assertThat(DegradedSummary.merge(null, null)).isEmpty();
        assertThat(DegradedSummary.line(DegradedSummary.merge(Map.of(), Map.of("n", Map.of())))).isNull();
    }

    @Test
    void lineMatchesTheSpa() {
        // the same fixture and line as frontend/src/trace/degraded.test.ts ("Δ221: a node feature ...")
        Map<String, String> d = new LinkedHashMap<>();
        d.put("CPU_PROFILE@node-2", "Profiler.start: method not found");
        d.put("COVERAGE", "Profiler.startPreciseCoverage: method not found");
        d.put("ROUTE@node-1", "Fetch.enable: method not found");
        assertThat(DegradedSummary.line(d)).isEqualTo(
                "CDP features off in this run: Trace: JS + CSS coverage (Profiler.startPreciseCoverage: method not found); "
                        + "Trace: CPU profile on node-2 (Profiler.start: method not found); route network mocking on node-1 (Fetch.enable: method not found)");
        // and the Δ216 fixture of the same test file
        Map<String, String> old = new LinkedHashMap<>();
        old.put("NEW_THING", "X.y: method not found");
        old.put("CPU_PROFILE", "Profiler.start: method not found");
        old.put("NETWORK", "Network.requestWillBeSent: changed shape (no object 'request')");
        assertThat(DegradedSummary.line(old)).isEqualTo("CDP features off in this run: Trace: CPU profile (Profiler.start: method not found); "
                + "Trace: network (HAR) (Network.requestWillBeSent: changed shape (no object 'request')); NEW_THING (X.y: method not found)");
        assertThat(DegradedSummary.line(Map.of())).isNull();
        assertThat(DegradedSummary.line(null)).isNull();
    }

    @Test
    void aNodesMapIsUntrusted() {
        Map<Object, Object> raw = new LinkedHashMap<>();
        raw.put("CPU_PROFILE", "Profiler.start: a\nb\u0007c");
        raw.put("<script>", "x");
        raw.put("lower", "x");
        raw.put("NETWORK", 42);
        raw.put(7, "x");
        raw.put("METRICS", "y".repeat(1000));
        Map<String, String> c = DegradedSummary.clean(raw);
        assertThat(c.keySet()).containsExactly("CPU_PROFILE", "METRICS");
        assertThat(c.get("CPU_PROFILE")).isEqualTo("Profiler.start: a b c");
        assertThat(c.get("METRICS")).hasSize(DegradedSummary.MAX_NOTE + 1).endsWith("…");
        Map<Object, Object> many = new LinkedHashMap<>();
        for (int i = 0; i < 500; i++) many.put("F" + i, "m: w");
        assertThat(DegradedSummary.clean(many)).hasSize(DegradedSummary.MAX_PER_NODE);
        // a node name can't break the key or the line
        Map<String, Map<String, String>> nodes = Map.of("evil<b>@x y", Map.of("ROUTE", "Fetch.enable: w"));
        assertThat(DegradedSummary.merge(null, nodes)).containsOnlyKeys("ROUTE@evil_b__x_y");
        assertThat(DegradedSummary.node("  ")).isEqualTo("node");
    }
}

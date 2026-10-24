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
package com.gatf.executor.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Δ217: Jackson 1.x (org.codehaus.jackson) is gone. Every sample config in sample-project is read and written back
 * with the mappers GATF uses for configs, reports and the API (WorkflowContextHandler.OM / XOM), and the output must
 * be byte-identical (so field order too) to goldens generated on the base before the change.
 * <p>Regenerate (only for an intended change, on the base first): {@code -Dgatf.jsonroundtrip.update=true}.
 */
class JsonRoundTripGoldenTest {

    static final Path SAMPLES = Paths.get("..", "sample-project");
    static final Path GOLDEN = Paths.get("src", "test", "resources", "json-roundtrip");

    /** Jackson's pretty printer uses the platform line separator; goldens are LF. */
    static String lf(String s) {
        return s.replace("\r\n", "\n");
    }

    /** Skips run output and installed packages if someone ran the samples in place. */
    static boolean notGenerated(Path p) {
        for (Path seg : SAMPLES.relativize(p)) {
            String n = seg.toString();
            if (n.equals("out") || n.equals("node_modules") || n.equals("logs")) {
                return false;
            }
        }
        return true;
    }

    @Test
    void jackson1IsNotOnTheClasspath() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.codehaus.jackson.map.ObjectMapper"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.codehaus.jackson.JsonFactory"));
    }

    @Test
    void sampleConfigsRoundTripByteIdentically() throws Exception {
        TreeMap<String, String> outs = new TreeMap<>();
        try (Stream<Path> s = Files.walk(SAMPLES)) {
            List<Path> files = new ArrayList<>(s.filter(Files::isRegularFile)
                    .filter(JsonRoundTripGoldenTest::notGenerated)
                    .filter(p -> p.getFileName().toString().endsWith(".json") || p.getFileName().toString().matches("gatf-config.*\\.xml"))
                    .sorted().toList());
            for (Path f : files) {
                String rel = SAMPLES.relativize(f).toString().replace('\\', '/');
                String key = rel.replace('/', '_');
                String name = f.getFileName().toString();
                if (name.matches("gatf-config.*\\.json")) {
                    GatfExecutorConfig c = WorkflowContextHandler.OM.readValue(f.toFile(), GatfExecutorConfig.class);
                    outs.put(key + ".typed.json", WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter().writeValueAsString(c));
                    outs.put(key + ".typed.xml", WorkflowContextHandler.XOM.writeValueAsString(c));
                } else if (name.endsWith(".xml")) {
                    GatfExecutorConfig c = WorkflowContextHandler.XOM.readValue(f.toFile(), GatfExecutorConfig.class);
                    outs.put(key + ".typed.json", WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter().writeValueAsString(c));
                    outs.put(key + ".typed.xml", WorkflowContextHandler.XOM.writeValueAsString(c));
                } else {
                    JsonNode n = WorkflowContextHandler.OM.readTree(f.toFile());
                    outs.put(key + ".tree.json", WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter().writeValueAsString(n));
                }
            }
        }
        assertTrue(outs.size() >= 50, "found " + outs.size() + " outputs; sample-project moved?");
        if (Boolean.getBoolean("gatf.jsonroundtrip.update")) {
            Files.createDirectories(GOLDEN);
            for (var e : outs.entrySet()) {
                Files.writeString(GOLDEN.resolve(e.getKey()), lf(e.getValue()), StandardCharsets.UTF_8);
            }
            return;
        }
        List<String> diffs = new ArrayList<>();
        for (var e : outs.entrySet()) {
            Path g = GOLDEN.resolve(e.getKey());
            if (!Files.exists(g)) {
                diffs.add("no golden: " + e.getKey());
            } else if (!lf(Files.readString(g, StandardCharsets.UTF_8)).equals(lf(e.getValue()))) {
                diffs.add("differs: " + e.getKey());
            }
        }
        try (Stream<Path> s = Files.list(GOLDEN)) {
            s.map(p -> p.getFileName().toString()).filter(n -> !outs.containsKey(n)).forEach(n -> diffs.add("stale golden: " + n));
        }
        assertEquals(List.of(), diffs);
    }
}

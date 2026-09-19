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
package com.gatf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Δ186 feature-matrix gate. Compiles tools/feature-matrix/FeatureMatrix.java in-process and runs its check: every
 * feature (seleasy command, CLI command and flag, config field, REST endpoint, SPA route, importer, exporter, plugin,
 * and any feature a card declares in its map.d fragment) has a test reference or is on the allowlist, which may only
 * shrink; every test reference resolves to a test file; docs/reference/feature-matrix.md is current. Then it checks the
 * source-read inventory against the runtime registries.
 */
class FeatureMatrixDriftTest {

    static final Path REPO = Paths.get(System.getProperty("user.dir")).getFileName().toString().equals("alldep-jar")
            ? Paths.get("..").toAbsolutePath().normalize() : Paths.get(".").toAbsolutePath().normalize();
    static final String COMMANDS = "docs/seleasy/commands.json";
    static final String PROBE = "driftprobecmd";
    static final String PROBE_ID = "command:" + PROBE;
    static Class<?> gen;

    @BeforeAll
    static void compileGenerator() throws Exception {
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        assertTrue(jc != null, "FeatureMatrixDriftTest needs a JDK (javax.tools)");
        Path out = Paths.get("target", "feature-matrix-classes").toAbsolutePath();
        Files.createDirectories(out);
        int rc = jc.run(null, null, null, "-d", out.toString(), "-proc:none", REPO.resolve("tools/feature-matrix/FeatureMatrix.java").toString());
        assertEquals(0, rc, "tools/feature-matrix/FeatureMatrix.java does not compile");
        @SuppressWarnings("resource")
        URLClassLoader cl = new URLClassLoader(new URL[] { out.toUri().toURL() }, FeatureMatrixDriftTest.class.getClassLoader());
        gen = cl.loadClass("FeatureMatrix");
    }

    @SuppressWarnings("unchecked")
    static List<String> check(Map<String, String> overrides) throws Exception {
        return (List<String>) gen.getMethod("check", Path.class, Map.class).invoke(null, REPO, overrides);
    }

    @SuppressWarnings("unchecked")
    static Map<String, String> inventory() throws Exception {
        return (Map<String, String>) gen.getMethod("inventory", Path.class, Map.class).invoke(null, REPO, Map.of());
    }

    static String read(String rel) throws Exception {
        return new String(Files.readAllBytes(REPO.resolve(rel)), StandardCharsets.UTF_8);
    }

    /** commands.json with one more keyword, as gen-commands would write it for a new Command branch. */
    static String commandsWithProbe() throws Exception {
        String src = read(COMMANDS);
        String anchor = "\"commands\": [";
        assertTrue(src.contains(anchor), "commands.json changed shape; update this test");
        return src.replace(anchor, anchor + "\n    {\"keyword\": \"" + PROBE + "\", \"match\": \"prefix\", \"requiresArg\": false, \"canBeBare\": true, \"class\": \"ProbeCommand\"},");
    }

    static List<String> notPage(List<String> problems) {
        return problems.stream().filter(p -> !p.startsWith("docs/reference/feature-matrix.md")).collect(Collectors.toList());
    }

    // ------------------------------------------------------------------------------------------------ the gate

    @Test
    void matrixIsGreen() throws Exception {
        List<String> problems = check(Map.of());
        if (!problems.isEmpty()) fail("feature matrix (java tools/feature-matrix/FeatureMatrix.java check):\n  " + String.join("\n  ", problems));
    }

    @Test
    void newCommandWithNoTestFails() throws Exception {
        List<String> p = check(Map.of(COMMANDS, commandsWithProbe()));
        assertTrue(p.stream().anyMatch(x -> x.startsWith(PROBE_ID + ": no test reference")), "a new command with no test must fail: " + p);
        assertTrue(p.stream().anyMatch(x -> x.startsWith("docs/reference/feature-matrix.md: out of date")), "and the page is stale: " + p);
    }

    @Test
    void newCommandMappedInAFragmentPasses() throws Exception {
        Map<String, String> o = new HashMap<>();
        o.put(COMMANDS, commandsWithProbe());
        o.put("tools/feature-matrix/map.d/999.json", "{\"features\":[{\"id\":\"" + PROBE + "\",\"kind\":\"seleasy-command\",\"tests\":[\"CommandTest\"]}]}");
        List<String> p = notPage(check(o));
        assertTrue(p.isEmpty(), "a fragment row (bare id + kind alias + test class name) maps the new command: " + p);
    }

    @Test
    void allowlistingANewFeatureFails() throws Exception {
        Map<String, String> o = new HashMap<>();
        o.put(COMMANDS, commandsWithProbe());
        String al = read("tools/feature-matrix/allowlist.json");
        o.put("tools/feature-matrix/allowlist.json", al.replace("\"gaps\": [", "\"gaps\": [\n    \"" + PROBE_ID + "\","));
        List<String> p = notPage(check(o));
        assertTrue(p.stream().anyMatch(x -> x.contains("ceiling")), "the allowlist may not grow: " + p);
        assertTrue(p.stream().anyMatch(x -> x.contains(PROBE_ID + " was not a gap on the \u0394186 seed day")), p.toString());
    }

    /** Closing one gap must not free a slot for a new untested feature (the size alone would allow the swap). */
    @Test
    void swappingAClosedGapForANewFeatureFails() throws Exception {
        String al = read("tools/feature-matrix/allowlist.json");
        String gap = gaps().iterator().next();
        Map<String, String> o = new HashMap<>();
        o.put(COMMANDS, commandsWithProbe());
        o.put("tools/feature-matrix/map.d/999.json", "{\"features\":[{\"id\":\"" + gap + "\",\"tests\":[\"FeatureMatrixDriftTest\"]}]}");
        o.put("tools/feature-matrix/allowlist.json", al.replace("\"" + gap + "\"", "\"" + PROBE_ID + "\""));
        List<String> p = notPage(check(o));
        assertFalse(p.stream().anyMatch(x -> x.contains("ceiling")), "same size: " + p);
        assertTrue(p.stream().anyMatch(x -> x.contains(PROBE_ID + " was not a gap on the \u0394186 seed day")), "the swap must fail: " + p);
    }

    @Test
    void editedSeedFails() throws Exception {
        String seed = read("tools/feature-matrix/allowlist-seed.txt");
        List<String> p = notPage(check(Map.of("tools/feature-matrix/allowlist-seed.txt", seed + PROBE_ID + "\n")));
        assertTrue(p.stream().anyMatch(x -> x.startsWith("tools/feature-matrix/allowlist-seed.txt: changed")), p.toString());
    }

    @Test
    void mappedFeatureLeftOnTheAllowlistFails() throws Exception {
        String al = read("tools/feature-matrix/allowlist.json");
        String gap = gaps().iterator().next();
        String row = "{\"features\":[{\"id\":\"" + gap + "\",\"tests\":[\"alldep-jar/src/test/java/com/gatf/FeatureMatrixDriftTest.java\"]}]}";
        List<String> p = notPage(check(Map.of("tools/feature-matrix/map.d/999.json", row, "tools/feature-matrix/allowlist.json", al)));
        assertTrue(p.stream().anyMatch(x -> x.contains(gap + " now has tests; remove it")), "closing a gap must shrink the allowlist: " + p);
    }

    @Test
    void staleAllowlistEntryFails() throws Exception {
        String al = read("tools/feature-matrix/allowlist.json");
        String gap = gaps().iterator().next();
        String without = al.replace("    \"" + gap + "\",\n", "").replace("    \"" + gap + "\"\n", "");
        String with = without.replace("\"gaps\": [", "\"gaps\": [\n    \"command:no-such-keyword\",");
        List<String> p = notPage(check(Map.of("tools/feature-matrix/allowlist.json", with)));
        assertTrue(p.stream().anyMatch(x -> x.contains("command:no-such-keyword is not a feature any more")), p.toString());
        assertTrue(p.stream().anyMatch(x -> x.startsWith(gap + ": no test reference")), "removing a gap without a test fails: " + p);
    }

    @Test
    void badTestReferencesFail() throws Exception {
        String frag = "{\"features\":[{\"id\":\"command:goto\",\"tests\":["
                + "\"alldep-jar/src/test/java/com/gatf/NoSuchTest.java\","          // missing
                + "\"alldep-jar/src/main/java/com/gatf/selenium/Command.java\","     // main source, not a test
                + "\"frontend/src/api.ts\","                                         // not a *.test.ts
                + "\"NoSuchTestAnywhere\","                                          // unresolvable name
                + "\"CommandTest#noSuchMemberXyz\","                                 // missing member
                + "\"alldep-jar/src/test/../../src/main/java/com/gatf/selenium/Command.java\","   // climbs out of the root
                + "\"alldep-jar/src/test/java/com/gatf/selenium/../../../../../../pom.xml\","
                + "\"alldep-jar/src/test/resources/codegen-corpus/gatf-config.xml\","   // a fixture, not a test
                + "null"
                + "]},{\"id\":\"command:no-such-keyword\",\"tests\":[\"CommandTest\"]},"
                + "{\"id\":\"comand:goto\",\"tests\":[\"CommandTest\"]},"          // kind typo, not declared
                + "{\"id\":\"tool:untested\",\"declared\":true,\"tests\":[]}]}";
        List<String> p = notPage(check(Map.of("tools/feature-matrix/map.d/999.json", frag)));
        String all = String.join("\n", p);
        assertTrue(all.contains("NoSuchTest.java does not exist"), all);
        assertTrue(all.contains("Command.java is not under a test root"), all);
        assertTrue(all.contains("frontend/src/api.ts is not under a test root"), all);
        assertTrue(all.contains("NoSuchTestAnywhere matches no test file"), all);
        assertTrue(all.contains("has no member 'noSuchMemberXyz'"), all);
        assertTrue(all.contains("command:no-such-keyword is not in the inventory"), all);
        assertTrue(all.contains("tool:untested: no tests listed"), all);
        assertTrue(all.contains("../../src/main/java/com/gatf/selenium/Command.java is not under a test root"), all);
        assertTrue(all.contains("../../../../../../pom.xml is not under a test root"), all);
        assertTrue(all.contains("gatf-config.xml is not under a test root"), all);
        assertTrue(all.contains("test reference null is not a string"), all);
        assertTrue(all.contains("comand:goto: unknown kind 'comand'"), all);
        assertFalse(p.stream().anyMatch(x -> x.startsWith("command:goto: no test")), "goto keeps its seed-map tests: " + all);
    }

    @Test
    void malformedFragmentFails() throws Exception {
        List<String> p = notPage(check(Map.of("tools/feature-matrix/map.d/999.json", "{\"features\": [ {\"id\": \"x\" ")));
        assertTrue(p.stream().anyMatch(x -> x.startsWith("tools/feature-matrix/map.d/999.json: not valid JSON")), p.toString());
        List<String> q = notPage(check(Map.of("tools/feature-matrix/map.d/999.json", "{\"rows\": []}")));
        assertTrue(q.stream().anyMatch(x -> x.contains("expected {\"features\"")), q.toString());
    }

    // ------------------------------------------------------------------------------------------------ inventory vs runtime

    @Test
    void inventoryCoversEveryArea() throws Exception {
        Map<String, String> inv = inventory();
        Map<String, Long> byKind = inv.values().stream().collect(Collectors.groupingBy(k -> k, Collectors.counting()));
        for (String k : new String[] { "command", "cli", "flag", "config", "rest", "route", "importer", "exporter", "plugin" }) {
            assertTrue(byKind.getOrDefault(k, 0L) > 0, "no " + k + " features: " + byKind);
        }
        assertTrue(inv.containsKey("cli:test") && inv.containsKey("flag:test:--grep") && inv.containsKey("config:GatfExecutorConfig.baseUrl")
                && inv.containsKey("config:GatfTestDataConfig.globalVariables") && inv.containsKey("rest:/api#health") && inv.containsKey("route:#/reports"), inv.keySet().toString());
    }

    @Test
    void inventoryMatchesTheRuntimeRegistries() throws Exception {
        Map<String, String> inv = inventory();
        com.fasterxml.jackson.databind.JsonNode cmds = new com.fasterxml.jackson.databind.ObjectMapper().readTree(REPO.resolve(COMMANDS).toFile()).get("commands");
        Set<String> want = new TreeSet<>();
        cmds.forEach(c -> want.add("command:" + c.get("keyword").asText()));
        assertEquals(want, ids(inv, "command"), "commands");

        Set<String> imps = new TreeSet<>();
        for (String t : com.gatf.imports.Importers.TYPES) imps.add("importer:" + t);
        assertEquals(imps, ids(inv, "importer"), "importers");

        Set<String> exps = new TreeSet<>();
        for (String t : com.gatf.export.Exporters.ids()) exps.add("exporter:" + t);
        assertEquals(exps, ids(inv, "exporter"), "exporters");

        Set<String> plg = new TreeSet<>();
        for (String l : com.gatf.selenium.PluginCatalog.BUILTIN) plg.add("plugin:" + l.substring(0, l.indexOf('=')).trim());
        plg.add("plugin:sdk");
        assertEquals(plg, ids(inv, "plugin"), "plugins");
    }

    static Set<String> ids(Map<String, String> inv, String kind) {
        return inv.entrySet().stream().filter(e -> e.getValue().equals(kind)).map(Map.Entry::getKey).collect(Collectors.toCollection(TreeSet::new));
    }

    static Set<String> gaps() throws Exception {
        String al = read("tools/feature-matrix/allowlist.json");
        Set<String> out = new LinkedHashSet<>();
        for (String line : al.split("\n")) {
            String t = line.trim();
            if (t.startsWith("\"") && !t.contains(":\" ") && !t.startsWith("\"_note\"") && !t.startsWith("\"gaps\"")) out.add(t.replaceAll("[\",]", ""));
        }
        // the goal state: no gaps left, so the gap probes have nothing to work with
        org.junit.jupiter.api.Assumptions.assumeFalse(out.isEmpty(), "allowlist is empty");
        return out;
    }
}

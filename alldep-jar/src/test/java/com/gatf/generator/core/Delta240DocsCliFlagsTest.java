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
package com.gatf.generator.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ240: {@code gatf docs} flags through {@link DocsCli#run}: output folder, format, requirements, results, pattern, JQL. */
class Delta240DocsCliFlagsTest {

    private ByteArrayOutputStream out, err;

    private int run(Path cwd, String... args) {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        return DocsCli.run(args, cwd.toFile(), new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String out() { return out.toString(StandardCharsets.UTF_8); }
    private String err() { return err.toString(StandardCharsets.UTF_8); }

    /** A UI project: one script with a requirement tag, a JIRA-style tag and a subtest. */
    static Path project(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("tests"));
        Files.writeString(dir.resolve("tests/login.sel"), "// Login works @REQ-1 @JIRA-7\nopen chrome\ngoto https://shop.test/\n"
                + "subtest \"sign in\"\n{\n\tclick id@\"go\"\n}\nclose\n");
        Files.writeString(dir.resolve("gatf-config.json"), "{\"isSeleniumExecutor\": true, \"testCaseDir\": \"tests\", \"seleniumScripts\": [\"login.sel\"]}");
        return dir;
    }

    static Set<String> files(Path d) throws Exception {
        if (!Files.isDirectory(d)) return new TreeSet<String>();
        try (Stream<Path> s = Files.list(d)) {
            return s.map(p -> p.getFileName().toString()).collect(Collectors.toCollection(TreeSet::new));
        }
    }

    static String csvText(Path d) throws Exception {
        StringBuilder b = new StringBuilder();
        for (String f : files(d)) if (f.endsWith(".csv") || f.endsWith(".json")) b.append(Files.readString(d.resolve(f))).append('\n');
        return b.toString();
    }

    @Test
    void outAndItsShortFormChooseTheFolderDefaultGatfDocs(@TempDir Path dir) throws Exception {
        project(dir);
        assertEquals(0, run(dir), err());
        assertTrue(files(dir.resolve("gatf-docs")).contains("gatf-testcases.xlsx"), files(dir.resolve("gatf-docs")).toString());
        assertEquals(0, run(dir, "gatf-config.json", "--out", "long"), err());
        assertEquals(files(dir.resolve("gatf-docs")), files(dir.resolve("long")));
        assertEquals(0, run(dir, "-o", "short/nested"), err());
        assertEquals(files(dir.resolve("gatf-docs")), files(dir.resolve("short/nested")));
        assertTrue(out().contains("Documented 2 test case(s)"), out());
    }

    @Test
    void formatPicksXlsxCsvOrBoth(@TempDir Path dir) throws Exception {
        project(dir);
        assertEquals(0, run(dir, "--format", "xlsx", "-o", "x"), err());
        Set<String> x = files(dir.resolve("x"));
        assertTrue(x.contains("gatf-testcases.xlsx") && x.stream().noneMatch(f -> f.endsWith(".csv")), x.toString());
        assertEquals(0, run(dir, "--format", "CSV", "-o", "c"), err());
        Set<String> c = files(dir.resolve("c"));
        assertTrue(c.stream().noneMatch(f -> f.endsWith(".xlsx")) && c.stream().anyMatch(f -> f.endsWith(".csv")), c.toString());
        assertEquals(0, run(dir, "--format", "both", "-o", "b"), err());
        Set<String> b = files(dir.resolve("b"));
        assertTrue(b.stream().anyMatch(f -> f.endsWith(".xlsx")) && b.stream().anyMatch(f -> f.endsWith(".csv")), b.toString());
        assertEquals(1, run(dir, "--format", "pdf", "-o", "p"));
        assertTrue(err().contains("--format must be xlsx, csv or both"), err());
        assertFalse(Files.exists(dir.resolve("p")));
    }

    @Test
    void requirementsFileAddsUncoveredRequirements(@TempDir Path dir) throws Exception {
        project(dir);
        Files.writeString(dir.resolve("reqs.csv"), "id,title,module\nREQ-1,Login,ui\nREQ-9,Password reset,ui\n");
        assertEquals(0, run(dir, "--requirements", "reqs.csv", "--format", "csv", "-o", "r"), err());
        String t = csvText(dir.resolve("r"));
        assertTrue(t.contains("REQ-9") && t.contains("Password reset") && t.contains("Not covered"), t);
        assertTrue(t.contains("REQ-1"), t);
        assertEquals(1, run(dir, "--requirements", "missing.csv", "-o", "m"));
        assertTrue(err().contains("requirements file not found"), err());
    }

    @Test
    void resultsGiveEachCaseItsStatus(@TempDir Path dir) throws Exception {
        project(dir);
        assertEquals(0, run(dir, "--format", "csv", "-o", "none"), err());
        assertTrue(out().contains("no run results (status 'not run')"), out());
        Files.writeString(dir.resolve("r.json"), "{\"tests\":[{\"suite\":\"login.sel\",\"name\":\"[chrome]\",\"status\":\"passed\"},"
                + "{\"suite\":\"login.sel\",\"name\":\"[chrome] sign in\",\"status\":\"failed\",\"error\":\"button gone\"}]}");
        assertEquals(0, run(dir, "--results", "r.json", "--format", "csv", "-o", "res"), err());
        assertTrue(out().contains("status from"), out());
        String t = csvText(dir.resolve("res"));
        assertTrue(t.contains("failed") && t.contains("button gone") && t.contains("passed"), t);
        assertEquals(1, run(dir, "--results", "gone.json", "-o", "g"));
        assertTrue(err().contains("results file not found"), err());
    }

    /** The Requirement ID column of gatf-traceability.csv. */
    static java.util.List<String> reqIds(Path d) throws Exception {
        java.util.List<String> ids = new java.util.ArrayList<String>();
        java.util.List<String> lines = Files.readAllLines(d.resolve("gatf-traceability.csv"), StandardCharsets.UTF_8);
        for (String l : lines.subList(1, lines.size())) if (!l.isBlank()) ids.add(l.substring(0, l.indexOf(',')));
        return ids;
    }

    @Test
    void reqPatternChoosesWhichTagsAreRequirements(@TempDir Path dir) throws Exception {
        project(dir);
        assertEquals(0, run(dir, "--format", "csv", "-o", "def"), err());
        assertEquals(java.util.List.of("REQ-1", "JIRA-7"), reqIds(dir.resolve("def")), "the default takes both tags");
        assertEquals(0, run(dir, "--req-pattern", "@(JIRA-\\d+)", "--format", "csv", "-o", "jira"), err());
        assertEquals(java.util.List.of("JIRA-7"), reqIds(dir.resolve("jira")));
        assertEquals(0, run(dir, "--req-pattern", "@(REQ-\\d+)", "--format", "csv", "-o", "req"), err());
        assertEquals(java.util.List.of("REQ-1"), reqIds(dir.resolve("req")));
        assertEquals(1, run(dir, "--req-pattern", "(", "-o", "bad"));
        assertTrue(err().contains("invalid --req-pattern"), err());
    }

    @Test
    void requirementsJqlNeedsJiraSettingsFromTheEnvironment(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(System.getenv("GATF_JIRA_URL") == null && System.getenv("GATF_JIRA_TOKEN") == null,
                "a Jira is configured in this environment: the no-settings path cannot be checked");
        project(dir);
        assertEquals(1, run(dir, "--requirements-jql", "project = SHOP", "-o", "j"));
        assertTrue(err().contains("--requirements-jql needs GATF_JIRA_URL and GATF_JIRA_TOKEN"), err());
        assertFalse(Files.exists(dir.resolve("j")), "nothing is written when the import fails");
        assertEquals(1, run(dir, "--requirements-jql"));
        assertTrue(err().contains("--requirements-jql needs a value") || err().contains("needs a value"), err());
    }
}

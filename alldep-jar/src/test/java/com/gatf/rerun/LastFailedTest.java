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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestFilter;

/** Δ235: finding the report, the exit codes, the merge after the run and the console preview. */
class LastFailedTest {

    final ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
    final PrintStream o = new PrintStream(out, true), e = new PrintStream(err, true);

    @AfterEach
    void reset() {
        RerunScope.clear();
    }

    static Path fixture(String name) throws Exception {
        return Paths.get(LastFailedTest.class.getResource("/rerun/" + name).toURI());
    }

    static void copy(String fixture, Path to) throws Exception {
        Files.createDirectories(to.getParent());
        Files.copy(fixture(fixture), to, StandardCopyOption.REPLACE_EXISTING);
    }

    @Test
    void aMissingReportExitsTwoAndSaysWhatToDo(@TempDir Path dir) {
        LastFailed lf = LastFailed.plan("gatf-config.json", null, "failed", dir.toFile(), o, e);
        assertTrue(lf.done);
        assertEquals(LastFailed.NO_REPORT, lf.exitCode);
        String msg = err.toString();
        assertTrue(msg.contains("no report at ") && msg.contains("out/gatf-results.json") && msg.contains("--from"), msg);
    }

    @Test
    void aGreenReportPrintsNoFailedTestsAndExitsZero(@TempDir Path dir) throws Exception {
        copy("results-green.json", dir.resolve("out/gatf-results.json"));
        LastFailed lf = LastFailed.plan(null, null, "failed", dir.toFile(), o, e);
        assertTrue(lf.done);
        assertEquals(0, lf.exitCode);
        assertTrue(out.toString().startsWith("no failed tests in "), out.toString());
        assertTrue(out.toString().trim().endsWith("out/gatf-results.json"));
    }

    @Test
    void anUnreadableReportExitsTwo(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("broken.json"), "[1,2".getBytes(StandardCharsets.UTF_8));
        LastFailed lf = LastFailed.plan(null, "broken.json", "failed", dir.toFile(), o, e);
        assertEquals(LastFailed.NO_REPORT, lf.exitCode);
        assertTrue(err.toString().contains("not a GATF results JSON"), err.toString());
    }

    @Test
    void theConfigsOutFolderIsWhereTheReportIsLookedFor(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("gatf-config.json"), "{\"outFilesDir\": \"reports-x\", \"outFilesBasePath\": \"build\"}".getBytes(StandardCharsets.UTF_8));
        copy("results-mixed.json", dir.resolve("build/reports-x/gatf-results.json"));
        LastFailed lf = LastFailed.plan("gatf-config.json", null, null, dir.toFile(), o, e);
        assertFalse(lf.done, err.toString());
        assertTrue(out.toString().startsWith("Re-running 3 failed tests (2 API cases, 1 UI script) from "), out.toString());
        assertTrue(out.toString().contains("build/reports-x/gatf-results.json"));
    }

    @Test
    void fromAJunitFileAndTheFilterItBuilds(@TempDir Path dir) throws Exception {
        copy("junit-mixed.xml", dir.resolve("ci/gatf-junit.xml"));
        LastFailed lf = LastFailed.plan("gatf-config.json", "ci/gatf-junit.xml", "failed", dir.toFile(), o, e);
        assertFalse(lf.done);
        assertNull(lf.earlier);
        TestFilter f = lf.apply(null);
        assertTrue(f.matches(TestFilter.apiTitle("users.xml", "Get user", null)));
        assertFalse(f.matches(TestFilter.apiTitle("users.xml", "Create user", null)));
        assertTrue(f.matches(TestFilter.selTitle("ui/profile.sel", null)));
        assertEquals("--last-failed (2 tests)", lf.note());
    }

    @Test
    void afterTheRunTheResultsAreMergedAndMarked(@TempDir Path dir) throws Exception {
        Path report = dir.resolve("out/gatf-results.json");
        copy("results-mixed.json", report);
        LastFailed lf = LastFailed.plan(null, null, "failed", dir.toFile(), o, e);
        // the real run cleans out/ and writes only what it ran
        Files.write(report, ("{\"summary\": {\"total\": 1, \"passed\": 1, \"failed\": 0}, \"tests\": ["
                + "{\"suite\": \"users.xml\", \"name\": \"Get user\", \"status\": \"passed\"}]}").getBytes(StandardCharsets.UTF_8));
        lf.afterRun(dir.resolve("out").toString(), o);
        JsonNode m = new ObjectMapper().readTree(report.toFile());
        assertEquals(11, m.path("tests").size());
        assertTrue(m.path("tests").get(1).path("rerun").asBoolean());
        assertEquals(3, m.path("summary").path("failed").asInt());
        assertTrue(out.toString().contains("merged into the earlier report"), out.toString());
    }

    @Test
    void theMergedReportNeverUnmasksASecret(@TempDir Path dir) throws Exception {
        String secret = "s3cr3t-token-235";
        com.gatf.secret.Redactor.register(secret);
        Path report = dir.resolve("out/gatf-results.json");
        copy("results-mixed.json", report);
        LastFailed lf = LastFailed.plan(null, null, "failed", dir.toFile(), o, e);
        Files.write(report, ("{\"summary\": {}, \"tests\": [{\"suite\": \"users.xml\", \"name\": \"Get user\", \"status\": \"failed\", \"error\": \"Bearer "
                + secret + " refused\"}]}").getBytes(StandardCharsets.UTF_8));
        lf.afterRun(dir.resolve("out").toString(), null);
        String merged = new String(Files.readAllBytes(report), StandardCharsets.UTF_8);
        assertFalse(merged.contains(secret), merged);
        assertTrue(merged.contains("Bearer ***"), merged);
    }

    @Test
    void theEarlierProfileAndTheReportersAJsonMergeNeeds(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("out"));
        Files.write(dir.resolve("out/gatf-results.json"), ("{\"summary\": {\"env\": \"staging\"}, \"tests\": ["
                + "{\"suite\": \"a.xml\", \"name\": \"x\", \"status\": \"failed\"}]}").getBytes(StandardCharsets.UTF_8));
        assertEquals("staging", LastFailed.plan(null, null, null, dir.toFile(), o, e).env());
        copy("results-mixed.json", dir.resolve("out/gatf-results.json"));
        assertNull(LastFailed.plan(null, null, null, dir.toFile(), o, e).env());
        assertNull(LastFailed.reporters(null));
        assertEquals("junit,json", LastFailed.reporters("junit"));
        assertEquals("json", LastFailed.reporters("none"));
        assertEquals("json,github", LastFailed.reporters("json,github"));
    }

    @Test
    void afterRunWithoutAResultsFileDoesNothing(@TempDir Path dir) throws Exception {
        copy("results-mixed.json", dir.resolve("out/gatf-results.json"));
        LastFailed lf = LastFailed.plan(null, null, "failed", dir.toFile(), o, e);
        lf.afterRun(dir.resolve("empty").toString(), o);   // --reporter none, or the run wrote nowhere
        lf.afterRun(null, o);
        assertFalse(dir.resolve("empty").toFile().exists());
    }

    @Test
    void consoleForConsoleAndPreview(@TempDir Path dir) throws Exception {
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        cfg.setOutFilesDir("out");
        Path report = LastFailed.consoleReport(cfg, dir.toString());
        assertEquals(dir.resolve("out").resolve("gatf-results.json"), report);
        IllegalArgumentException miss = assertThrows(IllegalArgumentException.class, () -> LastFailed.forConsole(report, "failed"));
        assertTrue(miss.getMessage().startsWith("no report at "), miss.getMessage());
        Map<String, Object> none = LastFailed.preview(report, "failed");
        assertEquals(0, none.get("count"));
        assertTrue(String.valueOf(none.get("error")).startsWith("no report at "));

        copy("results-green.json", report);
        IllegalArgumentException green = assertThrows(IllegalArgumentException.class, () -> LastFailed.forConsole(report, "failed"));
        assertTrue(green.getMessage().startsWith("no failed tests in "), green.getMessage());

        copy("results-mixed.json", report);
        LastFailed lf = LastFailed.forConsole(report, "failed");
        assertEquals(java.util.Arrays.asList("ui/shop.sel"), lf.files(false));
        assertEquals(java.util.Arrays.asList("users.xml", "orders.xml"), lf.files(true));
        assertTrue(lf.subtestRows().containsKey("ui/shop.sel"));
        Map<String, Object> p = LastFailed.preview(report, "warned");
        assertEquals(4, p.get("count"));
        assertEquals("warned", p.get("mode"));
        assertEquals("executor-sel", p.get("pluginType"));
        assertTrue(((java.util.List<?>) p.get("tests")).contains("users.xml › Get user"));
    }

    @Test
    void anAbsoluteFromIsUsedAsIs(@TempDir Path dir) throws Exception {
        Path r = dir.resolve("elsewhere/r.json");
        copy("results-mixed.json", r);
        LastFailed lf = LastFailed.plan(null, r.toString(), "warned", new File("/nonexistent-cwd"), o, e);
        assertFalse(lf.done, err.toString());
        assertEquals(FailedSelection.Mode.WARNED, lf.selection.mode);
    }
}

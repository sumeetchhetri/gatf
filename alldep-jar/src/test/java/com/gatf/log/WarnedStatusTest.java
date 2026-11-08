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
package com.gatf.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.generator.core.TestCommandArgs;
import com.gatf.log.RunConsole.Rec;
import com.gatf.log.RunConsole.Status;

/**
 * 6.0.0 (Sumeet): a test that passed but fired a {@code warn} checkpoint is WARNED, not passed and not failed. The run
 * exits 0 unless --fail-on-warned; JUnit passes it with {@code gatf.status=warned} (a failure when strict); the JSON
 * results count it and list its warnings.
 */
class WarnedStatusTest {

    @AfterEach
    void reset() {
        RunConsole.sink = null;
        RunConsole.setFailOnWarned(null);
        System.clearProperty("gatf.color");
        System.clearProperty("gatf.reporters");
        System.clearProperty("gatf.failOnWarned");
        System.clearProperty("gatf.failOnDegraded");
    }

    private static Rec warned() {
        Rec r = new Rec("ui/admission.sel", "[chrome] Open Coversheet (1)", "ui/admission.sel › [chrome] Open Coversheet (1)");
        r.attempts.add(Status.WARNED);
        r.millis = 4481;
        r.warnings.add("Fail - Patient is dispalying even after admission is cancelled");
        return r;
    }

    private static Rec passed() {
        Rec r = new Rec("ui/admission.sel", "[chrome] Login (1)", "ui/admission.sel › [chrome] Login (1)");
        r.attempts.add(Status.PASSED);
        return r;
    }

    private static Document xml(String s) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void junitPassesAWarnedTestWithAPropertyAndItsWarnings() throws Exception {
        Document d = xml(CiReports.junitXml(List.of(warned(), passed()), 5000));
        assertThat(d.getDocumentElement().getAttribute("tests")).isEqualTo("2");
        assertThat(d.getDocumentElement().getAttribute("failures")).isEqualTo("0");
        assertThat(d.getElementsByTagName("failure").getLength()).isZero();
        Element p = (Element) d.getElementsByTagName("property").item(0);
        assertThat(p.getAttribute("name")).isEqualTo("gatf.status");
        assertThat(p.getAttribute("value")).isEqualTo("warned");
        assertThat(d.getElementsByTagName("system-out").item(0).getTextContent())
                .isEqualTo("warn: Fail - Patient is dispalying even after admission is cancelled\n");
    }

    @Test
    void underFailOnWarnedJunitReportsAFailure() throws Exception {
        RunConsole.setFailOnWarned(true);
        Document d = xml(CiReports.junitXml(List.of(warned(), passed()), 5000));
        assertThat(d.getDocumentElement().getAttribute("failures")).isEqualTo("1");
        Element f = (Element) d.getElementsByTagName("failure").item(0);
        assertThat(f.getAttribute("type")).isEqualTo("warned");
        assertThat(f.getAttribute("message")).startsWith("Fail - Patient");
        // the system property works too, for child JVMs (--watch, --matrix rows) and Maven runs
        RunConsole.setFailOnWarned(null);
        System.setProperty("gatf.failOnWarned", "true");
        assertThat(RunConsole.failOnWarned()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void jsonCountsWarnedAndListsTheWarnings() throws Exception {
        Map<String, Object> j = new ObjectMapper().readValue(CiReports.json(List.of(warned(), passed()), 5000), Map.class);
        Map<String, Object> s = (Map<String, Object>) j.get("summary");
        assertThat(s).containsEntry("total", 2).containsEntry("passed", 1).containsEntry("failed", 0).containsEntry("warned", 1);
        Map<String, Object> t = ((List<Map<String, Object>>) j.get("tests")).get(0);
        assertThat(t).containsEntry("status", "warned").containsEntry("error", null);
        assertThat((List<String>) t.get("warnings")).containsExactly("Fail - Patient is dispalying even after admission is cancelled");
        assertThat((List<String>) ((List<Map<String, Object>>) j.get("tests")).get(1).get("warnings")).isEmpty();
    }

    @Test
    void githubWarnsAndErrorsOnlyWhenStrict() {
        assertThat(CiReports.githubAnnotations(List.of(warned()))).singleElement().asString().startsWith("::warning title=GATF warned%3A ");
        RunConsole.setFailOnWarned(true);
        assertThat(CiReports.githubAnnotations(List.of(warned()))).singleElement().asString().startsWith("::error title=GATF warned%3A ");
    }

    /** Δ234: --fail-on-warned, its deprecated alias --fail-on-degraded and both system properties all fail the run. */
    @Test
    void theNewAndTheOldFlagAndPropertyAllFailTheRun() throws Exception {
        System.setProperty("gatf.color", "never");
        System.setProperty("gatf.reporters", "none");
        Boolean[] flags = {
            TestCommandArgs.parse(new String[] { "--fail-on-warned", "cfg.xml" }, new File(".")).failOnWarned,
            TestCommandArgs.parse(new String[] { "--fail-on-degraded", "cfg.xml" }, new File(".")).failOnWarned,
            null, null, TestCommandArgs.parse(new String[] { "cfg.xml" }, new File(".")).failOnWarned };
        String[] props = { null, null, "gatf.failOnWarned", "gatf.failOnDegraded", null };
        int[] exit = { 1, 1, 1, 1, 0 };
        for (int i = 0; i < flags.length; i++) {
            System.clearProperty("gatf.failOnWarned");
            System.clearProperty("gatf.failOnDegraded");
            if (props[i] != null) System.setProperty(props[i], "true");
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            RunConsole.sink = new PrintStream(buf, true, "UTF-8");
            RunConsole.activate();
            RunConsole.setFailOnWarned(flags[i]);
            RunConsole.suite("UI (seleasy)", "target/warned-test", 1, true);
            RunConsole.result("a.sel", "[chrome] st (1)", "[chrome] › a.sel › st (1)", Status.WARNED, 5, null, null, null, 0, List.of("slow page"));
            assertThat(RunConsole.finish()).as("case %d", i).isEqualTo(exit[i]);
            assertThat(buf.toString("UTF-8")).as("case %d", i).contains("  1 warned").doesNotContainIgnoringCase("degraded");
        }
    }

    /** Δ234 verifier: the deprecated property is read only when the new one is unset, so it never overrides it. */
    @Test
    void theNewPropertyWinsOverTheDeprecatedOne() {
        RunConsole.setFailOnWarned(null);
        System.setProperty("gatf.failOnWarned", "false");
        System.setProperty("gatf.failOnDegraded", "true");
        assertThat(RunConsole.failOnWarned()).isFalse();
        System.clearProperty("gatf.failOnWarned");
        assertThat(RunConsole.failOnWarned()).isTrue();
        RunConsole.setFailOnWarned(false);   // an explicit flag wins over both
        assertThat(RunConsole.failOnWarned()).isFalse();
    }

    /** Δ234 verifier: merge-reports reads a pre-release "degraded" result as warned, and writes it as warned. */
    @Test
    @SuppressWarnings("unchecked")
    void mergeReportsReadsAPreReleaseDegradedResultAsWarned(@TempDir Path tmp) throws Exception {
        Path oldShard = Files.createDirectories(tmp.resolve("old/out")), newShard = Files.createDirectories(tmp.resolve("new/out"));
        String old = CiReports.json(List.of(warned()), 5000).replace("\"warned\"", "\"degraded\"");
        assertThat(old).contains("\"status\": \"degraded\"");
        Files.writeString(oldShard.resolve("gatf-results.json"), old);
        Rec same = new Rec("ui/admission.sel", "[chrome] Open Coversheet (1)", "ui/admission.sel › [chrome] Open Coversheet (1)");
        same.attempts.add(Status.PASSED);
        Files.writeString(newShard.resolve("gatf-results.json"), CiReports.json(List.of(same), 5000));
        ReportMerger.Summary s = ReportMerger.merge(List.of(oldShard.toFile(), newShard.toFile()), tmp.resolve("merged").toFile());
        assertThat(s.warned).isEqualTo(1);
        assertThat(s.passed).isZero();
        assertThat(s.skipped).isZero();
        String merged = Files.readString(tmp.resolve("merged/gatf-results.json"));
        assertThat(merged).containsPattern("\"status\"\\s*:\\s*\"warned\"").doesNotContain("degraded");
    }

    @Test
    void theConsoleSummaryShowsWarnedAndTheExitCountFollowsTheFlag() throws Exception {
        System.setProperty("gatf.color", "never");
        System.setProperty("gatf.reporters", "none");
        for (boolean strict : new boolean[] { false, true }) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            RunConsole.sink = new PrintStream(buf, true, "UTF-8");
            RunConsole.activate();
            RunConsole.setFailOnWarned(strict);
            RunConsole.suite("UI (seleasy)", "target/warned-test", 1, true);
            RunConsole.result("a.sel", "[chrome] st (1)", "[chrome] › a.sel › st (1)", Status.WARNED, 5, null, null, null, 0,
                    List.of("slow page", "banner missing"));
            RunConsole.result("a.sel", "[chrome] st2 (1)", "[chrome] › a.sel › st2 (1)", Status.PASSED, 5, null, null);
            assertThat(RunConsole.finish()).isEqualTo(strict ? 1 : 0);
            assertThat(RunConsole.lastTotal()).isEqualTo(2);
            String out = buf.toString("UTF-8");
            assertThat(out).contains("!  1 [chrome] › a.sel › st (1)", "       warn: slow page", "       warn: banner missing",
                    "  1 warned", "    [chrome] › a.sel › st (1) — slow page", "  1 passed");
            assertThat(out).contains(strict ? "(--fail-on-warned: these fail the run)" : "(passed with warnings; --fail-on-warned makes them fail the run)");
            assertThat(out).doesNotContain("failed");
        }
    }

    @Test
    void mergeReportsKeepsWarnedOverPassedAndBelowFailed() {
        assertThat(ReportMerger.severity("failed")).isGreaterThan(ReportMerger.severity("warned"));
        assertThat(ReportMerger.severity("warned")).isGreaterThan(ReportMerger.severity("flaky"));
        assertThat(ReportMerger.severity("degraded")).as("Δ234: a 6.0 pre-release result").isEqualTo(ReportMerger.severity("warned"));
        assertThat(ReportMerger.severity("flaky")).isGreaterThan(ReportMerger.severity("passed"));
    }
}

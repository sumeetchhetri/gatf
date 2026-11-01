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
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.log.RunConsole.Rec;
import com.gatf.log.RunConsole.Status;

/**
 * 6.0.0 (Sumeet): a test that passed but fired a {@code warn} checkpoint is DEGRADED, not passed and not failed. The run
 * exits 0 unless --fail-on-degraded; JUnit passes it with {@code gatf.status=degraded} (a failure when strict); the JSON
 * results count it and list its warnings.
 */
class DegradedStatusTest {

    @AfterEach
    void reset() {
        RunConsole.sink = null;
        RunConsole.setFailOnDegraded(null);
        System.clearProperty("gatf.color");
        System.clearProperty("gatf.reporters");
        System.clearProperty("gatf.failOnDegraded");
    }

    private static Rec degraded() {
        Rec r = new Rec("ui/admission.sel", "[chrome] Open Coversheet (1)", "ui/admission.sel › [chrome] Open Coversheet (1)");
        r.attempts.add(Status.DEGRADED);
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
    void junitPassesADegradedTestWithAPropertyAndItsWarnings() throws Exception {
        Document d = xml(CiReports.junitXml(List.of(degraded(), passed()), 5000));
        assertThat(d.getDocumentElement().getAttribute("tests")).isEqualTo("2");
        assertThat(d.getDocumentElement().getAttribute("failures")).isEqualTo("0");
        assertThat(d.getElementsByTagName("failure").getLength()).isZero();
        Element p = (Element) d.getElementsByTagName("property").item(0);
        assertThat(p.getAttribute("name")).isEqualTo("gatf.status");
        assertThat(p.getAttribute("value")).isEqualTo("degraded");
        assertThat(d.getElementsByTagName("system-out").item(0).getTextContent())
                .isEqualTo("warn: Fail - Patient is dispalying even after admission is cancelled\n");
    }

    @Test
    void underFailOnDegradedJunitReportsAFailure() throws Exception {
        RunConsole.setFailOnDegraded(true);
        Document d = xml(CiReports.junitXml(List.of(degraded(), passed()), 5000));
        assertThat(d.getDocumentElement().getAttribute("failures")).isEqualTo("1");
        Element f = (Element) d.getElementsByTagName("failure").item(0);
        assertThat(f.getAttribute("type")).isEqualTo("degraded");
        assertThat(f.getAttribute("message")).startsWith("Fail - Patient");
        // the system property works too, for child JVMs (--watch, --matrix rows) and Maven runs
        RunConsole.setFailOnDegraded(null);
        System.setProperty("gatf.failOnDegraded", "true");
        assertThat(RunConsole.failOnDegraded()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void jsonCountsDegradedAndListsTheWarnings() throws Exception {
        Map<String, Object> j = new ObjectMapper().readValue(CiReports.json(List.of(degraded(), passed()), 5000), Map.class);
        Map<String, Object> s = (Map<String, Object>) j.get("summary");
        assertThat(s).containsEntry("total", 2).containsEntry("passed", 1).containsEntry("failed", 0).containsEntry("degraded", 1);
        Map<String, Object> t = ((List<Map<String, Object>>) j.get("tests")).get(0);
        assertThat(t).containsEntry("status", "degraded").containsEntry("error", null);
        assertThat((List<String>) t.get("warnings")).containsExactly("Fail - Patient is dispalying even after admission is cancelled");
        assertThat((List<String>) ((List<Map<String, Object>>) j.get("tests")).get(1).get("warnings")).isEmpty();
    }

    @Test
    void githubWarnsAndErrorsOnlyWhenStrict() {
        assertThat(CiReports.githubAnnotations(List.of(degraded()))).singleElement().asString().startsWith("::warning title=GATF degraded%3A ");
        RunConsole.setFailOnDegraded(true);
        assertThat(CiReports.githubAnnotations(List.of(degraded()))).singleElement().asString().startsWith("::error title=GATF degraded%3A ");
    }

    @Test
    void theConsoleSummaryShowsDegradedAndTheExitCountFollowsTheFlag() throws Exception {
        System.setProperty("gatf.color", "never");
        System.setProperty("gatf.reporters", "none");
        for (boolean strict : new boolean[] { false, true }) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            RunConsole.sink = new PrintStream(buf, true, "UTF-8");
            RunConsole.activate();
            RunConsole.setFailOnDegraded(strict);
            RunConsole.suite("UI (seleasy)", "target/degraded-test", 1, true);
            RunConsole.result("a.sel", "[chrome] st (1)", "[chrome] › a.sel › st (1)", Status.DEGRADED, 5, null, null, null, 0,
                    List.of("slow page", "banner missing"));
            RunConsole.result("a.sel", "[chrome] st2 (1)", "[chrome] › a.sel › st2 (1)", Status.PASSED, 5, null, null);
            assertThat(RunConsole.finish()).isEqualTo(strict ? 1 : 0);
            assertThat(RunConsole.lastTotal()).isEqualTo(2);
            String out = buf.toString("UTF-8");
            assertThat(out).contains("!  1 [chrome] › a.sel › st (1)", "       warn: slow page", "       warn: banner missing",
                    "  1 degraded", "    [chrome] › a.sel › st (1) — slow page", "  1 passed");
            assertThat(out).contains(strict ? "(--fail-on-degraded: these fail the run)" : "(passed with warnings; --fail-on-degraded makes them fail the run)");
            assertThat(out).doesNotContain("failed");
        }
    }

    @Test
    void mergeReportsKeepsDegradedOverPassedAndBelowFailed() {
        assertThat(ReportMerger.severity("failed")).isGreaterThan(ReportMerger.severity("degraded"));
        assertThat(ReportMerger.severity("degraded")).isGreaterThan(ReportMerger.severity("flaky"));
        assertThat(ReportMerger.severity("flaky")).isGreaterThan(ReportMerger.severity("passed"));
    }
}

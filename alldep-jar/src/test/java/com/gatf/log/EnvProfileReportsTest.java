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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.env.EnvProfiles;
import com.gatf.generator.core.TestCommandArgs;
import com.gatf.log.RunConsole.Rec;
import com.gatf.log.RunConsole.Status;

/** Δ173: `gatf test --env`, and the active profile in the run header, gatf-results.json, gatf-junit.xml and merge-reports. */
class EnvProfileReportsTest {

    static final ObjectMapper OM = new ObjectMapper();

    @TempDir
    File tmp;

    @AfterEach
    void reset() { EnvProfiles.reset(); }

    private static Rec rec(String suite, String name, Status s) {
        Rec r = new Rec(suite, name, suite + " › " + name);
        r.attempts.add(s);
        r.millis = 100;
        if (s == Status.FAILED) r.error = "boom";
        return r;
    }

    static final List<Rec> RECS = List.of(rec("api/users.xml", "List users", Status.PASSED), rec("ui/login.sel", "[chrome]", Status.FAILED));

    static void activate(String profile, boolean prot) throws Exception {
        GatfExecutorConfig c = OM.readValue("{\"profiles\":[{\"name\":\"" + profile + "\",\"protected\":" + prot
                + ",\"overrides\":{\"baseUrl\":\"https://x\"}}]}", GatfExecutorConfig.class);
        EnvProfiles.apply(c, profile);
    }

    @Test
    void envFlagParsesAndRejectsMalformedNames() throws Exception {
        File cwd = tmp;
        Files.write(new File(tmp, "gatf-config.json").toPath(), "{}".getBytes(StandardCharsets.UTF_8));
        assertThat(TestCommandArgs.parse(new String[] {"--env", "staging"}, cwd).env).isEqualTo("staging");
        assertThat(TestCommandArgs.parse(new String[] {"--env=prod", "--workers", "2"}, cwd).env).isEqualTo("prod");
        assertThat(TestCommandArgs.parse(new String[0], cwd).env).isNull();
        assertThatThrownBy(() -> TestCommandArgs.parse(new String[] {"--env", "../etc"}, cwd)).hasMessageContaining("--env: invalid profile name");
        assertThatThrownBy(() -> TestCommandArgs.parse(new String[] {"--env"}, cwd)).isInstanceOf(IllegalArgumentException.class);
        assertThat(TestCommandArgs.USAGE).contains("[--env NAME]");
    }

    @Test
    void withoutAProfileTheOutputsAreUnchanged() {
        assertThat(RunConsole.envNote()).isEmpty();
        assertThat(CiReports.envJson()).isEmpty();
        assertThat(CiReports.json(RECS, 10, null)).doesNotContain("\"env\"");
        assertThat(CiReports.junitXml(RECS, 10)).doesNotContain("gatf.env").doesNotContain("    <properties>");
    }

    @Test
    void theActiveProfileIsInTheHeaderResultsAndJunit() throws Exception {
        activate("staging", false);
        assertThat(RunConsole.envNote()).isEqualTo(", env: staging");

        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) OM.readValue(CiReports.json(RECS, 10, null), Map.class).get("summary");
        assertThat(summary).containsEntry("env", "staging").containsEntry("total", 2);

        Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(CiReports.junitXml(RECS, 10).getBytes(StandardCharsets.UTF_8)));
        NodeList suites = d.getElementsByTagName("testsuite");
        assertThat(suites.getLength()).isEqualTo(2);
        for (int i = 0; i < suites.getLength(); i++) {
            Element first = (Element) ((Element) suites.item(i)).getElementsByTagName("properties").item(0);
            assertThat(first.getParentNode()).isSameAs(suites.item(i));   // suite-level, before the testcases
            Element p = (Element) first.getElementsByTagName("property").item(0);
            assertThat(p.getAttribute("name")).isEqualTo("gatf.env");
            assertThat(p.getAttribute("value")).isEqualTo("staging");
        }
    }

    @Test
    void aProtectedProfileIsMarkedInTheHeader() throws Exception {
        activate("prod", true);
        assertThat(RunConsole.envNote()).isEqualTo(", env: prod (protected)");
    }

    @Test
    void mergeReportsKeepsTheShardsProfiles() throws Exception {
        File a = new File(tmp, "a"), b = new File(tmp, "b"), c = new File(tmp, "c");
        activate("staging", false);
        write(a);
        write(b);
        File m = new File(tmp, "m");
        ReportMerger.merge(List.of(a, b), m);
        assertThat(summary(m)).containsEntry("env", "staging");

        activate("prod", false);
        write(c);
        File m2 = new File(tmp, "m2");
        ReportMerger.merge(List.of(a, c), m2);
        assertThat(summary(m2)).containsEntry("env", "staging,prod");

        EnvProfiles.reset();
        File d = new File(tmp, "d"), e = new File(tmp, "e");
        write(d);
        write(e);
        File m3 = new File(tmp, "m3");
        ReportMerger.merge(List.of(d, e), m3);
        assertThat(summary(m3)).doesNotContainKey("env");
    }

    private static void write(File d) throws Exception {
        d.mkdirs();
        Files.write(new File(d, "gatf-junit.xml").toPath(), CiReports.junitXml(RECS, 10).getBytes(StandardCharsets.UTF_8));
        Files.write(new File(d, "gatf-results.json").toPath(), CiReports.json(RECS, 10, null).getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> summary(File dir) throws Exception {
        return (Map<String, Object>) OM.readValue(new File(dir, "gatf-results.json"), Map.class).get("summary");
    }
}

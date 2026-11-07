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
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.log.RunConsole.Rec;
import com.gatf.log.RunConsole.Status;
import com.gatf.selenium.BrowserStartFailure;

/** Δ230: a browser-start failure is a JUnit {@code <error>} (counted in {@code errors}) and a JSON {@code failed}. */
class BrowserStartFailureReportTest {

    private static Rec rec(String name, String error, Status st) {
        Rec r = new Rec("UI (seleasy)", name, "UI (seleasy) › " + name);
        r.attempts.add(st);
        r.millis = 10;
        r.error = error;
        r.detail = error == null ? null : "trace of " + name;
        return r;
    }

    private static final String START = BrowserStartFailure.message(new RuntimeException("Could not start a new session.\nmore"));

    @Test
    void aStartFailureIsAJunitErrorAndTheOtherFailuresStayFailures() throws Exception {
        List<Rec> recs = List.of(rec("[chrome] › start.sel", START, Status.FAILED), rec("[chrome] › bad.sel", "Element not found", Status.FAILED),
                rec("[chrome] › ok.sel", null, Status.PASSED));
        String xml = CiReports.junitXml(recs, 100);
        Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Element root = d.getDocumentElement();
        assertThat(root.getAttribute("errors")).isEqualTo("1");
        assertThat(root.getAttribute("failures")).isEqualTo("1");
        Element suite = (Element) d.getElementsByTagName("testsuite").item(0);
        assertThat(suite.getAttribute("errors")).isEqualTo("1");
        assertThat(suite.getAttribute("failures")).isEqualTo("1");
        assertThat(d.getElementsByTagName("error").getLength()).isEqualTo(1);
        Element err = (Element) d.getElementsByTagName("error").item(0);
        assertThat(err.getAttribute("type")).isEqualTo("BrowserStartFailure");
        assertThat(err.getAttribute("message")).isEqualTo("Browser did not start: Could not start a new session.");
        assertThat(((Element) err.getParentNode()).getAttribute("name")).contains("start.sel");
        assertThat(d.getElementsByTagName("failure").getLength()).isEqualTo(1);

        @SuppressWarnings("unchecked")
        Map<String, Object> j = new ObjectMapper().readValue(CiReports.json(recs, 100), Map.class);
        assertThat(j.toString()).contains("status=failed").contains("Browser did not start");
    }

    @Test
    void aHealthyRunHasNoErrorsAttribute() {
        String xml = CiReports.junitXml(List.of(rec("a", null, Status.PASSED), rec("b", "boom", Status.FAILED)), 100);
        assertThat(xml).doesNotContain("errors=").doesNotContain("<error");
    }
}

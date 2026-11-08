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
package com.gatf.executor.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.velocity.VelocityContext;
import org.apache.velocity.app.VelocityEngine;
import org.apache.velocity.runtime.RuntimeConstants;
import org.apache.velocity.runtime.resource.loader.ClasspathResourceLoader;
import org.junit.jupiter.api.Test;

/** 6.0.0: the legacy selenium summary page counts WARNED rows; PASS / WARNING checkpoint rows are shown, not counted. */
class LegacyWarnedPageTest {

    @Test
    void summaryPageHasTheWarnedCountFilterAndRowClasses() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] { "-", "s.html", "WARNED", "", "9s" });
        rows.add(new Object[] { "Login (1)", "l.html", "SUCCESS", "", "3s" });
        rows.add(new Object[] { "Login (1) [Pass- Login Successfull]", "lp.html", "PASS", "", "1s" });
        rows.add(new Object[] { "Open Coversheet (1)", "o.html", "WARNED", "", "4s" });
        rows.add(new Object[] { "Open Coversheet (1) [Fail - still listed]", "ow.html", "WARNING", "Fail - still listed", "1s" });
        Map<String, List<Object[]>> browsers = new LinkedHashMap<>();
        browsers.put("chrome", rows);
        Map<String, Map<String, List<Object[]>>> run = new LinkedHashMap<>();
        run.put("ui/admission.sel", browsers);
        Map<String, List<Map<String, Map<String, List<Object[]>>>>> tests = new LinkedHashMap<>();
        tests.put("local", List.of(run));

        VelocityEngine engine = new VelocityEngine();
        engine.setProperty(RuntimeConstants.RESOURCE_LOADERS, "classpath");
        engine.setProperty("resource.loader.classpath.class", ClasspathResourceLoader.class.getName());
        engine.init();
        VelocityContext c = new VelocityContext();
        c.put("testsMap", tests);
        c.put("sinfoMap", new LinkedHashMap<>());
        c.put("sessionId", 1L);
        c.put("attempt", 0);
        StringWriter w = new StringWriter();
        engine.mergeTemplate("/gatf-templates/index-selenium-summ.vm", "UTF-8", c, w);
        String html = w.toString();
        assertThat(html).contains("WARNED <span class=\"badge filter\" style=\"background-color:rgb(230,126,34)\" data-filter=\"warned\" id=\"d_count\"");
        assertThat(html).contains("<tr class=\"testresult WARNED\"><td><a href=\"o.html\">Open Coversheet (1)</a></td><td>WARNED</td>");
        assertThat(html).contains("<tr class=\"testresult WARNING\">", "<tr class=\"testresult PASS\">");
        assertThat(html).contains("var dg = pnode.find('.WARNED').length;", "var t = s + e + u + dg;");
        // a node and each run header have a fifth badge for the warned count
        assertThat(html.split("title=\"warned\"", -1).length - 1).isEqualTo(2);
    }

    /** Δ234: the rename is the test status only; the Δ216/Δ221 CDP "degraded" line of the same page is unchanged. */
    @Test
    void cdpDegradedLineIsUntouchedBesideAWarnedRow() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] { "Open Coversheet (1)", "o.html", "WARNED", "", "4s" });
        Map<String, List<Object[]>> browsers = new LinkedHashMap<>();
        browsers.put("chrome", rows);
        Map<String, Map<String, List<Object[]>>> run = new LinkedHashMap<>();
        run.put("ui/admission.sel", browsers);
        Map<String, List<Map<String, Map<String, List<Object[]>>>>> tests = new LinkedHashMap<>();
        tests.put("local", List.of(run));
        VelocityEngine engine = new VelocityEngine();
        engine.setProperty(RuntimeConstants.RESOURCE_LOADERS, "classpath");
        engine.setProperty("resource.loader.classpath.class", ClasspathResourceLoader.class.getName());
        engine.init();
        VelocityContext c = new VelocityContext();
        c.put("testsMap", tests);
        c.put("sinfoMap", new LinkedHashMap<>());
        c.put("sessionId", 1L);
        c.put("attempt", 0);
        ReportHandler.putDegradedLine(c, Map.of("NETWORK", "Network.enable: method not found"));
        StringWriter w = new StringWriter();
        engine.mergeTemplate("/gatf-templates/index-selenium-summ.vm", "UTF-8", c, w);
        String html = w.toString();
        assertThat(html).contains("<div class=\"alert alert-warning\" id=\"degraded\">CDP features off in this run: "
                + "Trace: network (HAR) (Network.enable: method not found)</div>");
        assertThat(html).contains("<td>WARNED</td>").doesNotContain("id=\"warned\"").doesNotContain(">DEGRADED<");
    }
}

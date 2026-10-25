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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.velocity.VelocityContext;
import org.apache.velocity.app.VelocityEngine;
import org.apache.velocity.runtime.RuntimeConstants;
import org.apache.velocity.runtime.resource.loader.ClasspathResourceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;

/** Δ221: a distributed run's degraded CDP features in the coordinator's final selenium report and the Velocity pages. */
class Delta221ReportDegradedTest {

    static Map<String, String> merged() {
        Map<String, String> d = new LinkedHashMap<>();
        d.put("CPU_PROFILE@node-2", "Profiler.start: <method> not found");
        d.put("NETWORK", "Network.enable: method not found");
        return d;
    }

    @Test
    void finalReportSidecarCarriesTheNodeTaggedMap(@TempDir Path tmp) throws Exception {
        GatfExecutorConfig config = new GatfExecutorConfig();
        config.setOutFilesBasePath(tmp.toString());
        config.setOutFilesDir("out");
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        Files.createDirectories(tmp.resolve("out").resolve("sel"));
        Map<String, Map<Integer, String>> indexes = new LinkedHashMap<>();
        indexes.put("local", Map.of(1, "L-1-selenium-index.html"));
        ReportHandler.doSeleniumFinalTestReport(1L, 0, "sel", indexes, ctx, config, 0, merged());
        JsonNode j = new ObjectMapper().readTree(tmp.resolve("out/sel/selenium-index.data.json").toFile());
        assertThat(j.path("type").asText()).isEqualTo("selenium-final");
        assertThat(j.path("degraded").path("CPU_PROFILE@node-2").asText()).isEqualTo("Profiler.start: <method> not found");
        assertThat(j.path("degraded").path("NETWORK").asText()).isEqualTo("Network.enable: method not found");
        // nothing degraded: no key, as in the Δ216 summary
        ReportHandler.doSeleniumFinalTestReport(1L, 0, "sel", indexes, ctx, config, 0, Map.of());
        assertThat(new ObjectMapper().readTree(tmp.resolve("out/sel/selenium-index.data.json").toFile()).has("degraded")).isFalse();
    }

    static String render(String template, Map<String, String> degraded) {
        VelocityEngine engine = new VelocityEngine();
        engine.setProperty(RuntimeConstants.RESOURCE_LOADERS, "classpath");
        engine.setProperty("resource.loader.classpath.class", ClasspathResourceLoader.class.getName());
        engine.init();
        VelocityContext c = new VelocityContext();
        c.put("indexes", new LinkedHashMap<>());
        c.put("testsMap", new LinkedHashMap<>());
        c.put("sinfoMap", new LinkedHashMap<>());
        c.put("sessionId", 1L);
        c.put("attempt", 0);
        c.put("dt", "now");
        ReportHandler.putDegradedLine(c, degraded);
        StringWriter w = new StringWriter();
        engine.mergeTemplate(template, "UTF-8", c, w);
        return w.toString();
    }

    @Test
    void velocityPagesShowTheSameOneLineEscaped() {
        for (String t : new String[] {"/gatf-templates/selenium-final-index.vm", "/gatf-templates/index-selenium-summ.vm"}) {
            String html = render(t, merged());
            assertThat(html).as(t).contains("<div class=\"alert alert-warning\" id=\"degraded\">CDP features off in this run: "
                    + "Trace: CPU profile on node-2 (Profiler.start: &lt;method&gt; not found); Trace: network (HAR) (Network.enable: method not found)</div>");
            assertThat(render(t, Map.of())).as(t).doesNotContain("id=\"degraded\"").doesNotContain("$degradedLine");
        }
    }
}

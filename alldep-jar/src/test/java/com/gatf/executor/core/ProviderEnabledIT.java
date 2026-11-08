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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ232: one real {@code doExecute} run with three inline providers, {@code enabled} absent / true / false, each named by
 * one case's {@code repeatScenarioProviderName}. Absent and true repeat the case per row; false fails the case with
 * "provider off is disabled" and never calls the service.
 */
class ProviderEnabledIT {

    @TempDir static Path ROOT;
    static HttpServer svc;
    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());
    static Map<String, List<JsonNode>> REPORTS;
    static String RUN_ERROR;

    @BeforeAll
    static void runSuite() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ProviderEnabledIT::serve);
        svc.start();
        String base = "http://127.0.0.1:" + svc.getAddress().getPort();

        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));   // see ApiSuiteEndToEndIT (DELTA-187 R1)

        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", base);
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("numConcurrentExecutions", 1);
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        cfg.put("concurrentUserSimulationNum", 0);
        cfg.put("isOrderByFileName", true);
        cfg.put("loadTestingEnabled", false);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("repeatSuiteExecutionNum", 0);
        ArrayNode provs = cfg.putObject("gatfTestDataConfig").putArray("providerTestDataList");
        provider(provs, "absent", null);
        provider(provs, "on", Boolean.TRUE);
        provider(provs, "off", Boolean.FALSE);
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));

        ArrayNode cases = WorkflowContextHandler.OM.createArrayNode();
        scenario(cases, "absentCase", "absent", 1);
        scenario(cases, "onCase", "on", 2);
        scenario(cases, "offCase", "off", 3);
        // a plain case that reads the disabled provider through the $_DPA_ template accessor (verifier round 1)
        ObjectNode dpa = cases.addObject();
        dpa.put("name", "dpaCase");
        dpa.put("method", "GET");
        dpa.put("url", "/dpa");
        dpa.putObject("headers").put("X-V", "$_DPA_.n('off').w(0).pv('v')");
        dpa.put("expectedResCode", 200);
        dpa.put("sequence", 4);
        Files.writeString(tests.resolve("providers.json"), WorkflowContextHandler.OM.writeValueAsString(cases));

        GatfExecutorConfig ec = WorkflowContextHandler.OM.readValue(ROOT.resolve("gatf-config.json").toFile(), GatfExecutorConfig.class);
        ec.setTestCasesBasePath(ROOT.toString());
        ec.setOutFilesBasePath(ROOT.toString());
        try {
            new GatfTestCaseExecutorUtil().doExecute(ec, null);
        } catch (RuntimeException expected) {
            RUN_ERROR = expected.getMessage();
        }
        REPORTS = readReports(ROOT.resolve("out").toFile());
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
    }

    private static void provider(ArrayNode provs, String name, Boolean enabled) {
        ObjectNode p = provs.addObject();
        p.put("providerName", name);
        p.put("providerClass", "com.gatf.executor.dataprovider.InlineValueTestDataProvider");
        p.put("providerProperties", "v");
        if (enabled != null) p.put("enabled", enabled.booleanValue());
        p.putArray("args").add(name + "1").add(name + "2");
    }

    private static void scenario(ArrayNode a, String name, String provider, int seq) {
        ObjectNode t = a.addObject();
        t.put("name", name);
        t.put("method", "GET");
        t.put("url", "/echo");
        t.put("exQueryPart", "v=${v}");
        t.put("expectedResCode", 200);
        t.put("sequence", seq);
        t.put("repeatScenarioProviderName", provider);
    }

    private static void serve(HttpExchange ex) throws IOException {
        String q = ex.getRequestURI().getRawQuery();
        SEEN.add(ex.getRequestURI().getPath() + (q == null ? "" : "?" + q));
        byte[] b = "{}".getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private static Map<String, List<JsonNode>> readReports(File out) throws IOException {
        Map<String, List<JsonNode>> byName = new LinkedHashMap<>();
        try (Stream<Path> s = Files.walk(out.toPath())) {
            for (Path p : s.filter(f -> f.toString().endsWith(".data.json")).collect(Collectors.toList())) {
                JsonNode n = WorkflowContextHandler.OM.readTree(p.toFile());
                if (!"api-report".equals(n.path("type").asText())) continue;
                n.path("testcaseReports").forEach(file -> file.forEach(r -> {
                    String id = r.path("testIdentifier").asText();
                    byName.computeIfAbsent(id.substring(id.indexOf('\n') + 1), k -> new ArrayList<>()).add(r);
                }));
            }
        }
        return byName;
    }

    private static JsonNode first(String name) {
        List<JsonNode> r = REPORTS.getOrDefault(name, List.of());
        assertThat(r).as("a report for %s (have %s; run error %s)", name, REPORTS.keySet(), RUN_ERROR).isNotEmpty();
        return r.get(0);
    }

    @Test
    void absentEnabledRunsOncePerRow() {
        assertThat(SEEN).contains("/echo?v=absent1", "/echo?v=absent2");
        assertThat(first("absentCase").path("status").asText()).isEqualTo("Success");
    }

    @Test
    void enabledTrueRunsOncePerRow() {
        assertThat(SEEN).contains("/echo?v=on1", "/echo?v=on2");
        assertThat(first("onCase").path("status").asText()).isEqualTo("Success");
    }

    @Test
    void enabledFalseFailsTheCaseWithoutCallingTheService() {
        assertThat(SEEN).noneMatch(s -> s.contains("off") || s.equals("/echo?v=") || s.equals("/echo?v=$%7Bv%7D"));
        JsonNode off = first("offCase");
        assertThat(off.path("status").asText()).isEqualTo("Failed");
        assertThat(off.path("error").asText()).isEqualTo("provider off is disabled");
        assertThat(SEEN).hasSize(4);
        assertThat(RUN_ERROR).isEqualTo("2 testcases have failed");
    }

    @Test
    void dpaOnADisabledProviderFailsTheCaseWithAReport() {
        assertThat(SEEN).noneMatch(s -> s.startsWith("/dpa"));
        JsonNode dpa = first("dpaCase");
        assertThat(dpa.path("status").asText()).isEqualTo("Failed");
        assertThat(dpa.path("error").asText()).contains("provider off is disabled");
    }
}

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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ231: a false {@code logicalValidations} entry fails the case on every executor path, end to end. A JDK HttpServer
 * serves JSON, text and a 204; one {@code doExecute} run, with the CLI's console reporter active, drives a plain case
 * (pass and fail), a workflow capture checked by a later case, a 204 case, a text case, a repeated (perf) case and
 * a data-provider case with one failing row. The outcome is read back from the JSON report data, the JUnit XML
 * ({@code gatf-junit.xml}), {@code gatf-results.json} and the console summary.
 */
class LogicalValidationsIT {

    @TempDir static Path ROOT;
    static HttpServer svc;
    static Map<String, List<JsonNode>> REPORTS;
    static File OUT;
    static String RUN_ERROR;
    static String CONSOLE;
    static int CONSOLE_FAILED;

    @BeforeAll
    static void runSuite() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", LogicalValidationsIT::serve);
        svc.start();
        String base = "http://127.0.0.1:" + svc.getAddress().getPort();

        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));   // see ApiSuiteEndToEndIT (DELTA-187 R1)
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(config(base)));
        Files.writeString(tests.resolve("lv-cases.json"),
                WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter().writeValueAsString(cases()));

        GatfExecutorConfig cfg = WorkflowContextHandler.OM.readValue(ROOT.resolve("gatf-config.json").toFile(), GatfExecutorConfig.class);
        cfg.setTestCasesBasePath(ROOT.toString());
        cfg.setOutFilesBasePath(ROOT.toString());

        ByteArrayOutputStream console = new ByteArrayOutputStream();
        com.gatf.log.RunConsoleSink.set(new PrintStream(console, true, StandardCharsets.UTF_8));
        try {
            com.gatf.log.RunConsole.activate();
            try {
                new GatfTestCaseExecutorUtil().doExecute(cfg, null);
            } catch (RuntimeException expected) {
                RUN_ERROR = expected.getMessage();
            }
            CONSOLE_FAILED = com.gatf.log.RunConsole.finish();
        } finally {
            com.gatf.log.RunConsoleSink.set(null);
        }
        CONSOLE = console.toString(StandardCharsets.UTF_8);
        OUT = ROOT.resolve("out").toFile();
        REPORTS = readReports(OUT);
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
    }

    private static void serve(HttpExchange ex) throws IOException {
        String p = ex.getRequestURI().getPath();
        if (p.equals("/me")) {
            send(ex, 200, "application/json", "{\"user\":{\"name\":\"ann\",\"role\":\"viewer\"}}");
        } else if (p.equals("/text")) {
            send(ex, 200, "text/plain", "a=1&b=two");
        } else if (p.equals("/empty")) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
        } else if (p.equals("/echo")) {
            send(ex, 200, "application/json", "{\"ok\":true}");
        } else {
            send(ex, 404, "text/plain", "nope");
        }
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(code, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private static ObjectNode config(String base) {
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
        ObjectNode data = cfg.putObject("gatfTestDataConfig");
        data.putObject("globalVariables").put("env", "staging");
        ObjectNode rows = data.putArray("providerTestDataList").addObject();
        rows.put("providerName", "people");
        rows.put("providerClass", "com.gatf.executor.dataprovider.InlineValueTestDataProvider");
        rows.put("providerProperties", "uname");
        rows.put("enabled", true);
        rows.putArray("args").add("x1").add("x2");
        return cfg;
    }

    private static ArrayNode cases() {
        ArrayNode a = WorkflowContextHandler.OM.createArrayNode();
        ObjectNode pass = tc(a, "plainPass", "/me", 1);
        pass.putArray("logicalValidations").add("$env == \"staging\"");
        pass.putObject("workflowContextParameterMap").put("role", "user.role");

        ObjectNode fail = tc(a, "plainFail", "/me", 2);
        fail.putArray("logicalValidations").add("$env == \"staging\"").add("$env == \"prod\"");

        // workflow: a value captured by plainPass, checked by a later case
        ObjectNode wf = tc(a, "capturedFail", "/me", 3);
        wf.putArray("logicalValidations").add("$role == \"admin\"");
        ObjectNode wfOk = tc(a, "capturedPass", "/me", 4);
        wfOk.putArray("logicalValidations").add("$role == \"viewer\"");

        ObjectNode empty = tc(a, "noContentFail", "/empty", 5);
        empty.put("expectedResCode", 204);
        empty.put("expectedResContentType", "");
        empty.putArray("logicalValidations").add("$env == \"prod\"");

        ObjectNode text = tc(a, "textFail", "/text", 6);
        text.putArray("logicalValidations").add("$env != \"staging\"");

        // numberOfExecutions > 1 runs the repeat executor only with a provider set (without one the executor forces 1);
        // that mode binds no row, so its logicalValidations stay unchecked (documented), as before Δ231
        ObjectNode perf = tc(a, "repeatedUnchecked", "/me", 7);
        perf.put("numberOfExecutions", 3);
        perf.put("repeatScenarioProviderName", "people");
        perf.putArray("logicalValidations").add("$env == \"prod\"");

        ObjectNode rowsCase = tc(a, "rowFail", "/echo", 8);
        rowsCase.put("repeatScenarioProviderName", "people");
        rowsCase.putArray("logicalValidations").add("$uname == \"x1\"");

        // the first row fails, the second passes: must not read as one flaky test that passed
        ObjectNode firstRow = tc(a, "firstRowFail", "/echo", 9);
        firstRow.put("repeatScenarioProviderName", "people");
        firstRow.putArray("logicalValidations").add("$uname == \"x2\"");
        return a;
    }

    private static ObjectNode tc(ArrayNode a, String name, String url, int seq) {
        ObjectNode t = a.addObject();
        t.put("name", name);
        t.put("method", "GET");
        t.put("url", url);
        t.put("expectedResCode", 200);
        t.put("sequence", seq);
        return t;
    }

    private static Map<String, List<JsonNode>> readReports(File out) throws IOException {
        Map<String, List<JsonNode>> byName = new LinkedHashMap<>();
        try (Stream<Path> s = Files.walk(out.toPath())) {
            for (Path p : s.filter(f -> f.toString().endsWith(".data.json")).collect(Collectors.toList())) {
                JsonNode n = WorkflowContextHandler.OM.readTree(p.toFile());
                if (!"api-report".equals(n.path("type").asText())) continue;
                n.path("testcaseReports").forEach(file -> file.forEach(r -> {
                    String id = r.path("testIdentifier").asText();
                    // a repeated identifier (data-provider rows) gets "-2", "-3" … appended by ReportHandler
                    String name = id.substring(id.indexOf('\n') + 1).replaceAll("-\\d+$", "");
                    byName.computeIfAbsent(name, k -> new ArrayList<>()).add(r);
                }));
            }
        }
        return byName;
    }

    private static List<JsonNode> named(String name) {
        List<JsonNode> r = REPORTS.getOrDefault(name, List.of());
        assertThat(r).as("a report for %s (have %s; run error %s)", name, REPORTS.keySet(), RUN_ERROR).isNotEmpty();
        return r;
    }

    private static JsonNode first(String name) {
        return named(name).get(0);
    }

    private static String file(String name) throws IOException {
        File f = new File(OUT, name);
        assertThat(f).as(name + " under out/").isFile();
        return Files.readString(f.toPath());
    }

    @Test
    void aPassingValidationStaysGreen() {
        assertThat(first("plainPass").path("status").asText()).as("%s", first("plainPass").path("error")).isEqualTo("Success");
        assertThat(first("capturedPass").path("status").asText()).as("%s", first("capturedPass").path("error")).isEqualTo("Success");
    }

    @Test
    void aFalseValidationFailsAPlainCaseAndNamesTheExpressionAndValues() {
        JsonNode r = first("plainFail");
        assertThat(r.path("status").asText()).isEqualTo("Failed");
        assertThat(r.path("failureReason").asText()).isEqualTo("NodeValidationFailed");
        assertThat(r.path("error").asText())
                .contains("Logical Validation failed for ($env == \"prod\")")
                .contains("$env = \"staging\"");
    }

    @Test
    void aCapturedWorkflowVariableIsCheckedByALaterCase() {
        JsonNode r = first("capturedFail");
        assertThat(r.path("status").asText()).isEqualTo("Failed");
        assertThat(r.path("error").asText()).contains("$role = \"viewer\"");
    }

    @Test
    void aNoContentResponseAndATextResponseFailToo() {
        // Δ231: the executor's no-content branch used to overwrite the failure with Success
        assertThat(first("noContentFail").path("status").asText()).as("%s", first("noContentFail").path("error")).isEqualTo("Failed");
        assertThat(first("noContentFail").path("error").asText()).contains("Logical Validation failed for ($env == \"prod\")");
        assertThat(first("textFail").path("status").asText()).isEqualTo("Failed");
    }

    @Test
    void aRepeatedProviderCaseBindsNoRowSoItsValidationsAreNotChecked() {
        JsonNode r = first("repeatedUnchecked");
        assertThat(r.path("status").asText()).as("%s", r.path("error")).isEqualTo("Success");
        assertThat(r.path("errors").size()).as("per-run errors %s", r.path("errors")).isZero();
    }

    @Test
    void aDataProviderCaseFailsOnlyTheFailingRow() {
        List<JsonNode> rows = named("rowFail");
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().map(n -> n.path("status").asText())).containsExactlyInAnyOrder("Success", "Failed");
        JsonNode bad = rows.stream().filter(n -> n.path("status").asText().equals("Failed")).findFirst().orElseThrow();
        assertThat(bad.path("error").asText()).contains("$uname = \"x2\"");
        List<JsonNode> rev = named("firstRowFail");
        assertThat(rev.stream().map(n -> n.path("status").asText())).containsExactlyInAnyOrder("Failed", "Success");
    }

    @Test
    void consoleJunitAndJsonAgree() throws IOException {
        assertThat(CONSOLE).contains("plainFail").contains("noContentFail")
                .contains("lv-cases.json \u203a rowFail").contains("lv-cases.json \u203a firstRowFail")
                .doesNotContain("retry #").doesNotContain("flaky");
        String junit = file("gatf-junit.xml");
        assertThat(junit).contains("plainFail").contains("Logical Validation failed");
        assertThat(junit.replaceAll("(?s).*?(<testcase[^>]*name=\"plainPass\"[^>]*?(/>|>.*?</testcase>)).*", "$1"))
                .doesNotContain("<failure");
        JsonNode results = WorkflowContextHandler.OM.readTree(file("gatf-results.json"));
        assertThat(results.toString()).contains("plainFail");
        // a data-provider case is one test, failed when any row failed (whichever row it was)
        for (String c : List.of("rowFail", "firstRowFail")) {
            JsonNode t = null;
            for (JsonNode n : results.path("tests")) if (n.path("name").asText().equals(c)) t = n;
            assertThat(t).as("%s in %s", c, results).isNotNull();
            assertThat(t.path("status").asText()).as(c).isEqualTo("failed");
        }
        // plainFail, capturedFail, noContentFail, textFail, rowFail, firstRowFail
        assertThat(CONSOLE_FAILED).as(CONSOLE).isEqualTo(6);
        assertThat(junit.replaceAll("(?s).*?(<testcase[^>]*name=\"firstRowFail\"[^>]*?(/>|>.*?</testcase>)).*", "$1"))
                .contains("<failure");
        assertThat(RUN_ERROR).contains("testcases have failed");
    }
}

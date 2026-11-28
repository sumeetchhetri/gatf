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

/**
 * Δ240e: one real {@code doExecute} run, CLI console reporter active, for two executor paths that lost or blurred cases.
 * <ul>
 *  <li>An inline {@code repeatScenarios} case (no provider) used to NPE in the scenario executor and reach no report:
 *  it now runs once per row, {@code logicalValidations} checked with that row's values.</li>
 *  <li>A {@code relatedTestName} case run once per parent row used to reach the console (and so gatf-junit.xml /
 *  gatf-results.json) once per row under one title: failing for row 1, passing for row 2 read as a flaky pass. It is
 *  now one entry whose verdict is the first failing row.</li>
 * </ul>
 */
class ExecutorRowsIT {

    @TempDir static Path ROOT;
    static HttpServer svc;
    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());
    static Map<String, List<JsonNode>> REPORTS;
    static File OUT;
    static String RUN_ERROR;
    static String CONSOLE;
    static int CONSOLE_FAILED;

    @BeforeAll
    static void runSuite() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ExecutorRowsIT::serve);
        svc.start();
        String base = "http://127.0.0.1:" + svc.getAddress().getPort();

        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(config(base)));
        Files.writeString(tests.resolve("rows-cases.json"),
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
        SEEN.add(p);
        if (p.equals("/echo") || p.equals("/row/x2") || p.equals("/row/x1ok") || p.equals("/row/x2ok")) {
            send(ex, 200, "application/json", "{\"ok\":true}");
        } else {
            send(ex, 500, "text/plain", "row says no");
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
        // item 1: inline rows, no provider; the second row fails its validation
        ObjectNode inline = tc(a, "inlineRows", "/echo", 1);
        ArrayNode rs = inline.putArray("repeatScenarios");
        rs.addObject().put("u", "a");
        rs.addObject().put("u", "b");
        inline.putArray("logicalValidations").add("$u == \"a\"");

        ObjectNode inlineOk = tc(a, "inlineRowsPass", "/echo", 2);
        ArrayNode ok = inlineOk.putArray("repeatScenarios");
        ok.addObject().put("u", "a");
        ok.addObject().put("u", "a");
        inlineOk.putArray("logicalValidations").add("$u == \"a\"");

        // item 2: a related case run once per parent row; row x1 fails (500), row x2 passes
        ObjectNode parent = tc(a, "parentRows", "/echo", 3);
        parent.put("repeatScenarioProviderName", "people");
        parent.put("relatedTestName", "childRow");
        tc(a, "childRow", "/row/${uname}", 4);

        // and one whose rows all pass stays a single passed entry
        ObjectNode parentOk = tc(a, "parentRowsOk", "/echo", 5);
        parentOk.put("repeatScenarioProviderName", "people");
        parentOk.put("relatedTestName", "childRowOk");
        tc(a, "childRowOk", "/row/${uname}ok", 6);

        // an executor failure that is an Error (GatfAssert: unknown provider in the URL) fails the case, never drops it
        tc(a, "unknownProvider", "/echo/$_DPA_.n(\"nosuch\").w(0).pv(\"a\")", 7);
        ObjectNode unknownRows = tc(a, "unknownProviderRows", "/echo/$_DPA_.n(\"nosuch\").w(0).pv(\"a\")", 8);
        unknownRows.putArray("repeatScenarios").addObject().put("u", "a");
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

    private static JsonNode result(String name) throws IOException {
        File f = new File(OUT, "gatf-results.json");
        assertThat(f).isFile();
        JsonNode results = WorkflowContextHandler.OM.readTree(f);
        JsonNode t = null;
        int n = 0;
        for (JsonNode x : results.path("tests")) if (x.path("name").asText().equals(name)) { t = x; n++; }
        assertThat(t).as("%s in %s", name, results).isNotNull();
        assertThat(n).as("one gatf-results.json entry for " + name).isEqualTo(1);
        return t;
    }

    private static String junitCase(String name) throws IOException {
        String junit = Files.readString(new File(OUT, "gatf-junit.xml").toPath());
        assertThat(junit.split("name=\"" + name + "\"", -1).length - 1).as("one <testcase> for " + name + " in " + junit).isEqualTo(1);
        return junit.replaceAll("(?s).*?(<testcase[^>]*name=\"" + name + "\"[^>]*?(/>|>.*?</testcase>)).*", "$1");
    }

    @Test
    void inlineScenariosRunOncePerRowAndAreReported() throws IOException {
        List<JsonNode> rows = named("inlineRows");
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().map(n -> n.path("status").asText())).containsExactlyInAnyOrder("Success", "Failed");
        JsonNode bad = rows.stream().filter(n -> n.path("status").asText().equals("Failed")).findFirst().orElseThrow();
        assertThat(bad.path("error").asText()).contains("Logical Validation failed for ($u == \"a\")").contains("$u = \"b\"");
        assertThat(result("inlineRows").path("status").asText()).isEqualTo("failed");
        assertThat(junitCase("inlineRows")).contains("<failure");
        assertThat(CONSOLE).contains("rows-cases.json › inlineRows");
    }

    @Test
    void inlineScenariosThatAllPassArePassed() throws IOException {
        List<JsonNode> rows = named("inlineRowsPass");
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().map(n -> n.path("status").asText())).containsOnly("Success");
        assertThat(result("inlineRowsPass").path("status").asText()).isEqualTo("passed");
    }

    @Test
    void aRelatedCasePerParentRowIsOneEntryWithTheFirstFailingRowsVerdict() throws IOException {
        List<JsonNode> rows = named("childRow");
        assertThat(rows).as("data.json keeps one report per parent row").hasSize(2);
        assertThat(rows.stream().map(n -> n.path("status").asText())).containsExactlyInAnyOrder("Failed", "Success");
        assertThat(SEEN).contains("/row/x1", "/row/x2");
        JsonNode t = result("childRow");
        assertThat(t.path("status").asText()).as("not a flaky pass: %s", t).isEqualTo("failed");
        assertThat(t.path("attempts").asInt()).isEqualTo(1);
        assertThat(junitCase("childRow")).contains("<failure").doesNotContain("flakyFailure");
        assertThat(CONSOLE).doesNotContain("flaky").doesNotContain("retry #");
    }

    @Test
    void aRelatedCaseWhoseRowsAllPassIsOnePassedEntry() throws IOException {
        assertThat(named("childRowOk")).hasSize(2);
        JsonNode t = result("childRowOk");
        assertThat(t.path("status").asText()).isEqualTo("passed");
        assertThat(t.path("attempts").asInt()).isEqualTo(1);
    }

    @Test
    void anExecutorErrorFailsTheCaseWithItsReason() throws IOException {
        for (String c : List.of("unknownProvider", "unknownProviderRows")) {
            List<JsonNode> r = named(c);
            assertThat(r).hasSize(1);
            assertThat(r.get(0).path("status").asText()).isEqualTo("Failed");
            assertThat(r.get(0).path("error").asText()).contains("the case could not be executed");
            assertThat(result(c).path("status").asText()).isEqualTo("failed");
            assertThat(junitCase(c)).contains("<failure");
        }
    }

    @Test
    void noCaseIsMissingAndTheFailuresAreCounted() throws IOException {
        for (String c : List.of("inlineRows", "inlineRowsPass", "parentRows", "childRow", "parentRowsOk", "childRowOk",
                "unknownProvider", "unknownProviderRows")) result(c);
        // inlineRows, childRow, unknownProvider, unknownProviderRows
        assertThat(CONSOLE_FAILED).as(CONSOLE).isEqualTo(4);
        assertThat(RUN_ERROR).contains("testcases have failed");
    }
}

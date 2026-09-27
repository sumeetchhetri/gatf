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
package com.gatf.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ187: the MCP tools ({@link GatfMcpTools}) end to end through {@link McpServer#handleLine}:
 * {@code list_tests}, {@code lint}, {@code run} (a real child {@code gatf test} against a local
 * service), {@code get_report} on its results, and the error paths of {@code record},
 * {@code crawl} and {@code summarise_trace} (unknown sessions, paths outside the project root).
 */
class GatfMcpToolsIT {

    @TempDir static Path ROOT;
    static HttpServer svc;
    static McpServer server;
    static GatfMcpTools tools;
    static final ObjectMapper OM = new ObjectMapper();
    static final AtomicInteger ID = new AtomicInteger();

    @BeforeAll
    static void project() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ex -> {
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(ex.getRequestURI().getPath().equals("/bad") ? 500 : 200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        svc.start();
        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        ObjectNode cfg = OM.createObjectNode();
        cfg.put("baseUrl", "http://127.0.0.1:" + svc.getAddress().getPort());
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("concurrentUserSimulationNum", 0);
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        Files.writeString(ROOT.resolve("gatf-config.json"), OM.writeValueAsString(cfg));
        Files.writeString(tests.resolve("api.xml"), "<TestCases>\n  <TestCase>\n    <url>/ok</url>\n    <name>ok</name>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n  <TestCase>\n"
                + "    <url>/bad</url>\n    <name>bad</name>\n    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n"
                + "  </TestCase>\n</TestCases>\n");
        Files.writeString(tests.resolve("login.sel"), "// @smoke\nopen chrome\ngoto https://example.com\n");
        Files.writeString(tests.resolve("broken.sel"), "open chrome\nnotacommand %%% {{{\n");
        tools = new GatfMcpTools(ROOT, OM, new PrintStream(new ByteArrayOutputStream()));
        server = tools.register(new McpServer("gatf", "test", GatfMcpTools.INSTRUCTIONS));
    }

    @AfterAll
    static void stop() {
        if (tools != null) tools.close();
        if (svc != null) svc.stop(0);
    }

    /** tools/call → the tool's JSON result (structuredContent or the first text block), plus isError. */
    static JsonNode call(String tool, String argsJson) throws Exception {
        String req = "{\"jsonrpc\":\"2.0\",\"id\":" + ID.incrementAndGet() + ",\"method\":\"tools/call\",\"params\":{\"name\":\""
                + tool + "\",\"arguments\":" + argsJson + "}}";
        JsonNode resp = OM.readTree(server.handleLine(req));
        assertThat(resp.has("result")).as("%s -> %s", tool, resp).isTrue();
        return resp.get("result");
    }

    static String text(JsonNode result) {
        return result.path("content").get(0).path("text").asText();
    }

    @Test
    void toolsListAdvertisesEveryTool() throws Exception {
        JsonNode r = OM.readTree(server.handleLine("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"));
        String names = r.path("result").path("tools").findValuesAsText("name").toString();
        assertThat(names).contains("list_tests", "lint", "run", "get_report", "summarise_trace", "record", "crawl");
    }

    @Test
    void listTestsFindsUiAndApiTests() throws Exception {
        JsonNode r = call("list_tests", "{}");
        assertThat(r.path("isError").asBoolean()).isFalse();
        assertThat(text(r)).contains("login.sel").contains("api.xml");
        assertThat(text(call("list_tests", "{\"kind\":\"api\"}"))).contains("api.xml").doesNotContain("login.sel");
        assertThat(text(call("list_tests", "{\"grep\":\"smoke\"}"))).contains("login.sel");
        assertThat(call("list_tests", "{\"dir\":\"../..\"}").path("isError").asBoolean()).as("outside the root").isTrue();
    }

    @Test
    void lintReportsSuccessAndDiagnostics() throws Exception {
        JsonNode ok = call("lint", "{\"file\":\"tests/login.sel\"}");
        assertThat(text(ok)).contains("SUCCESS");
        JsonNode bad = call("lint", "{\"file\":\"tests/broken.sel\"}");
        assertThat(text(bad)).contains("FAILURE").contains("diagnostics");
        assertThat(call("lint", "{\"file\":\"tests/none.sel\"}").path("isError").asBoolean()).isTrue();
        assertThat(call("lint", "{}").path("isError").asBoolean()).as("file is required").isTrue();
    }

    @Test
    void runThenGetReport() throws Exception {
        JsonNode run = call("run", "{\"timeoutSec\":120,\"reporter\":\"json\"}");
        String t = text(run);
        assertThat(t).as(t).contains("\"exitCode\"");
        assertThat(OM.readTree(t).path("exitCode").asInt()).as("one case fails").isEqualTo(1);
        JsonNode report = call("get_report", "{}");
        assertThat(text(report)).as(text(report)).contains("bad");
        JsonNode all = call("get_report", "{\"status\":\"all\",\"limit\":5}");
        assertThat(text(all)).contains("ok");
    }

    @Test
    void sessionToolsRejectUnknownSessionsAndBadActions() throws Exception {
        assertThat(call("record", "{\"action\":\"steps\",\"sessionId\":\"nope\"}").path("isError").asBoolean()).isTrue();
        assertThat(call("record", "{\"action\":\"fly\"}").path("isError").asBoolean()).isTrue();
        assertThat(call("crawl", "{\"action\":\"status\",\"sessionId\":\"nope\"}").path("isError").asBoolean()).isTrue();
        assertThat(call("crawl", "{\"action\":\"result\"}").path("isError").asBoolean()).isTrue();
    }

    @Test
    void summariseTraceStaysInsideTheProject() throws Exception {
        assertThat(call("summarise_trace", "{\"path\":\"/etc/passwd\"}").path("isError").asBoolean()).isTrue();
        assertThat(call("summarise_trace", "{\"path\":\"out/none-trace.zip\"}").path("isError").asBoolean()).isTrue();
    }

    @Test
    void healWithoutAnAiConfigIsANotConfiguredClient() {
        assertThat(tools.healAi(null)).isNotNull();
        assertThat(tools.healAi("../outside.json")).isNotNull();
    }
}

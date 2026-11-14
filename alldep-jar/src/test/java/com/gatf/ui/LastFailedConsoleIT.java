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
package com.gatf.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.GatfPlugin;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.generator.core.GatfTestGeneratorUtil;
import com.gatf.ui.http.GatfHttpServer;

/**
 * Δ235 accept, console side: an Execute-view run with 2 failures writes gatf-results.json; {@code GET /api/last-failed}
 * previews those 2 (shape pinned like RestContractIT, against {@code LastFailedPreview} in api.ts); the Re-run failed
 * call ({@code PUT /execute?lastFailed=failed}, no files) runs exactly those 2 and merges them ({@code rerun: true}).
 */
class LastFailedConsoleIT {

    @TempDir static Path ROOT;
    static GatfHttpServer server;
    static com.sun.net.httpserver.HttpServer target;
    static String base;
    static final AtomicBoolean BROKEN = new AtomicBoolean(true);
    static final Map<String, AtomicInteger> HITS = new ConcurrentHashMap<>();
    static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    static final Path SNAPSHOT = Path.of("src/test/resources/contract/rest/last-failed.schema.json");

    @BeforeAll
    static void start() throws Exception {
        GatfConfigToolUtil.authSrc = null;
        target = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        target.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            HITS.computeIfAbsent(p, k -> new AtomicInteger()).incrementAndGet();
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(BROKEN.get() && !p.equals("/ok") ? 500 : 200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        target.start();
        String abs = ROOT.toAbsolutePath().toString();
        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", "http://127.0.0.1:" + target.getAddress().getPort());
        cfg.put("testCasesBasePath", abs);
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesBasePath", abs);
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("concurrentUserSimulationNum", 0);
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));
        StringBuilder x = new StringBuilder("<TestCases>\n");
        for (String n : new String[] { "ok", "orders", "cart" }) {
            x.append("  <TestCase>\n    <url>/").append(n).append("</url>\n    <name>").append(n)
                    .append("</name>\n    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n");
        }
        Files.writeString(tests.resolve("shop.xml"), x.append("</TestCases>\n").toString());

        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(abs);
        Function<String, GatfPlugin> f = type -> type.startsWith("executor") ? new GatfTestCaseExecutorUtil() : new GatfTestGeneratorUtil();
        server = GatfHttpServer.create("127.0.0.1", 0);
        server.addHttpHandler(new GatfPluginExecutionHandler(mojo, f), "/execute");
        server.addHttpHandler(new GatfApiHandler(mojo), "/api");
        server.start();
        base = "http://127.0.0.1:" + server.getPort();
    }

    @AfterAll
    static void stop() {
        if (server != null) server.shutdownNow();
        if (target != null) target.stop(0);
    }

    static HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30));
        b.method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
        return CLIENT.send(b.build(), BodyHandlers.ofString());
    }

    /** Polls /execute to the end; returns the last body. */
    static String runToEnd(String startQuery, String files) throws Exception {
        HttpResponse<String> s = send("PUT", "/execute?pluginType=executor-api" + startQuery, files);
        assertThat(s.body()).as("start").contains("Execution Started");
        long deadline = System.currentTimeMillis() + 60_000;
        String last = "";
        while (System.currentTimeMillis() < deadline) {
            last = send("GET", "/execute?pluginType=executor-api", null).body();
            if (last.contains("Execution completed") || last.contains("failed with Error")) return last;
            Thread.sleep(300);
        }
        throw new AssertionError("run did not end within 60s: " + last);
    }

    static JsonNode results() throws Exception {
        return WorkflowContextHandler.OM.readTree(ROOT.resolve("out").resolve("gatf-results.json").toFile());
    }

    @Test
    void reRunFailedFromTheConsoleRunsExactlyTheTwoFailures() throws Exception {
        BROKEN.set(true);
        String first = runToEnd("", "[\"shop.xml\"]");
        assertThat(first).contains("2 testcases have failed");
        assertThat(results().path("summary").path("failed").asInt()).as("a console run writes the CI results").isEqualTo(2);

        HttpResponse<String> pv = send("GET", "/api/last-failed", null);
        assertThat(pv.statusCode()).isEqualTo(200);
        JsonNode preview = WorkflowContextHandler.OM.readTree(pv.body());
        assertThat(preview.path("count").asInt()).isEqualTo(2);
        assertThat(preview.path("pluginType").asText()).isEqualTo("executor-api");
        assertThat(preview.path("apiFiles").toString()).isEqualTo("[\"shop.xml\"]");
        assertThat(RestContractIT.check("last-failed", preview, "LastFailedPreview")).isEmpty();
        String schema = WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter().writeValueAsString(RestContractIT.schema(preview)) + "\n";
        if (Boolean.getBoolean("gatf.golden.update")) Files.writeString(SNAPSHOT, schema);
        assertThat(schema).as("REST shape of /api/last-failed (refresh with -Dgatf.golden.update=true)").isEqualTo(Files.readString(SNAPSHOT));

        BROKEN.set(false);
        HITS.clear();
        String re = runToEnd("&lastFailed=failed", "[]");
        assertThat(re).contains("Execution completed");
        assertThat(HITS.keySet()).containsExactlyInAnyOrder("/orders", "/cart");
        JsonNode merged = results();
        assertThat(merged.path("tests").size()).isEqualTo(3);
        List<String> rerun = new ArrayList<>();
        for (JsonNode t : merged.path("tests")) if (t.path("rerun").asBoolean()) rerun.add(t.path("name").asText());
        assertThat(rerun).containsExactly("orders", "cart");
        assertThat(merged.path("summary").path("failed").asInt()).isZero();

        JsonNode after = WorkflowContextHandler.OM.readTree(send("GET", "/api/last-failed", null).body());
        assertThat(after.path("count").asInt()).isZero();
        HttpResponse<String> none = send("PUT", "/execute?pluginType=executor-api&lastFailed=failed", "[]");
        assertThat(none.body()).contains("no failed tests in ");
        assertThat(send("GET", "/api/last-failed?mode=sometimes", null).statusCode()).isEqualTo(400);
        assertThat(RestContractIT.check("last-failed", after, "LastFailedPreview")).isEmpty();
    }
}

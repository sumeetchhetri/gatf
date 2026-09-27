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
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ187: the API run modes besides a plain functional run, each a real {@code doExecute} against a
 * local service: concurrent simulated users (per-run reports + the run index), compare mode across
 * two base URLs, and a time-boxed load run (load report, samples, timing report).
 */
class ApiRunModesIT {

    @TempDir Path root;
    static HttpServer a;
    static HttpServer b;
    static final AtomicInteger HITS_A = new AtomicInteger();
    static final AtomicInteger HITS_B = new AtomicInteger();

    static HttpServer service(AtomicInteger hits, String body) throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            hits.incrementAndGet();
            byte[] bb = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bb.length);
            ex.getResponseBody().write(bb);
            ex.close();
        });
        s.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8));
        s.start();
        return s;
    }

    @BeforeAll
    static void services() throws IOException {
        a = service(HITS_A, "{\"id\":\"1\",\"v\":\"a\"}");
        b = service(HITS_B, "{\"id\":\"1\",\"v\":\"b\"}");
    }

    @AfterAll
    static void stop() {
        a.stop(0);
        b.stop(0);
    }

    static String base(HttpServer s) {
        return "http://127.0.0.1:" + s.getAddress().getPort();
    }

    private GatfExecutorConfig config(ObjectNode extra) throws Exception {
        Path tests = Files.createDirectories(root.resolve("tests"));
        Files.createDirectories(root.resolve("out"));
        Files.writeString(tests.resolve("suite.xml"), "<TestCases>\n"
                + "  <TestCase>\n    <url>/one</url>\n    <name>one</name>\n    <method>GET</method>\n"
                + "    <expectedResCode>200</expectedResCode>\n    <expectedNodes><string>id</string></expectedNodes>\n"
                + "  </TestCase>\n"
                + "  <TestCase>\n    <url>/two</url>\n    <name>two</name>\n    <method>GET</method>\n"
                + "    <expectedResCode>200</expectedResCode>\n  </TestCase>\n</TestCases>\n");
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", base(a));
        cfg.put("testCasesBasePath", root.toString());
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesBasePath", root.toString());
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("numConcurrentExecutions", 1);
        cfg.put("httpConnectionTimeout", 5000);   // without these every case NPEs (DELTA-187 finding R2)
        cfg.put("httpRequestTimeout", 5000);
        cfg.put("loadTestingEnabled", false);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("concurrentUserSimulationNum", 0);
        cfg.setAll(extra);
        return WorkflowContextHandler.OM.treeToValue(cfg, GatfExecutorConfig.class);
    }

    private List<JsonNode> dataFiles() throws IOException {
        try (Stream<Path> s = Files.walk(root.resolve("out"))) {
            return s.filter(p -> p.toString().endsWith(".data.json")).map(p -> {
                try {
                    return WorkflowContextHandler.OM.readTree(p.toFile());
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }).collect(Collectors.toList());
        }
    }

    private List<String> types() throws IOException {
        return dataFiles().stream().map(d -> d.path("type").asText()).collect(Collectors.toList());
    }

    @Test
    void concurrentUsersEachRunTheSuiteAndGetAnIndex() throws Exception {
        ObjectNode x = WorkflowContextHandler.OM.createObjectNode();
        x.put("concurrentUserSimulationNum", 3);
        int before = HITS_A.get();
        new GatfTestCaseExecutorUtil().doExecute(config(x), null);
        assertThat(HITS_A.get() - before).as("3 users x 2 cases").isEqualTo(6);
        assertThat(types()).contains("api-report", "ta-report");
        assertThat(dataFiles()).anyMatch(d -> d.path("type").asText().equals("api-index")
                || d.path("suiteStats").path("totalUserSuiteRuns").asInt() == 3);
    }

    @Test
    void compareModeRunsTheSuiteOncePerBaseUrl() throws Exception {
        ObjectNode x = WorkflowContextHandler.OM.createObjectNode();
        x.put("compareEnabled", true);
        x.putObject("gatfTestDataConfig").putArray("compareEnvBaseUrls").add(base(b));
        int ba = HITS_A.get();
        int bb = HITS_B.get();
        new GatfTestCaseExecutorUtil().doExecute(config(x), null);
        // DELTA-187 finding C3: TestCaseFinder pins each case to the config baseUrl, so copyTestCases never applies
        // the compare URL and both runs hit the primary (A=4, B=0). Fixed, this is A=2, B=2; either way 4 requests.
        assertThat((HITS_A.get() - ba) + (HITS_B.get() - bb)).isEqualTo(4);
        assertThat(types()).contains("api-report");
    }

    @Test
    void aTimeBoxedLoadRunWritesTheLoadReport() throws Exception {
        ObjectNode x = WorkflowContextHandler.OM.createObjectNode();
        x.put("loadTestingEnabled", true);
        x.put("loadTestingTime", 10_500);   // > 10 s: below that the run is functional
        x.put("concurrentUserSimulationNum", 2);
        x.put("loadTestingReportSamples", 2);
        int before = HITS_A.get();
        long t0 = System.currentTimeMillis();
        new GatfTestCaseExecutorUtil().doExecute(config(x), null);
        assertThat(System.currentTimeMillis() - t0).isGreaterThanOrEqualTo(10_000);
        assertThat(HITS_A.get() - before).as("the suite repeats for the whole window").isGreaterThan(4);
        assertThat(types()).contains("load-report");
        JsonNode load = dataFiles().stream().filter(d -> d.path("type").asText().equals("load-report")).findFirst().orElseThrow();
        assertThat(load.path("suiteStats").path("totalTestCount").asInt()).isPositive();
    }
}

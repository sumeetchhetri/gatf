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
package com.gatf.executor.distributed;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.WorkflowContextHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ187: a distributed API load run, in process: a {@link DistributedGatfListener} node (loopback,
 * shared secret) receives the context and its share of the simulated users from the coordinator's
 * {@code doExecute}, both drive the same local service, and the coordinator writes the distributed
 * load report naming the node.
 */
class DistributedLoadIT {

    @TempDir static Path ROOT;
    static Path NODE_DIR;   // separate from ROOT: node and coordinator each clean their own out/
    static HttpServer svc;
    static int nodePort;
    static final AtomicInteger HITS = new AtomicInteger();
    static final ConcurrentHashMap<String, Boolean> PEERS = new ConcurrentHashMap<>();

    static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    @BeforeAll
    static void serviceAndNode() throws Exception {
        System.setProperty("gatf.dist.bind", "127.0.0.1");
        System.setProperty("gatf.dist.secret", "it-shared-secret");
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ex -> {
            HITS.incrementAndGet();
            PEERS.put(Thread.currentThread().getName(), true);
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        svc.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8));
        svc.start();

        NODE_DIR = Files.createTempDirectory("gatf-dist-node");
        Files.createDirectories(NODE_DIR.resolve("out"));
        nodePort = freePort();
        Thread node = new Thread(() -> {
            try {
                DistributedGatfListener.main(new String[] {"-listener", String.valueOf(nodePort), NODE_DIR.toString()});
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "gatf-dist-node");
        node.setDaemon(true);   // the listener accepts forever; it ends with the test JVM
        node.start();
        long deadline = System.currentTimeMillis() + 10_000;
        while (true) {
            try (Socket probe = new Socket("127.0.0.1", nodePort)) {
                break;
            } catch (IOException notYet) {
                if (System.currentTimeMillis() > deadline) throw new AssertionError("listener did not start");
                Thread.sleep(50);
            }
        }
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
        org.apache.commons.io.FileUtils.deleteQuietly(NODE_DIR.toFile());
        System.clearProperty("gatf.dist.bind");
        System.clearProperty("gatf.dist.secret");
    }

    @Test
    void aLoadRunIsSplitBetweenTheCoordinatorAndANode() throws Exception {
        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));
        Files.writeString(tests.resolve("load.xml"), "<TestCases>\n  <TestCase>\n    <url>/one</url>\n    <name>one</name>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n</TestCases>\n");
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", "http://127.0.0.1:" + svc.getAddress().getPort());
        cfg.put("testCasesBasePath", ROOT.toString());
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesBasePath", ROOT.toString());
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("numConcurrentExecutions", 1);
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("loadTestingEnabled", true);
        cfg.put("loadTestingTime", 10_500);
        cfg.put("loadTestingReportSamples", 2);
        cfg.put("concurrentUserSimulationNum", 4);
        cfg.put("javaVersion", System.getProperty("java.version"));   // the node NPEs without it (finding R2)
        cfg.put("distributedLoadTests", true);
        cfg.putArray("distributedNodes").add("127.0.0.1@" + nodePort);
        GatfExecutorConfig c = WorkflowContextHandler.OM.treeToValue(cfg, GatfExecutorConfig.class);

        new GatfTestCaseExecutorUtil().doExecute(c, null);

        assertThat(HITS.get()).isGreaterThan(4);
        List<JsonNode> data;
        try (Stream<Path> s = Files.walk(ROOT.resolve("out"))) {
            data = s.filter(p -> p.toString().endsWith(".data.json")).map(p -> {
                try {
                    return WorkflowContextHandler.OM.readTree(p.toFile());
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }).collect(Collectors.toList());
        }
        // the distributed final report is a load-report that names the nodes (LoadReportData.nodes/nodeurls)
        JsonNode dist = data.stream().filter(d -> d.path("type").asText().equals("load-report") && d.path("nodes").size() > 0)
                .findFirst().orElseThrow(() -> new AssertionError("no load-report with nodes in " + data.stream()
                        .map(d -> d.path("type").asText()).collect(Collectors.toList())));
        assertThat(dist.path("nodes").toString()).as("the node is named in the report").contains("127.0.0.1");
        assertThat(dist.path("nodeurls").size()).isEqualTo(dist.path("nodes").size());
        assertThat(dist.path("suiteStats").path("totalTestCount").asInt()).isPositive();
    }
}

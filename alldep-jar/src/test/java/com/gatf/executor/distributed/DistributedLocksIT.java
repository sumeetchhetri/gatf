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

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.order.LeaseTable;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ236: {@code "locks"} on a distributed run: the simulated users are split between the coordinator and a loopback
 * {@link DistributedGatfListener} node (a 10.5 s load run: API runs are distributed only as load runs); the node leases the lock from the coordinator over the run's own connection
 * (LEASE_REQ / LEASE_RES between the load-report frames), the run still completes, and the locked requests never overlap.
 */
class DistributedLocksIT {

    @TempDir static Path ROOT;
    static Path NODE_DIR;
    static HttpServer svc;
    static int nodePort;
    static final List<long[]> LOCKED = Collections.synchronizedList(new ArrayList<long[]>());

    @BeforeAll
    static void serviceAndNode() throws Exception {
        System.setProperty("gatf.dist.bind", "127.0.0.1");
        System.setProperty("gatf.dist.secret", "it-shared-secret");
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ex -> {
            long start = System.nanoTime();
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            LOCKED.add(new long[] { start, System.nanoTime() });
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        svc.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8));
        svc.start();
        NODE_DIR = Files.createTempDirectory("gatf-dist-lock-node");
        Files.createDirectories(NODE_DIR.resolve("out"));
        try (ServerSocket s = new ServerSocket(0)) {
            nodePort = s.getLocalPort();
        }
        Thread node = new Thread(() -> {
            try {
                DistributedGatfListener.main(new String[] {"-listener", String.valueOf(nodePort), NODE_DIR.toString()});
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "gatf-dist-lock-node");
        node.setDaemon(true);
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
    void lockedCasesNeverOverlapAcrossCoordinatorAndNode() throws Exception {
        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));
        Files.writeString(tests.resolve("locked.json"), "[{\"url\":\"/locked\",\"name\":\"locked\",\"method\":\"GET\","
                + "\"expectedResCode\":200,\"locks\":[\"shared-account\"]}]");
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
        cfg.put("loadTestingEnabled", true);   // API runs are distributed only as load runs (> 10 s)
        cfg.put("loadTestingTime", 10_500);
        cfg.put("loadTestingReportSamples", 2);
        cfg.put("concurrentUserSimulationNum", 4);
        cfg.put("javaVersion", System.getProperty("java.version"));
        cfg.put("distributedLoadTests", true);
        cfg.putArray("distributedNodes").add("127.0.0.1@" + nodePort);
        GatfExecutorConfig c = WorkflowContextHandler.OM.treeToValue(cfg, GatfExecutorConfig.class);

        long grantsBefore = LeaseTable.COORDINATOR.remoteGrants();
        new GatfTestCaseExecutorUtil().doExecute(c, null);

        assertThat(LOCKED.size()).as("every user ran the locked case").isGreaterThanOrEqualTo(4);
        List<long[]> s = new ArrayList<long[]>(LOCKED);
        s.sort((x, y) -> Long.compare(x[0], y[0]));
        for (int i = 1; i < s.size(); i++) {
            assertThat(s.get(i)[0]).as("locked request %d starts after the previous one ended", i).isGreaterThanOrEqualTo(s.get(i - 1)[1]);
        }
        assertThat(LeaseTable.COORDINATOR.remoteGrants() - grantsBefore).as("the node leased the lock over the wire").isPositive();
        assertThat(LeaseTable.COORDINATOR.holder("shared-account", System.currentTimeMillis())).as("and gave it back").isNull();
    }
}

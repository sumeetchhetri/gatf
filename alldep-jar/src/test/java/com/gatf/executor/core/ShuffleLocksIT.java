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

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.order.RunOrder;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ236: {@code --shuffle} and {@code "locks"} through a real {@code doExecute} against a local service that records
 * when each request arrives and leaves.
 */
class ShuffleLocksIT {

    @TempDir Path root;
    static HttpServer svc;
    static final List<String> PATHS = Collections.synchronizedList(new ArrayList<String>());
    static final List<long[]> LOCKED = Collections.synchronizedList(new ArrayList<long[]>());
    static final AtomicInteger FREE_INSIDE = new AtomicInteger(), FREE_MAX = new AtomicInteger();

    @BeforeAll
    static void service() throws IOException {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            PATHS.add(p);
            long start = System.nanoTime();
            try {
                if (p.equals("/locked")) {
                    Thread.sleep(60);
                } else if (p.equals("/free")) {
                    FREE_MAX.accumulateAndGet(FREE_INSIDE.incrementAndGet(), Math::max);
                    Thread.sleep(150);
                    FREE_INSIDE.decrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (p.equals("/locked")) LOCKED.add(new long[] { start, System.nanoTime() });
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        svc.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(16));
        svc.start();
    }

    @AfterAll
    static void stop() {
        svc.stop(0);
    }

    @AfterEach
    void noShuffle() {
        RunOrder.set(null);
    }

    private GatfExecutorConfig config(int users) throws Exception {
        Files.createDirectories(root.resolve("out"));
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", "http://127.0.0.1:" + svc.getAddress().getPort());
        cfg.put("testCasesBasePath", root.toString());
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesBasePath", root.toString());
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("numConcurrentExecutions", 1);
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        cfg.put("loadTestingEnabled", false);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("concurrentUserSimulationNum", users);
        return WorkflowContextHandler.OM.treeToValue(cfg, GatfExecutorConfig.class);
    }

    private static String xmlCase(String name, String extra) {
        return "  <TestCase" + extra + ">\n    <url>/" + name + "</url>\n    <name>" + name + "</name>\n    <method>GET</method>\n"
                + "    <expectedResCode>200</expectedResCode>\n  </TestCase>\n";
    }

    /** The card's accept for API cases: four simulated users, the locked case never overlaps itself; the free one does. */
    @Test
    void aLockedCaseNeverOverlapsAcrossFourUsers() throws Exception {
        Path tests = Files.createDirectories(root.resolve("tests"));
        Files.writeString(tests.resolve("a-free.xml"), "<TestCases>\n" + xmlCase("free", "") + "</TestCases>\n");
        // JSON form: "locks": ["name"]
        Files.writeString(tests.resolve("b-locked.json"), "[{\"url\":\"/locked\",\"name\":\"locked\",\"method\":\"GET\","
                + "\"expectedResCode\":200,\"locks\":[\"db\"]}]");
        // XML form, a second case on the same lock in another file
        Files.writeString(tests.resolve("c-locked.xml"), "<TestCases>\n  <TestCase>\n    <url>/locked</url>\n    <name>locked-too</name>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n    <locks><string>db</string></locks>\n"
                + "  </TestCase>\n</TestCases>\n");
        LOCKED.clear();
        FREE_MAX.set(0);
        new GatfTestCaseExecutorUtil().doExecute(config(4), null);

        assertThat(LOCKED).as("4 users x 2 locked cases").hasSize(8);
        List<long[]> s = new ArrayList<long[]>(LOCKED);
        s.sort((x, y) -> Long.compare(x[0], y[0]));
        for (int i = 1; i < s.size(); i++) {
            assertThat(s.get(i)[0]).as("locked request %d starts after the previous one ended", i).isGreaterThanOrEqualTo(s.get(i - 1)[1]);
        }
        assertThat(FREE_MAX.get()).as("the unlocked case still ran concurrently").isGreaterThan(1);
    }

    private List<String> runOnce(Long seed) throws Exception {
        RunOrder.set(seed);
        PATHS.clear();
        new GatfTestCaseExecutorUtil().doExecute(config(0), null);
        return new ArrayList<String>(PATHS);
    }

    @Test
    void theSameSeedReplaysTheSameOrderAndSequencesStayLast() throws Exception {
        Path tests = Files.createDirectories(root.resolve("tests"));
        for (String f : new String[] { "a", "b", "c" }) {
            StringBuilder x = new StringBuilder("<TestCases>\n");
            for (int i = 1; i <= 3; i++) x.append(xmlCase(f + i, ""));
            Files.writeString(tests.resolve(f + ".xml"), x.append("</TestCases>\n").toString());
        }
        Files.writeString(tests.resolve("z-seq.xml"), "<TestCases>\n" + xmlCase("s1", " sequence=\"1\"") + xmlCase("s2", " sequence=\"2\"") + "</TestCases>\n");

        List<String> plain = runOnce(null);
        assertThat(plain).hasSize(11);
        List<String> first = runOnce(42L), second = runOnce(42L);
        assertThat(second).isEqualTo(first);
        assertThat(first).containsExactlyInAnyOrderElementsOf(plain);
        assertThat(first.subList(9, 11)).as("explicit sequences keep their order").containsExactly("/s1", "/s2");
        boolean differs = false;
        for (long seed = 1; seed <= 6 && !differs; seed++) differs = !runOnce(seed).equals(plain);
        assertThat(differs).as("some seed changes the order").isTrue();
        // each file's cases stay together
        List<String> files = new ArrayList<String>();
        for (String p : first.subList(0, 9)) {
            String f = p.substring(1, 2);
            if (files.isEmpty() || !files.get(files.size() - 1).equals(f)) files.add(f);
        }
        assertThat(files).hasSize(3).containsExactlyInAnyOrderElementsOf(Arrays.asList("a", "b", "c"));
    }

    @Test
    void anInvalidLockNameStopsTheRunBeforeAnyRequest() throws Exception {
        Path tests = Files.createDirectories(root.resolve("tests"));
        Files.writeString(tests.resolve("bad.json"), "[{\"url\":\"/free\",\"name\":\"ok\",\"method\":\"GET\",\"expectedResCode\":200},"
                + "{\"url\":\"/locked\",\"name\":\"bad\",\"method\":\"GET\",\"expectedResCode\":200,\"locks\":[\"my lock\"]}]");
        PATHS.clear();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new GatfTestCaseExecutorUtil().doExecute(config(0), null))
                .hasStackTraceContaining("Test case bad (bad.json): Invalid lock name 'my lock'");
        assertThat(PATHS).isEmpty();
    }

    @Test
    void aWorkflowOrderIsNotShuffled() throws Exception {
        Path tests = Files.createDirectories(root.resolve("tests"));
        Files.writeString(tests.resolve("a.xml"), "<TestCases>\n" + xmlCase("w1", "") + xmlCase("w2", "") + xmlCase("w3", "") + xmlCase("w4", "") + "</TestCases>\n");
        GatfExecutorConfig c = config(0);
        c.setOrderByFileName(true);
        RunOrder.set(null);
        PATHS.clear();
        new GatfTestCaseExecutorUtil().doExecute(c, null);
        List<String> plain = new ArrayList<String>(PATHS);
        for (long seed = 1; seed <= 4; seed++) {
            RunOrder.set(seed);
            PATHS.clear();
            GatfExecutorConfig w = config(0);
            w.setOrderByFileName(true);
            new GatfTestCaseExecutorUtil().doExecute(w, null);
            assertThat(PATHS).isEqualTo(plain);
        }
    }
}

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
package com.gatf.generator.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.WorkflowContextHandler;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ235 accept: a suite with 2 failures, then {@code gatf test --last-failed} runs exactly those 2 (the fake service
 * counts its hits), merges them into the report ({@code rerun: true}), and a second re-run finds nothing to do.
 * One child JVM per call, as in GatfCliIT.
 */
class LastFailedCliIT {

    @TempDir static Path PROJECT;
    static HttpServer svc;
    static final AtomicBoolean BROKEN = new AtomicBoolean(true);
    static final Map<String, AtomicInteger> HITS = new ConcurrentHashMap<>();

    record Run(int exit, String out, String err) {}

    @BeforeAll
    static void project() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            HITS.computeIfAbsent(p, k -> new AtomicInteger()).incrementAndGet();
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            boolean fail = BROKEN.get() && (p.equals("/orders") || p.equals("/cart"));
            ex.sendResponseHeaders(fail ? 500 : 200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        svc.start();
        Path tests = Files.createDirectories(PROJECT.resolve("tests"));
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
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
        Files.writeString(PROJECT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));
        Files.writeString(tests.resolve("shop.xml"), "<TestCases>\n"
                + tc("/users", "users") + tc("/orders", "orders") + tc("/cart", "cart") + tc("/health", "health") + "</TestCases>\n");
    }

    static String tc(String url, String name) {
        return "  <TestCase>\n    <url>" + url + "</url>\n    <name>" + name + "</name>\n    <method>GET</method>\n"
                + "    <expectedResCode>200</expectedResCode>\n  </TestCase>\n";
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
    }

    static Run cli(File dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (a.startsWith("-javaagent:") && a.contains("jacoco")) cmd.add(a);
        }
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add("com.gatf.generator.core.GatfCli");
        cmd.addAll(List.of(args));
        Path out = Files.createTempFile("gatf-lf", ".out");
        Path err = Files.createTempFile("gatf-lf", ".err");
        try {
            Process p = new ProcessBuilder(cmd).directory(dir).redirectOutput(out.toFile()).redirectError(err.toFile())
                    .redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null"))).start();
            assertThat(p.waitFor(180, TimeUnit.SECONDS)).as("gatf %s finished", String.join(" ", args)).isTrue();
            return new Run(p.exitValue(), Files.readString(out), Files.readString(err));
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    static JsonNode results() throws Exception {
        return new ObjectMapper().readTree(PROJECT.resolve("out").resolve("gatf-results.json").toFile());
    }

    static JsonNode test(JsonNode r, String name) {
        for (JsonNode t : r.path("tests")) if (t.path("name").asText().equals(name)) return t;
        return null;
    }

    @Test
    void lastFailedRunsExactlyTheTwoFailuresThenFindsNothing() throws Exception {
        BROKEN.set(true);
        Run first = cli(PROJECT.toFile(), "test", "gatf-config.json", "--reporter", "junit,json");
        assertThat(first.exit).as("%s%n%s", first.out, first.err).isEqualTo(1);
        assertThat(results().path("summary").path("failed").asInt()).isEqualTo(2);
        Files.copy(PROJECT.resolve("out/gatf-junit.xml"), PROJECT.resolve("first-junit.xml"));

        BROKEN.set(false);
        HITS.clear();
        Run re = cli(PROJECT.toFile(), "test", "gatf-config.json", "--last-failed", "--reporter", "junit,json");
        assertThat(re.exit).as("%s%n%s", re.out, re.err).isZero();
        assertThat(re.out).contains("Re-running 2 failed tests (2 API cases) from ");
        assertThat(HITS.keySet()).containsExactlyInAnyOrder("/orders", "/cart");
        JsonNode merged = results();
        assertThat(merged.path("tests").size()).isEqualTo(4);
        assertThat(test(merged, "orders").path("rerun").asBoolean()).isTrue();
        assertThat(test(merged, "cart").path("status").asText()).isEqualTo("passed");
        assertThat(test(merged, "users").has("rerun")).isFalse();
        assertThat(merged.path("summary").path("passed").asInt()).isEqualTo(4);
        assertThat(merged.path("summary").path("failed").asInt()).isZero();
        assertThat(merged.path("summary").path("rerun").path("tests").asInt()).isEqualTo(2);

        HITS.clear();
        Run none = cli(PROJECT.toFile(), "test", "gatf-config.json", "--last-failed");
        assertThat(none.exit).as("%s%n%s", none.out, none.err).isZero();
        assertThat(none.out).contains("no failed tests in ");
        assertThat(HITS).isEmpty();

        // the first run's JUnit file still names the two failures; a re-run that fails again exits 1
        BROKEN.set(true);
        HITS.clear();
        Run fromJunit = cli(PROJECT.toFile(), "test", "gatf-config.json", "--last-failed", "--from", "first-junit.xml");
        assertThat(fromJunit.exit).as("%s%n%s", fromJunit.out, fromJunit.err).isEqualTo(1);
        assertThat(HITS.keySet()).containsExactlyInAnyOrder("/orders", "/cart");
    }

    @Test
    void aMissingReportExitsTwo() throws Exception {
        Path empty = Files.createDirectories(PROJECT.resolve("fresh"));
        Files.copy(PROJECT.resolve("gatf-config.json"), empty.resolve("gatf-config.json"));
        Run r = cli(empty.toFile(), "test", "--last-failed");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isEqualTo(2);
        assertThat(r.err).contains("gatf test --last-failed: no report at ").contains("--from");
        Run bad = cli(empty.toFile(), "test", "--last-failed=sometimes");
        assertThat(bad.exit).isEqualTo(1);
        assertThat(bad.err).contains("failed or warned");
    }
}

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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.WorkflowContextHandler;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ175 end to end: {@code gatf test --matrix} on a real API project (3 environment profiles × 2 data rows), each row a
 * real {@code gatf test} JVM against a local service. The data row's {@code path} drives the request URL, so the
 * {@code missing} rows fail and the others pass; then a sharded run and {@code gatf merge-reports}.
 */
class MatrixCliIT {

    @TempDir static Path ROOT;
    static HttpServer svc;
    static final List<String> HITS = java.util.Collections.synchronizedList(new ArrayList<String>());

    record Run(int exit, String out, String err) {}

    static Path project(String name) throws Exception {
        Path p = Files.createDirectories(ROOT.resolve(name));
        Path tests = Files.createDirectories(p.resolve("tests"));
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
        ArrayNode profiles = cfg.putArray("profiles");
        for (String env : new String[] { "dev", "staging", "prod" }) {
            ObjectNode pr = profiles.addObject();
            pr.put("name", env);
            pr.putObject("overrides").put("baseUrl", "http://127.0.0.1:" + svc.getAddress().getPort() + "/" + env);
        }
        Files.writeString(p.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));
        Files.writeString(tests.resolve("rows.xml"), "<TestCases>\n  <TestCase>\n    <url>/${path}</url>\n    <name>fetch</name>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n</TestCases>\n");
        Files.writeString(p.resolve("matrix.json"), "{\"profiles\": [\"dev\", \"staging\", \"prod\"],\n"
                + " \"data\": {\"rows\": [{\"path\": \"ok\"}, {\"path\": \"missing\"}]}}\n");
        return p;
    }

    @BeforeAll
    static void service() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ex -> {
            HITS.add(ex.getRequestURI().getPath());
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(ex.getRequestURI().getPath().endsWith("/missing") ? 404 : 200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        svc.start();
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
        Path out = Files.createTempFile("gatf-cli", ".out");
        Path err = Files.createTempFile("gatf-cli", ".err");
        try {
            Process p = new ProcessBuilder(cmd).directory(dir).redirectOutput(out.toFile()).redirectError(err.toFile())
                    .redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null"))).start();
            assertThat(p.waitFor(600, TimeUnit.SECONDS)).as("gatf %s finished", String.join(" ", args)).isTrue();
            return new Run(p.exitValue(), Files.readString(out), Files.readString(err));
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    @Test
    void aThreeByTwoMatrixRunsSixRowsAndTheFailingRowsDontStopTheOthers() throws Exception {
        Path p = project("full");
        HITS.clear();
        Run r = cli(p.toFile(), "test", "gatf-config.json", "--matrix", "matrix.json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isEqualTo(1);   // the three "missing" rows fail
        JsonNode res = WorkflowContextHandler.OM.readTree(p.resolve("out/gatf-results.json").toFile());
        assertThat(res.path("summary").path("matrix").path("rows")).as(r.out).hasSize(6);
        assertThat(res.path("summary").path("total").asInt()).isEqualTo(6);
        assertThat(res.path("summary").path("failed").asInt()).isEqualTo(3);
        Set<String> rows = new HashSet<String>();
        for (JsonNode t : res.path("tests")) {
            rows.add(t.path("matrixRow").asText());
            assertThat(t.path("status").asText()).isEqualTo(t.path("row").asText().equals("2") ? "failed" : "passed");
        }
        assertThat(rows).containsExactlyInAnyOrder("dev.r1", "dev.r2", "staging.r1", "staging.r2", "prod.r1", "prod.r2");
        for (String id : rows) assertThat(p.resolve("out/matrix/row-" + id + "/gatf-results.json")).exists();
        // each row ran against its own profile's base URL with its own data row
        assertThat(HITS).contains("/dev/ok", "/dev/missing", "/staging/ok", "/staging/missing", "/prod/ok", "/prod/missing");
        assertThat(Files.readString(p.resolve("out/gatf-junit.xml"))).contains("[staging/row 2]");

        // Δ190: gatf docs --data-rows expand turns the matrix run into one case per row
        Run d = cli(p.toFile(), "docs", "gatf-config.json", "-o", "docs-out", "--format", "csv", "--results", "out/gatf-results.json", "--data-rows", "expand");
        assertThat(d.exit).as("%s%n%s", d.out, d.err).isZero();
        assertThat(d.out).contains("Documented 6 test case(s)");
    }

    @Test
    void aFilterThatMatchesNoTestInAnyRowExitsTwo() throws Exception {
        // Δ240c: every row ran nothing, so the matrix ran nothing: exit 2, not 1
        Path p = project("nomatch");
        Run r = cli(p.toFile(), "test", "gatf-config.json", "--matrix", "profiles=dev,staging", "--grep", "no-such-test-anywhere");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isEqualTo(2);
    }

    @Test
    void shardsSplitTheRowsAndMergeReportsJoinsThem() throws Exception {
        Path a = project("shard1"), b = project("shard2");
        Run r1 = cli(a.toFile(), "test", "gatf-config.json", "--matrix", "profiles=dev,staging,prod", "--shard", "1/2");
        Run r2 = cli(b.toFile(), "test", "gatf-config.json", "--matrix", "profiles=dev,staging,prod", "--shard", "2/2");
        // no data axis: ${path} is unset, so the request fails or passes the same way on every row; only the split matters
        JsonNode j1 = WorkflowContextHandler.OM.readTree(a.resolve("out/gatf-results.json").toFile());
        JsonNode j2 = WorkflowContextHandler.OM.readTree(b.resolve("out/gatf-results.json").toFile());
        Set<String> s1 = new HashSet<String>(), s2 = new HashSet<String>();
        for (JsonNode t : j1.path("summary").path("matrix").path("rows")) s1.add(t.path("matrixRow").asText());
        for (JsonNode t : j2.path("summary").path("matrix").path("rows")) s2.add(t.path("matrixRow").asText());
        assertThat(s1).as(r1.out + r1.err).doesNotContainAnyElementsOf(s2);
        Set<String> all = new HashSet<String>(s1);
        all.addAll(s2);
        assertThat(all).as(r2.out + r2.err).containsExactlyInAnyOrder("dev", "staging", "prod");
        Run m = cli(ROOT.toFile(), "merge-reports", "shard1/out", "shard2/out", "-o", "merged");
        JsonNode merged = WorkflowContextHandler.OM.readTree(ROOT.resolve("merged/gatf-results.json").toFile());
        assertThat(merged.path("tests")).as(m.out + m.err).hasSize(3);
    }

    @Test
    void badMatrixArgumentsExitOneBeforeAnyRow() throws Exception {
        Path p = project("bad");
        Run r = cli(p.toFile(), "test", "gatf-config.json", "--matrix", "profiles=qa");
        assertThat(r.exit).isEqualTo(1);
        assertThat(r.err).contains("unknown environment profile 'qa'");
        assertThat(p.resolve("out/matrix")).doesNotExist();
        Run w = cli(p.toFile(), "test", "gatf-config.json", "--matrix", "profiles=dev", "--watch");
        assertThat(w.exit).isEqualTo(1);
        assertThat(w.err).contains("--matrix and --watch");
    }
}

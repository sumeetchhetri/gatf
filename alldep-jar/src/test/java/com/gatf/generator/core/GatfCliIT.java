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

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.WorkflowContextHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ187: {@code GatfCli.main} dispatch, one child JVM per call (main ends in {@code System.exit}).
 * Each subcommand is reached and its exit code checked: usage, {@code -executor} / {@code test}
 * against a local fake service (pass, fail, bad filter), {@code docs}, {@code import},
 * {@code export}, {@code plan}, {@code generate}, {@code merge-reports}, {@code mcp} and
 * {@code -validate-sel}. The child inherits this JVM's JaCoCo agent, so its lines count.
 */
class GatfCliIT {

    @TempDir static Path PROJECT;
    static HttpServer svc;

    record Run(int exit, String out, String err) {}

    @BeforeAll
    static void project() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ex -> {
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(ex.getRequestURI().getPath().equals("/missing") ? 404 : 200, b.length);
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
        Files.writeString(tests.resolve("smoke.xml"), "<TestCases>\n  <TestCase>\n    <url>/ok</url>\n    <name>ok</name>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n"
                + "  <TestCase>\n    <url>/ok2</url>\n    <name>tagged</name>\n    <description>@slow</description>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n</TestCases>\n");
        Path failing = Files.createDirectories(PROJECT.resolve("failing").resolve("tests"));
        ObjectNode fcfg = cfg.deepCopy();
        Files.writeString(PROJECT.resolve("failing").resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(fcfg));
        Files.writeString(failing.resolve("bad.xml"), "<TestCases>\n  <TestCase>\n    <url>/missing</url>\n    <name>nope</name>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n</TestCases>\n");
        Files.writeString(PROJECT.resolve("ok.sel"), "open chrome\ngoto https://example.com\n");
        Files.writeString(PROJECT.resolve("broken.sel"), "open chrome\nnotacommand %%% {{{\n");
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
    }

    static Run cli(File dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (a.startsWith("-javaagent:") && a.contains("jacoco")) cmd.add(a);   // keep coverage of the child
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
            assertThat(p.waitFor(180, TimeUnit.SECONDS)).as("gatf %s finished", String.join(" ", args)).isTrue();
            return new Run(p.exitValue(), Files.readString(out), Files.readString(err));
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    @Test
    void noArgumentsPrintsUsageAndExitsOne() throws Exception {
        Run r = cli(PROJECT.toFile());
        assertThat(r.exit).isEqualTo(1);
        assertThat(r.out + r.err).contains("-validate-sel");
    }

    @Test
    void anUnknownCommandPrintsUsage() throws Exception {
        Run r = cli(PROJECT.toFile(), "frobnicate");
        assertThat(r.exit).isEqualTo(1);
        assertThat(r.out + r.err).contains("java -jar");
    }

    @Test
    void executorRunsAPassingSuiteAndWritesCiReports() throws Exception {
        Run r = cli(PROJECT.toFile(), "-executor", "gatf-config.json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
        assertThat(PROJECT.resolve("out")).isDirectory();
    }

    @Test
    void testFailsWithExitOneWhenACaseFails() throws Exception {
        Run r = cli(PROJECT.resolve("failing").toFile(), "test", "gatf-config.json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isEqualTo(1);
    }

    @Test
    void testRejectsAnInvalidGrepAndExitsTwoWhenNothingMatches() throws Exception {
        Run bad = cli(PROJECT.toFile(), "test", "gatf-config.json", "--grep", "([");
        assertThat(bad.exit).isEqualTo(1);
        assertThat(bad.err).contains("gatf test:");
        Run none = cli(PROJECT.toFile(), "test", "gatf-config.json", "--grep", "no-such-test-anywhere");
        assertThat(none.exit).as("Δ240c: nothing matched = nothing ran%n%s%n%s", none.out, none.err).isEqualTo(2);
    }

    @Test
    void testWithAGrepRunsTheMatchingCase() throws Exception {
        Run r = cli(PROJECT.toFile(), "test", "gatf-config.json", "--grep", "tagged", "--reporter", "json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
    }

    @Test
    void validateSelExitsZeroForAValidScriptAndOneForABrokenOne() throws Exception {
        // DELTA-187 finding CLI1 (fixed in Δ240c, see ConfigPathsCliIT): a bare file name now resolves under the given workdir
        Run ok = cli(PROJECT.toFile(), "-validate-sel", PROJECT.resolve("ok.sel").toString(), "gatf-config.json", PROJECT.toString());
        assertThat(ok.exit).as("%s%n%s", ok.out, ok.err).isZero();
        Run broken = cli(PROJECT.toFile(), "-validate-sel", PROJECT.resolve("broken.sel").toString(), "gatf-config.json", PROJECT.toString());
        assertThat(broken.exit).isEqualTo(1);
        assertThat(broken.err).contains("Validation failed");
    }

    @Test
    void subcommandsWithBadArgumentsExitNonZero() throws Exception {
        for (String sub : new String[] {"docs", "import", "export", "plan", "generate", "merge-reports"}) {
            Run r = cli(PROJECT.toFile(), sub, "--no-such-flag");
            assertThat(r.exit).as("gatf %s --no-such-flag: %s%s", sub, r.out, r.err).isNotZero();
        }
    }

    @Test
    void mergeReportsMergesShardDirectories() throws Exception {
        Path shard1 = PROJECT.resolve("shard1");
        Path shard2 = PROJECT.resolve("shard2");
        for (Path shard : new Path[] {shard1, shard2}) {
            Files.createDirectories(shard.resolve("tests"));
            Files.copy(PROJECT.resolve("gatf-config.json"), shard.resolve("gatf-config.json"));
            Files.copy(PROJECT.resolve("tests/smoke.xml"), shard.resolve("tests/smoke.xml"));
            Run r = cli(shard.toFile(), "test", "gatf-config.json", "--reporter", "json");
            assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
            assertThat(shard.resolve("out/gatf-results.json")).exists();
        }
        Run r = cli(PROJECT.toFile(), "merge-reports", "shard1/out", "shard2/out", "-o", "merged");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
        assertThat(PROJECT.resolve("merged/gatf-results.json")).exists();
        assertThat(Files.readString(PROJECT.resolve("merged/gatf-results.json"))).contains("\"total\"");
        Run missing = cli(PROJECT.toFile(), "merge-reports", "no-such-dir", "-o", "merged2");
        assertThat(missing.exit).isNotZero();
    }

    @Test
    void docsWritesTestDocumentsForTheProject() throws Exception {
        Run r = cli(PROJECT.toFile(), "docs", "gatf-config.json", "-o", "docs-out", "--format", "csv");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
        try (java.util.stream.Stream<Path> s = Files.list(PROJECT.resolve("docs-out"))) {
            assertThat(s.map(x -> x.getFileName().toString())).anyMatch(n -> n.endsWith(".csv"));
        }
    }

    @Test
    void importConvertsACurlCommandIntoATestCaseFile() throws Exception {
        Files.writeString(PROJECT.resolve("req.curl"), "curl -X POST http://127.0.0.1:1/things -H 'Content-Type: application/json' -d '{\"a\":1}'\n");
        Run r = cli(PROJECT.toFile(), "import", "curl", "req.curl", "-o", "tests/imported.xml");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
        assertThat(Files.readString(PROJECT.resolve("tests/imported.xml"))).contains("/things").contains("POST");
    }

    @Test
    void exportTurnsASeleasyScriptIntoPlaywright() throws Exception {
        Run r = cli(PROJECT.toFile(), "export", "playwright", "ok.sel", "-o", "exported");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
        Path exported = PROJECT.resolve("exported");
        assertThat(exported).isRegularFile();
        assertThat(Files.readString(exported)).contains("@playwright/test").contains("https://example.com");
    }

    @Test
    void planThenGenerateFromACrawlMap() throws Exception {
        Path pg = Files.createDirectories(PROJECT.resolve("pg"));
        Files.createDirectories(pg.resolve("tests"));
        Files.copy(PROJECT.resolve("gatf-config.json"), pg.resolve("gatf-config.json"));
        try (java.io.InputStream in = GatfCliIT.class.getResourceAsStream("/plan/shop-coverage.json")) {
            Files.write(pg.resolve("shop-coverage.json"), in.readAllBytes());
        }
        Run plan = cli(pg.toFile(), "plan", "shop-coverage.json", "--no-ai");
        assertThat(plan.exit).as("%s%n%s", plan.out, plan.err).isZero();
        assertThat(pg.resolve("shop-plan.json")).exists();
        assertThat(pg.resolve("shop-plan.md")).exists();
        Run gen = cli(pg.toFile(), "generate", "shop-plan.json", "--no-ai", "-o", "gen");
        assertThat(gen.exit).as("%s%n%s", gen.out, gen.err).isZero();
        try (java.util.stream.Stream<Path> s = Files.walk(pg.resolve("gen"))) {
            assertThat(s.map(x -> x.getFileName().toString())).anyMatch(n -> n.endsWith(".sel"));
        }
    }

    @Test
    void mcpExitsWhenStdinCloses() throws Exception {
        Run r = cli(PROJECT.toFile(), "mcp");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
    }
}

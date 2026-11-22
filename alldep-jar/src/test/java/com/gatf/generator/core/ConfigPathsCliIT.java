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
 * Δ240c: a config given by an absolute path, by a path into another folder, or by its bare name from its own folder
 * runs the same suite (relative testCaseDir / outFilesDir resolve against the config's folder); a --grep / --tag /
 * --last-failed selection that names no test exits 2, while an empty shard and a --last-failed with nothing failed stay
 * 0; -validate-sel reads a bare script name from the given workdir. One child JVM per call (main ends in System.exit).
 */
class ConfigPathsCliIT {

    @TempDir static Path TOP;
    static Path PROJ;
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
        PROJ = Files.createDirectories(TOP.resolve("proj"));
        Files.createDirectories(PROJ.resolve("tests"));
        Files.writeString(PROJ.resolve("gatf-config.json"), config());
        Files.writeString(PROJ.resolve("tests/smoke.xml"), cases("/ok", "ok", "@smoke"));
        Files.writeString(PROJ.resolve("ok.sel"), "open chrome\ngoto https://example.com\n");
        Files.writeString(PROJ.resolve("broken.sel"), "open chrome\nnotacommand %%% {{{\n");
    }

    static String config() throws Exception {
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
        return WorkflowContextHandler.OM.writeValueAsString(cfg);
    }

    static String cases(String url, String name, String desc) {
        return "<TestCases>\n  <TestCase>\n    <url>" + url + "</url>\n    <name>" + name + "</name>\n    <description>" + desc
                + "</description>\n    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n  </TestCase>\n</TestCases>\n";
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
        Path out = Files.createTempFile("gatf-cp", ".out");
        Path err = Files.createTempFile("gatf-cp", ".err");
        try {
            Process p = new ProcessBuilder(cmd).directory(dir).redirectOutput(out.toFile()).redirectError(err.toFile())
                    .redirectInput(ProcessBuilder.Redirect.from(new File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null"))).start();
            assertThat(p.waitFor(180, TimeUnit.SECONDS)).as("gatf %s finished", String.join(" ", args)).isTrue();
            return new Run(p.exitValue(), Files.readString(out), Files.readString(err));
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    static String results() throws Exception {
        return Files.readString(PROJ.resolve("out/gatf-results.json"));
    }

    @Test
    void absoluteRelativeAndBareConfigPathsRunTheSameSuite() throws Exception {
        String abs = PROJ.resolve("gatf-config.json").toAbsolutePath().toString();
        Run a = cli(TOP.toFile(), "test", abs, "--reporter", "json");
        assertThat(a.exit).as("absolute path from another folder%n%s%n%s", a.out, a.err).isZero();
        assertThat(results()).contains("\"name\": \"ok\"");
        Files.delete(PROJ.resolve("out/gatf-results.json"));
        Run r = cli(TOP.toFile(), "test", "proj/gatf-config.json", "--reporter", "json");
        assertThat(r.exit).as("relative path into the project%n%s%n%s", r.out, r.err).isZero();
        assertThat(results()).contains("\"name\": \"ok\"");
        Run b = cli(PROJ.toFile(), "test", "gatf-config.json", "--reporter", "json");
        assertThat(b.exit).as("bare name from the project%n%s%n%s", b.out, b.err).isZero();
        assertThat(TOP.resolve("out")).as("reports go next to the config, not into the working directory").doesNotExist();
        Run e = cli(TOP.toFile(), "-executor", abs);
        assertThat(e.exit).as("-executor with an absolute path%n%s%n%s", e.out, e.err).isZero();
    }

    @Test
    void aTestDirOnlyUnderTheWorkingDirectoryStillRunsWithANote() throws Exception {
        Path w = Files.createDirectories(TOP.resolve("legacy"));
        Files.createDirectories(w.resolve("ci"));
        Files.createDirectories(w.resolve("tests"));
        Files.writeString(w.resolve("ci/gatf-config.json"), config());
        Files.writeString(w.resolve("tests/smoke.xml"), cases("/ok", "ok", "x"));
        Run r = cli(w.toFile(), "test", "ci/gatf-config.json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isZero();
        assertThat(r.out + r.err).contains("using the working directory");
    }

    @Test
    void aFilterThatMatchesNoTestExitsTwo() throws Exception {
        Run g = cli(PROJ.toFile(), "test", "gatf-config.json", "--grep", "no-such-test-anywhere");
        assertThat(g.exit).as("%s%n%s", g.out, g.err).isEqualTo(2);
        assertThat(g.out).contains("No API tests match").contains("no-such-test-anywhere").contains("exit 2");
        Run t = cli(PROJ.toFile(), "test", "gatf-config.json", "--tag", "nightly");
        assertThat(t.exit).as("%s%n%s", t.out, t.err).isEqualTo(2);
        assertThat(t.out).contains("nightly");
        Run ok = cli(PROJ.toFile(), "test", "gatf-config.json", "--tag", "smoke");
        assertThat(ok.exit).as("%s%n%s", ok.out, ok.err).isZero();
    }

    @Test
    void anEmptyShardStaysGreenWithALine() throws Exception {
        int empty = 0;
        for (int i = 1; i <= 3; i++) {
            Run s = cli(PROJ.toFile(), "test", "gatf-config.json", "--shard", i + "/3");
            assertThat(s.exit).as("shard %d/3%n%s%n%s", i, s.out, s.err).isZero();
            if (s.out.contains("No API test files in")) empty++;
        }
        assertThat(empty).as("one file over three shards leaves two empty").isEqualTo(2);
    }

    @Test
    void lastFailedExitsZeroWithNothingFailedAndTwoWhenItsTestsAreGone() throws Exception {
        Path f = Files.createDirectories(TOP.resolve("lf"));
        Files.createDirectories(f.resolve("tests"));
        Files.writeString(f.resolve("gatf-config.json"), config());
        Files.writeString(f.resolve("tests/a.xml"), cases("/ok", "fine", "x"));
        Run green = cli(f.toFile(), "test", "gatf-config.json", "--reporter", "json");
        assertThat(green.exit).as("%s%n%s", green.out, green.err).isZero();
        Run none = cli(f.toFile(), "test", "gatf-config.json", "--last-failed");
        assertThat(none.exit).as("%s%n%s", none.out, none.err).isZero();
        assertThat(none.out + none.err).contains("no failed tests");

        Files.writeString(f.resolve("tests/a.xml"), cases("/missing", "nope", "x"));
        Run red = cli(f.toFile(), "test", "gatf-config.json", "--reporter", "json");
        assertThat(red.exit).as("%s%n%s", red.out, red.err).isEqualTo(1);
        Files.writeString(f.resolve("tests/a.xml"), cases("/ok", "renamed", "x"));   // the failed test no longer exists
        Run gone = cli(f.toFile(), "test", "gatf-config.json", "--last-failed");
        assertThat(gone.exit).as("%s%n%s", gone.out, gone.err).isEqualTo(2);
        assertThat(gone.out).contains("exit 2");
    }

    @Test
    void validateSelReadsABareNameFromTheGivenWorkdir() throws Exception {
        String w = PROJ.toAbsolutePath().toString();
        Run ok = cli(TOP.toFile(), "-validate-sel", "ok.sel", "gatf-config.json", w);
        assertThat(ok.exit).as("%s%n%s", ok.out, ok.err).isZero();
        Run broken = cli(TOP.toFile(), "-validate-sel", "broken.sel", "gatf-config.json", w);
        assertThat(broken.exit).as("%s%n%s", broken.out, broken.err).isEqualTo(1);
        Run abs = cli(TOP.toFile(), "-validate-sel", "ok.sel", PROJ.resolve("gatf-config.json").toString(), w);
        assertThat(abs.exit).as("absolute config path%n%s%n%s", abs.out, abs.err).isZero();
        Path decoy = Files.createDirectories(TOP.resolve("decoy"));
        Files.writeString(decoy.resolve("gatf-config.json"), config().replace("\"tests\"", "\"nowhere\""));
        Run d = cli(decoy.toFile(), "-validate-sel", "ok.sel", "gatf-config.json", w);
        assertThat(d.exit).as("the workdir's config wins over one in the working directory%n%s%n%s", d.out, d.err).isZero();
    }
}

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
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ230: a UI run whose browser cannot start fails the script (FAILED with the cause, JUnit {@code <error>}, JSON
 * {@code failed}) and exits 1; a run that finishes having executed nothing exits 2. One child JVM per run ({@code System.exit}).
 * No browser is needed: the Grid URL points at a closed local port, or {@code GATF_CHROME_BINARY} at a missing file.
 */
class BrowserStartFailureCliIT {

    @TempDir static Path PROJECT;
    static String deadGrid;

    record Run(int exit, String out, String err) {}

    @BeforeAll
    static void project() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }   // closed again: connection refused
        deadGrid = "http://gridUser:gridS3cret@127.0.0.1:" + port;
        Files.createDirectories(PROJECT.resolve("tests"));
        Files.writeString(PROJECT.resolve("tests/start.sel"), "open chrome\ngoto https://example.com\n");
        Files.writeString(PROJECT.resolve("gatf-config.xml"), config("<seleniumScripts><seleniumScripts>start.sel</seleniumScripts></seleniumScripts>"));
        // an API suite whose only case is skipped: the run finishes and executes nothing
        Path empty = Files.createDirectories(PROJECT.resolve("empty").resolve("tests"));
        Files.writeString(PROJECT.resolve("empty").resolve("gatf-config.json"), "{\"baseUrl\":\"http://127.0.0.1:" + port + "\",\"testCaseDir\":\"tests\","
                + "\"outFilesDir\":\"out\",\"enabled\":true,\"authEnabled\":false,\"soapAuthEnabled\":false,\"loadTestingReportSamples\":3,"
                + "\"loadTestingTime\":0,\"concurrentUserRampUpTime\":0,\"concurrentUserSimulationNum\":0}");
        Files.writeString(empty.resolve("a.xml"), "<TestCases>\n  <TestCase><url>/ok</url><name>ok</name><method>GET</method>"
                + "<expectedResCode>200</expectedResCode><skipTest>true</skipTest></TestCase>\n</TestCases>\n");
    }

    static String config(String scripts) {
        return "<gatf-execute-config>\n  <testCaseDir>tests</testCaseDir>\n  <outFilesDir>out</outFilesDir>\n"
                + "  <authEnabled>false</authEnabled>\n  <soapAuthEnabled>false</soapAuthEnabled>\n"
                + "  <numConcurrentExecutions>1</numConcurrentExecutions>\n  <concurrentUserSimulationNum>0</concurrentUserSimulationNum>\n"
                + "  <compareEnabled>false</compareEnabled>\n  <enabled>true</enabled>\n  <loadTestingEnabled>false</loadTestingEnabled>\n"
                + "  <isSeleniumExecutor>true</isSeleniumExecutor>\n  " + scripts + "\n"
                + "  <seleniumDriverConfigs>\n    <seleniumDriverConfigs>\n      <name>chrome</name>\n"
                + "      <driverName>webdriver.chrome.driver</driverName>\n      <path>chromedriver</path>\n"
                + "      <capabilities/>\n      <properties/>\n    </seleniumDriverConfigs>\n  </seleniumDriverConfigs>\n"
                + "</gatf-execute-config>\n";
    }

    static Run cli(File dir, Map<String, String> env, String... args) throws Exception {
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
            ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir).redirectOutput(out.toFile()).redirectError(err.toFile())
                    .redirectInput(ProcessBuilder.Redirect.from(new File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null")));
            pb.environment().remove("SELENIUM_REMOTE_URL");
            pb.environment().remove("GATF_WITH_GRID");
            pb.environment().remove("GITHUB_ACTIONS");
            pb.environment().putAll(env);
            Process p = pb.start();
            if (!p.waitFor(300, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new AssertionError("gatf " + String.join(" ", args) + " did not finish\n" + Files.readString(out));
            }
            return new Run(p.exitValue(), Files.readString(out), Files.readString(err));
        } finally {
            Files.deleteIfExists(out);
            Files.deleteIfExists(err);
        }
    }

    @Test
    void anUnreachableGridFailsTheScriptAndTheRun() throws Exception {
        Run r = cli(PROJECT.toFile(), Map.of("SELENIUM_REMOTE_URL", deadGrid), "test", "gatf-config.xml", "--reporter", "junit,json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isEqualTo(1);
        assertThat(r.out).contains("1 failed").contains("start.sel").doesNotContain("No tests were executed.");
        String junit = Files.readString(PROJECT.resolve("out/gatf-junit.xml"));
        assertThat(junit).contains("<error ").contains("type=\"BrowserStartFailure\"").contains("Browser did not start")
                .contains("errors=\"1\"").contains("failures=\"0\"").doesNotContain("<failure ");
        String json = Files.readString(PROJECT.resolve("out/gatf-results.json"));
        assertThat(json).contains("\"status\": \"failed\"").contains("Browser did not start");
        assertThat(r.out + junit + json).as("the Grid password never reaches the console or the reports").doesNotContain("gridS3cret");
    }

    @Test
    void aMissingChromeBinaryFailsTheScriptAndTheRun() throws Exception {
        Path dir = PROJECT.resolve("binary");
        Files.createDirectories(dir.resolve("tests"));
        Files.copy(PROJECT.resolve("tests/start.sel"), dir.resolve("tests/start.sel"));
        Files.copy(PROJECT.resolve("gatf-config.xml"), dir.resolve("gatf-config.xml"));
        Run r = cli(dir.toFile(), Map.of("GATF_CHROME_BINARY", dir.resolve("no-such-chrome").toString()), "test", "gatf-config.xml", "--reporter", "junit,json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isEqualTo(1);
        assertThat(r.out).contains("1 failed").doesNotContain("No tests were executed.");
        assertThat(Files.readString(dir.resolve("out/gatf-junit.xml"))).contains("<error ").contains("Browser did not start");
    }

    @Test
    void aRunThatExecutesNothingExitsTwo() throws Exception {
        Run r = cli(PROJECT.resolve("empty").toFile(), Map.of(), "test", "gatf-config.json");
        assertThat(r.exit).as("%s%n%s", r.out, r.err).isEqualTo(2);
        assertThat(r.out).contains("No tests were executed.").contains("Exit 2");
        Run grep = cli(PROJECT.resolve("empty").toFile(), Map.of(), "test", "gatf-config.json", "--grep", "matches-nothing");
        assertThat(grep.exit).as("Δ240c: a filter that matches nothing is \"nothing ran\": 2%n%s", grep.out).isEqualTo(2);
    }
}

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
package com.gatf.secret;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.log.RunConsole;
import com.gatf.mcp.McpServer;
import com.gatf.mcp.McpTool;
import com.gatf.selenium.trace.BrowserControl;
import com.gatf.selenium.trace.Capability;
import com.gatf.selenium.trace.ConsoleListener;
import com.gatf.selenium.trace.NetworkListener;
import com.gatf.selenium.trace.TraceConfig;
import com.gatf.selenium.trace.TraceRecorder;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ174 accept: a run that types a Vault-sourced password and sends it in a header produces reports, traces, logs, the
 * run console, stdout/stderr and MCP replies where the value (or any 12-char slice of it) never appears. Every output
 * is grepped; JSON outputs must still parse.
 */
class SecretLeakTest {

    static final String PW = FakeVault.PASSWORD;
    static final String[] SECRETS = { FakeVault.PASSWORD, FakeVault.API_KEY, FakeVault.ROOT_TOKEN };

    final Map<String, String> env = new HashMap<>();
    final List<String> found = new ArrayList<>();

    @TempDir
    Path dir;

    @BeforeEach
    void setUp() {
        Redactor.clear();
        Secrets.reset(env::get, dir);
    }

    @AfterEach
    void tearDown() {
        Redactor.clear();
        Secrets.reset(null, null);
        com.gatf.log.RunConsoleSink.set(null);
    }

    void grep(String where, String text) {
        if (text == null) return;
        for (String s : SECRETS) {
            for (int i = 0; i + Redactor.SLICE <= s.length(); i++) {
                if (text.contains(s.substring(i, i + Redactor.SLICE))) { found.add(where + " leaks a slice of " + s.substring(0, 6) + "…"); return; }
            }
        }
    }

    void grepTree(Path root) throws Exception {
        ObjectMapper om = new ObjectMapper();
        try (Stream<Path> w = Files.walk(root)) {
            for (Path p : (Iterable<Path>) w.filter(Files::isRegularFile)::iterator) {
                byte[] b = Files.readAllBytes(p);
                grep(p.toString(), new String(b, StandardCharsets.ISO_8859_1));
                grep(p.toString(), new String(b, StandardCharsets.UTF_8));
                String n = p.getFileName().toString();
                if (n.endsWith(".json")) om.readTree(b);
                if (n.endsWith(".zip")) {
                    try (ZipFile z = new ZipFile(p.toFile())) {
                        Enumeration<? extends ZipEntry> en = z.entries();
                        while (en.hasMoreElements()) {
                            ZipEntry e = en.nextElement();
                            byte[] eb;
                            try (InputStream in = z.getInputStream(e)) { eb = in.readAllBytes(); }
                            grep(p + "!" + e.getName(), new String(eb, StandardCharsets.UTF_8));
                            if (e.getName().endsWith(".json") || e.getName().endsWith(".har")) om.readTree(eb);
                            if (e.getName().endsWith(".ndjson")) for (String l : new String(eb, StandardCharsets.UTF_8).split("\n")) if (!l.isBlank()) om.readTree(l);
                        }
                    }
                }
            }
        }
    }

    /** A transport that lets the test drive network and console events. */
    static final class Browser implements BrowserControl {
        NetworkListener net;
        ConsoleListener console;
        public boolean supports(Capability c) { return c == Capability.NETWORK || c == Capability.CONSOLE; }
        public void enableNetwork(NetworkListener l) { net = l; }
        public void disableNetwork() { }
        public void enableConsole(ConsoleListener l) { console = l; }
        public void disableConsole() { }
        public String captureDomSnapshot() { return null; }
        public byte[] captureScreenshot() { return null; }
        public byte[] fetchBody(String id) {
            return ("{\"echo\":\"" + PW + "\",\"key\":\"" + FakeVault.API_KEY + "\"}").getBytes(StandardCharsets.UTF_8);
        }
        public void close() { }
    }

    @Test
    void aVaultPasswordNeverReachesAnyOutput() throws Exception {
        try (FakeVault vault = new FakeVault()) {
            env.put("VAULT_ADDR", vault.addr());
            env.put("VAULT_TOKEN", FakeVault.ROOT_TOKEN);
            Path suite = Files.createDirectories(dir.resolve("suite"));
            Path out = Files.createDirectories(suite.resolve("out"));
            Files.write(suite.resolve("login.sel"), ("goto https://shop.example.test/login\n"
                    + "type ${secret:vault:kv/apps/shop#password} id@password\n").getBytes(StandardCharsets.UTF_8));
            Files.write(suite.resolve("api.xml"), ("<TestCases><TestCase><url>orders</url><headers><entry><string>X-Api-Pass</string>"
                    + "<string>${secret:vault:kv/apps/shop#password}</string></entry></headers></TestCase></TestCases>").getBytes(StandardCharsets.UTF_8));

            // stdout, stderr and the log4j appenders, captured before the run masks them
            PrintStream realOut = System.out, realErr = System.err;
            ByteArrayOutputStream stdout = new ByteArrayOutputStream(), stderr = new ByteArrayOutputStream();
            StringWriter logs = new StringWriter();
            LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
            Configuration cfg = ctx.getConfiguration();
            WriterAppender cap = WriterAppender.createAppender(PatternLayout.newBuilder().withPattern("%-5level %c - %msg%n%ex").build(),
                    null, logs, "delta174-capture", false, true);
            cap.start();
            cfg.addAppender(cap);
            LoggerConfig lc = new LoggerConfig("delta174", Level.ALL, false);
            lc.addAppender(cap, null, null);
            cfg.addLogger("delta174", lc);
            ctx.updateLoggers();
            System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(stderr, true, StandardCharsets.UTF_8));
            LogMasking.reinstallForTest();
            ByteArrayOutputStream console = new ByteArrayOutputStream();
            com.gatf.log.RunConsoleSink.set(new PrintStream(console, true, StandardCharsets.UTF_8));
            try {
                // 1. run start: every ref resolves before any test (and masking is armed)
                assertEquals(1, SecretPreflight.run(null, suite.toFile(), out.toFile(), true));

                // 2. the UI step types the value: SeleniumTest.evaluate's multi-pass templating sees the real password
                WorkflowContextHandler wch = new WorkflowContextHandler();
                wch.init();
                wch.initializeSuiteContext(1);
                String typed = Secrets.outer("${secret:vault:kv/apps/shop#password}", t -> {
                    try { return wch.templatize(new HashMap<>(Map.of("x", "1")), wch.templatize(new HashMap<>(), t)); }
                    catch (Exception e) { throw new RuntimeException(e); }
                });
                assertEquals(PW, typed);

                // 3. the API test sends it in a header (and the API key in the query)
                TestCase tc = new TestCase();
                tc.setName("orders");
                tc.setSimulationNumber(0);
                tc.setIdentifierPrefix("api.xml");
                tc.setSourcefileName("api.xml");
                tc.setUrl("orders?k=${secret:vault:kv/apps/shop#apiKey}");
                tc.setHeaders(new LinkedHashMap<>(Map.of("X-Api-Pass", "${secret:vault:kv/apps/shop#password}")));
                wch.handleContextVariables(tc, new HashMap<>(Map.of("user", "alice")), null);
                assertEquals(PW, tc.getHeaders().get("X-Api-Pass"));
                AtomicReference<String> received = new AtomicReference<>();
                HttpServer api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                api.createContext("/", x -> {
                    received.set(x.getRequestHeaders().getFirst("X-Api-Pass"));
                    byte[] b = ("{\"error\":\"bad pass " + PW + "\"}").getBytes(StandardCharsets.UTF_8);
                    x.sendResponseHeaders(401, b.length);
                    x.getResponseBody().write(b);
                    x.close();
                });
                api.start();
                HttpResponse<String> resp;
                try {
                    resp = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + api.getAddress().getPort() + "/" + tc.getAurl()))
                            .header("X-Api-Pass", tc.getHeaders().get("X-Api-Pass")).build(), HttpResponse.BodyHandlers.ofString());
                } finally {
                    api.stop(0);
                }
                assertEquals(PW, received.get(), "the real value is sent");

                // 4. every writer gets the value
                // trace: HAR headers + URL + body, console, timeline
                Browser b = new Browser();
                TraceRecorder r = TraceRecorder.attach(b, new TraceConfig().setEnableTrace(true), dir.resolve("wd"), "login.sel", "chrome");
                b.net.onRequest("1", "https://shop.example.test/api?k=" + FakeVault.API_KEY, "POST", Map.of("X-Api-Pass", PW), 1);
                b.net.onResponse("1", 200, "OK", "application/json", Map.of("X-Echo", PW), 2);
                b.net.onFinished("1", 10, 3);
                b.console.onEntry(4, "error", "login failed for " + PW, "https://shop.example.test/login", 1, "console-api");
                r.action("type", "id@password " + PW, null);
                r.failure("typed " + PW + " but saw \"" + PW + "\\n\"");
                Path traceZip = r.writeZip(out.resolve("run-1/traces/login.zip"), "failed");
                assertTrue(traceZip != null && Files.exists(traceZip));

                // reports: the real report model, as ReportHandler / CiReports write it
                TestCaseReport rep = new TestCaseReport();
                rep.setTestCase(tc);
                rep.setActualUrl(tc.getAurl());
                rep.setRequestHeaders("X-Api-Pass: " + PW);
                rep.setResponseContent(resp.body());
                rep.setError("401 " + resp.body());
                Path runDir = Files.createDirectories(out.resolve("run-1"));
                String json = WorkflowContextHandler.OM.writeValueAsString(rep);
                Files.write(runDir.resolve("index.data.json"), json.getBytes(StandardCharsets.UTF_8));
                Files.write(runDir.resolve("index.html"), ("<html><pre>" + json + "</pre></html>").getBytes(StandardCharsets.UTF_8));
                Files.write(out.resolve("junit.xml"), ("<testsuite><testcase name=\"orders\"><failure message=\"" + PW + "\"/></testcase></testsuite>")
                        .getBytes(StandardCharsets.UTF_8));
                try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(out.resolve("report-bundle.zip")))) {
                    z.putNextEntry(new ZipEntry("data/report.json"));
                    z.write(json.getBytes(StandardCharsets.UTF_8));
                    z.closeEntry();
                }

                // logs, stdout/stderr (as GatfLogging captures them), the run console
                Logger log = LogManager.getLogger("delta174");
                log.info("sending header X-Api-Pass={}", PW);
                log.error("request failed", new IllegalStateException("401 for " + PW));
                System.out.println("Evaluating expression [" + typed + " == '" + PW + "']");
                System.err.print("partial " + PW);
                System.err.flush();
                RunConsole.activate();
                RunConsole.suite("API", out.toString(), 1, true);
                RunConsole.result("api.xml", "orders", "api.xml › orders", RunConsole.Status.FAILED, 5, "401 " + resp.body(), "X-Api-Pass: " + PW);

                // MCP
                McpServer mcp = new McpServer("gatf", "t", "h");
                mcp.register(new McpTool() {
                    public String name() { return "echo"; }
                    public String description() { return "echo"; }
                    public Map<String, Object> inputSchema() { return Map.of("type", "object"); }
                    public Object call(Map<String, Object> args) { return Map.of("header", PW, "note", "pw " + PW); }
                });
                String mcpOk = mcp.handleLine("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\",\"arguments\":{}}}");
                new ObjectMapper().readTree(mcpOk);
                grep("mcp reply", mcpOk);

                // a captured value that carries a ref is never resolved into a request (verifier B2)
                assertEquals("body=${secret:vault:kv/apps/shop#password}",
                        wch.templatize(new HashMap<>(Map.of("captured", "${secret:vault:kv/apps/shop#password}")), "body=$captured"));

                // 5. the run ends as the CLI ends it: doExecute's sweep, then RunConsole.finish writes the CI reports
                // (gatf-junit.xml, gatf-results.json, history/) with the real writers (verifier B1)
                SecretPreflight.sweep(out.toFile());
                RunConsole.finish();
            } finally {
                System.out.flush();
                System.err.flush();
                System.setOut(realOut);
                System.setErr(realErr);
                cfg.removeLogger("delta174");
                ctx.updateLoggers();
            }
            grepTree(out);
            grep("logs", logs.toString());
            grep("stdout", stdout.toString(StandardCharsets.UTF_8));
            grep("stderr", stderr.toString(StandardCharsets.UTF_8));
            grep("run console", console.toString(StandardCharsets.UTF_8));
            assertTrue(Files.exists(out.resolve("gatf-junit.xml")) && Files.exists(out.resolve("gatf-results.json")), "CI reports written");
            assertEquals(List.of(), found);
            // the outputs are still useful: the masked value is visible as *** where it was
            assertTrue(logs.toString().contains("X-Api-Pass=***"), logs.toString());
            assertTrue(logs.toString().contains("401 for ***"), logs.toString());
            assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("[*** == '***']"), stdout.toString(StandardCharsets.UTF_8));
            assertTrue(console.toString(StandardCharsets.UTF_8).contains("orders"), console.toString(StandardCharsets.UTF_8));
        }
    }
}

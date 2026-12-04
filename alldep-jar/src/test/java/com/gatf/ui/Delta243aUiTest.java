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
package com.gatf.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.report.RunReportLinks;
import com.gatf.ui.http.GatfHttpServer;

/**
 * Δ243a items 3, 7 and 9: Ctrl+C stops (and un-pauses) every live run before the server waits for its requests; the
 * playTest report links; the Reports list never shows a trace's snapshot folders as suite runs.
 */
class Delta243aUiTest {

    @TempDir
    Path dir;

    private static void write(Path p, String s) throws Exception {
        Files.createDirectories(p.getParent());
        Files.write(p, s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void traceAndSnapshotFoldersAreNotSuiteRuns() throws Exception {
        Path out = dir.resolve("out");
        write(out.resolve("1700000000001/selenium-index.html"), "<html>suite</html>");
        write(out.resolve("1700000000001/LRun-1-1-1-1-chrome-0.html"), "<html>run</html>");
        // what a run with a trace leaves next to it (the reported rows: one "API" run per snapshot page)
        write(out.resolve("1700000000001/.trace/trace-ab12/snapshots/snap-1.html"), "<html>dom</html>");
        write(out.resolve("1700000000001/.trace/trace-ab12/snapshots/snap-2.html"), "<html>dom</html>");
        write(out.resolve("trace-cd34/snapshots/snap-1.html"), "<html>dom</html>");
        write(out.resolve("snapshots/snap-9.html"), "<html>dom</html>");
        write(out.resolve("__screenshots__/x.html"), "<html>x</html>");
        List<Map<String, Object>> reports = new ArrayList<Map<String, Object>>();
        GatfApiHandler.collectReports(out.toFile(), out.toFile(), reports, 0);
        List<String> names = new ArrayList<String>();
        for (Map<String, Object> r : reports) names.add(String.valueOf(r.get("url")));
        assertThat(reports).as("only the suite run: %s", names).hasSize(1);
        assertThat(names.get(0)).contains("1700000000001").doesNotContain("snap");
        assertThat(GatfApiHandler.notARunDir(".trace")).isTrue();
        assertThat(GatfApiHandler.notARunDir("trace-x")).isTrue();
        assertThat(GatfApiHandler.notARunDir("Snapshots")).isTrue();
        assertThat(GatfApiHandler.notARunDir("1700000000001")).isFalse();
        assertThat(GatfApiHandler.notARunDir("my-traces")).isFalse();
    }

    @Test
    void reportLinksAreRelativeUrlsUnderReports() {
        assertThat(RunReportLinks.url("123/LRun-1-1-1-1-chrome-0.html")).isEqualTo("/reports/123/LRun-1-1-1-1-chrome-0.html");
        assertThat(RunReportLinks.url("123\\sub\\a.html")).isEqualTo("/reports/123/sub/a.html");
        assertThat(RunReportLinks.url("../etc/passwd")).isNull();
        assertThat(RunReportLinks.url("a//b.html")).isNull();
        assertThat(RunReportLinks.url(null)).isNull();
        assertThat(RunReportLinks.url("C:\\out\\1\\a.html")).isNull();
        assertThat(RunReportLinks.url("1/./a.html")).isNull();
        assertThat(RunReportLinks.url("1/%2e%2e/a.html")).isNull();
        Map<String, Object> m = RunReportLinks.of("123/p.html", "123/selenium-index.html");
        assertThat(m).containsEntry("report", "/reports/123/p.html").containsEntry("reportIndex", "/reports/123/selenium-index.html");
        assertThat(RunReportLinks.of(null, null)).isEmpty();
    }

    static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    @Test
    void ctrlCStopsThePausedRunsBeforeWaitingForTheirRequests() throws Exception {
        int port = freePort();
        GatfHttpServer server = GatfHttpServer.create("127.0.0.1", port);
        List<String> order = new CopyOnWriteArrayList<String>();
        CountDownLatch inHandler = new CountDownLatch(1), unpaused = new CountDownLatch(1);
        server.addHttpHandler(new com.gatf.ui.http.GatfHttpHandler() {
            @Override
            public void service(com.gatf.ui.http.GatfRequest rq, com.gatf.ui.http.GatfResponse rs) throws Exception {
                inHandler.countDown();
                // a script paused at a breakpoint: it waits until its run is stopped
                boolean ended = unpaused.await(30, TimeUnit.SECONDS);
                order.add(ended ? "request-ended" : "request-timed-out");
                rs.getWriter().write("stopped");
            }
        }, "/paused");
        server.start();
        System.setProperty(ServerShutdown.GRACE_PROP, "5");
        try {
            java.net.http.HttpClient c = java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).build();
            java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> f = c.sendAsync(
                    java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/paused")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(inHandler.await(10, TimeUnit.SECONDS)).isTrue();
            long t0 = System.nanoTime();
            ServerShutdown.stopper(server, null, () -> { order.add("stop-runs"); unpaused.countDown(); }).run();
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertThat(order).containsExactly("stop-runs", "request-ended");
            assertThat(f.get(10, TimeUnit.SECONDS).body()).isEqualTo("stopped");
            assertThat(ms).as("no wait for the grace period").isLessThan(4000);
            assertThat(server.isStarted()).isFalse();
        } finally {
            System.clearProperty(ServerShutdown.GRACE_PROP);
            server.shutdownNow();
        }
    }

    /** A response that keeps what the handler wrote. */
    private static com.gatf.ui.http.GatfResponse response(java.io.StringWriter body, int[] status) {
        return (com.gatf.ui.http.GatfResponse) java.lang.reflect.Proxy.newProxyInstance(Delta243aUiTest.class.getClassLoader(),
                new Class<?>[] { com.gatf.ui.http.GatfResponse.class }, (p, m, a) -> {
                    if (m.getName().equals("getWriter")) return body;
                    if (m.getName().equals("setStatus") && a[0] instanceof Integer) status[0] = (Integer) a[0];
                    if (m.isDefault()) return java.lang.reflect.InvocationHandler.invokeDefault(p, m, a);
                    return m.getReturnType() == boolean.class ? Boolean.FALSE : m.getReturnType() == int.class ? 0 : null;
                });
    }

    @Test
    void aClosedBrowserFailureAnswersWithItsReportAndNoStack() throws Exception {
        com.gatf.selenium.SeleniumTest.BrowserClosedException bc = new com.gatf.selenium.SeleniumTest.BrowserClosedException(
                "Browser was closed during the run (line 5 in closed.sel)", new org.openqa.selenium.NoSuchSessionException("invalid session id"));
        com.gatf.selenium.SeleniumTest.GatfRunTimeErrors errs = new com.gatf.selenium.SeleniumTest.GatfRunTimeErrors(List.of(bc));
        errs.links = RunReportLinks.of("17/LRun-1-1-1-1-chrome-0.html", "17/selenium-index.html");
        java.io.StringWriter body = new java.io.StringWriter();
        int[] status = { 0 };
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(captured, true, "UTF-8"));
        try {
            GatfConfigToolUtil.handleError(errs, response(body, status), null);
        } finally {
            System.setErr(err);
        }
        assertThat(status[0]).isEqualTo(500);
        assertThat(body.toString()).contains("\"report\":\"/reports/17/LRun-1-1-1-1-chrome-0.html\"").contains("\"reportIndex\":\"/reports/17/selenium-index.html\"");
        assertThat(captured.toString("UTF-8")).as("the one line is already in the console; no stack").doesNotContain("GatfRunTimeErrors").doesNotContain("\tat ");
    }

    @Test
    void pausedLineNoAnswersTheRelativeFileAndThePhase() throws Exception {
        Files.createDirectories(dir.resolve("tests/lib"));
        Files.copy(java.nio.file.Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), dir.resolve("gatf-config.xml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        com.gatf.executor.core.GatfExecutorConfig config = com.gatf.selenium.Command.getConfig(dir.resolve("gatf-config.xml").toString(), dir.toString());
        config.setTestCasesBasePath(dir.toString());
        config.setTestCaseDir("tests");
        com.gatf.executor.core.AcceptanceTestContext ctx = new com.gatf.executor.core.AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        // what an older call site stored: the absolute path of the imported file, with the OS separator
        ctx.setPausedLineNo(dir.resolve("tests").resolve("lib").resolve("Common.sel").toString(), 4);
        ctx.setRunPhase("steps");
        GatfReportsHandler h = new GatfReportsHandler(null, null);
        java.lang.reflect.Field f = GatfReportsHandler.class.getDeclaredField("context");
        f.setAccessible(true);
        f.set(h, ctx);
        java.lang.reflect.Method rc = GatfReportsHandler.class.getDeclaredMethod("runControl", String.class);
        rc.setAccessible(true);
        Map<?, ?> out = new com.fasterxml.jackson.databind.ObjectMapper().readValue((String) rc.invoke(h, "pausedLineNo"), Map.class);
        assertThat(out.get("file")).isEqualTo("lib/Common.sel");
        assertThat(out.get("line")).isEqualTo(4);
        assertThat(out.get("running")).isEqualTo(true);
        ctx.setRunPhase("report");
        out = new com.fasterxml.jackson.databind.ObjectMapper().readValue((String) rc.invoke(h, "pausedLineNo"), Map.class);
        assertThat(out.get("phase")).isEqualTo("report");
        assertThat(out.get("running")).isEqualTo(false);
    }
}

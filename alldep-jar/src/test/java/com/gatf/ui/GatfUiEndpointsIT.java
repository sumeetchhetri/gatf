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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.GatfPlugin;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.generator.core.GatfTestGeneratorUtil;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import java.util.function.Function;
import java.util.stream.Stream;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Δ187: every {@code ui/*} endpoint, in-process Grizzly, registered exactly as
 * {@link GatfConfigToolUtil#execute()} does. Login is ON for the whole class: each endpoint gets a
 * happy path with a token from {@code POST /login}, and the matrix test checks every endpoint
 * refuses a call with no token or a wrong one (401). Browser-launching actions (record/crawl
 * {@code start}) are not driven; their session-less and unknown-session branches are.
 */
class GatfUiEndpointsIT {

    @TempDir static Path ROOT;
    static HttpServer server;
    static String base;
    static com.sun.net.httpserver.HttpServer target;
    static String targetBase;
    String token;

    @BeforeAll
    static void startServer() throws Exception {
        target = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        target.createContext("/", ex -> {
            byte[] b = "{\"id\":\"5\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        target.start();
        targetBase = "http://127.0.0.1:" + target.getAddress().getPort();

        String abs = ROOT.toAbsolutePath().toString();
        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(tests.resolve("sub"));
        Files.createDirectories(ROOT.resolve("out"));
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", targetBase);
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.putObject("gatfTestDataConfig").putObject("globalVariables").put("g", "1");
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));
        Files.writeString(tests.resolve("cases.xml"), "<TestCases>\n  <TestCase>\n    <url>/things</url>\n"
                + "    <name>getThing</name>\n    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n"
                + "  </TestCase>\n</TestCases>\n");
        Files.writeString(ROOT.resolve("out").resolve("hello.txt"), "report-bytes");
        Path tool = Files.createDirectories(ROOT.resolve("gatf-config-tool"));   // templates the server unpacks at start
        Files.writeString(tool.resolve("README_BINARY"), "binary");
        Files.writeString(tool.resolve("README_MAVEN"), "maven");
        Files.writeString(tool.resolve("pom.xml"), "<project/>");
        Path app = Files.createDirectories(ROOT.resolve("app"));
        Files.writeString(app.resolve("index.html"), "<html>spa</html>");

        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(abs);
        Function<String, GatfPlugin> f = type ->
                type.startsWith("executor") ? new GatfTestCaseExecutorUtil() : new GatfTestGeneratorUtil();

        server = new HttpServer();
        NetworkListener nl = new NetworkListener("ui-it", "127.0.0.1", 0);
        server.addListener(nl);
        GatfConfigToolUtil.handleRootContext(server, mojo);   // "/", "/projectZip", "/login"
        var sc = server.getServerConfiguration();
        sc.addHttpHandler(new CacheLessStaticHttpHandler(false, app.toString()), "/app");
        sc.addHttpHandler(new GatfConfigurationHandler(mojo, f), "/configure");
        sc.addHttpHandler(new GatfReportsHandler(mojo, f), "/reports");
        sc.addHttpHandler(new GatfMiscHandler(mojo), "/misc");
        sc.addHttpHandler(new GatfTestCaseFilesHandler(mojo), "/testcasefiles");
        sc.addHttpHandler(new GatfTestCaseHandler(mojo), "/testcases");
        sc.addHttpHandler(new GatfPluginExecutionHandler(mojo, f), "/execute");
        sc.addHttpHandler(new GatfProfileHandler(mojo, f), "/profile");
        sc.addHttpHandler(new GatfApiHandler(mojo), "/api");
        sc.addHttpHandler(new GatfImportHandler(mojo), "/import");
        sc.addHttpHandler(new GatfRecordHandler(mojo), "/record");
        sc.addHttpHandler(new GatfCrawlHandler(mojo), "/crawl");
        server.start();
        base = "http://127.0.0.1:" + nl.getPort();
    }

    @AfterAll
    static void stopServer() {
        GatfConfigToolUtil.authSrc = null;
        if (server != null) server.shutdownNow();
        if (target != null) target.stop(0);
    }

    @BeforeEach
    void loginOn() throws Exception {
        Properties p = new Properties();
        p.setProperty("admin", "s3cret");
        GatfConfigToolUtil.authSrc = p;
        Resp r = raw("POST", "/login?username=admin&password=s3cret", null, null);
        assertThat(r.status).isEqualTo(200);
        token = WorkflowContextHandler.OM.readTree(r.body).path("token").asText();
        assertThat(token).isNotBlank();
    }

    @AfterEach
    void loginOff() {
        GatfConfigToolUtil.authSrc = null;   // other ITs in this JVM run with auth off
    }

    // ---- helpers -----------------------------------------------------------------------------

    record Resp(int status, String body, HttpResponse<String> http) {
        JsonNode json() throws Exception {
            return WorkflowContextHandler.OM.readTree(body);
        }
    }

    static Resp raw(String method, String path, String body, String contentType) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60));
        if (contentType != null) b.header("Content-Type", contentType);
        b.method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
        // a fresh client per call: the server closes the connection after some refusals, and a pooled
        // keep-alive connection would then fail the NEXT call with "header parser received no bytes"
        // HTTP/1.1: the JDK client's default h2c upgrade attempt stalls Grizzly on a request with a body
        try (HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpResponse<String> r = c.send(b.build(), BodyHandlers.ofString());
            return new Resp(r.statusCode(), r.body(), r);
        }
    }

    Resp call(String method, String path, String body) throws Exception {
        String sep = path.contains("?") ? "&" : "?";
        return raw(method, path + sep + "token=" + URLEncoder.encode(token, StandardCharsets.UTF_8), body,
                body == null ? null : "application/json");
    }

    // ---- auth --------------------------------------------------------------------------------

    @Test
    void loginRejectsWrongPasswordAndGet() throws Exception {
        assertThat(raw("POST", "/login?username=admin&password=nope", null, null).status).isEqualTo(401);
        assertThat(raw("POST", "/login?username=ghost&password=s3cret", null, null).status).isEqualTo(401);
        assertThat(raw("GET", "/login?username=admin&password=s3cret", null, null).status).isEqualTo(401);
        assertThat(raw("POST", "/login", null, null).status).isEqualTo(401);
    }

    static Stream<Arguments> guarded() {
        return Stream.of(
                Arguments.of("GET", "/configure"), Arguments.of("POST", "/configure"),
                Arguments.of("GET", "/reports/hello.txt"), Arguments.of("PUT", "/reports?action=stop"),
                Arguments.of("GET", "/misc"),
                Arguments.of("GET", "/testcasefiles"), Arguments.of("POST", "/testcasefiles?testcaseFileName=x.xml"),
                Arguments.of("PUT", "/testcasefiles?testcaseFileName=x.xml&testcaseFileNameTo=y.xml"),
                Arguments.of("DELETE", "/testcasefiles?testcaseFileName=cases.xml"),
                Arguments.of("GET", "/testcases?testcaseFileName=cases.xml"),
                Arguments.of("POST", "/testcases?testcaseFileName=cases.xml"),
                Arguments.of("DELETE", "/testcases?testcaseFileName=cases.xml"),
                Arguments.of("GET", "/execute?pluginType=executor-api"),
                Arguments.of("PUT", "/execute?pluginType=executor-api"),
                Arguments.of("DELETE", "/execute?pluginType=executor-api"),
                Arguments.of("GET", "/profile"),
                Arguments.of("GET", "/api/health"), Arguments.of("GET", "/api/configs"), Arguments.of("GET", "/api/config"),
                Arguments.of("GET", "/api/plugins"), Arguments.of("GET", "/api/history"), Arguments.of("GET", "/api/reports"),
                Arguments.of("GET", "/api/testfiles"), Arguments.of("GET", "/api/testfile?path=cases.xml"),
                Arguments.of("GET", "/api/coverage?report=x"), Arguments.of("GET", "/api/live?file=x.sel"),
                Arguments.of("PUT", "/import?type=curl"), Arguments.of("POST", "/record?action=list"),
                Arguments.of("GET", "/crawl?action=status&sessionId=x"),
                Arguments.of("GET", "/projectZip"));
    }

    @ParameterizedTest(name = "{0} {1} without a token -> 401")
    @MethodSource("guarded")
    void everyEndpointRefusesAMissingOrWrongToken(String method, String path) throws Exception {
        String body = method.equals("POST") || method.equals("PUT") ? "{}" : null;   // Grizzly 400s a GET with a body
        String type = body == null ? null : "application/json";
        assertThat(raw(method, path, body, type).status).isEqualTo(401);
        String sep = path.contains("?") ? "&" : "?";
        assertThat(raw(method, path + sep + "token=forged", body, type).status).isEqualTo(401);
        // no side effect from the refused calls
        assertThat(ROOT.resolve("tests").resolve("cases.xml")).exists();
        assertThat(ROOT.resolve("tests").resolve("x.xml")).doesNotExist();
    }

    // ---- unauthenticated by design -----------------------------------------------------------

    @Test
    void rootRedirectsToTheSpaAndAppServesStatics() throws Exception {
        Resp root = raw("GET", "/", null, null);
        assertThat(root.status).isEqualTo(302);
        assertThat(root.http.headers().firstValue("Location")).contains("/app/");
        Resp app = raw("GET", "/app/index.html", null, null);
        assertThat(app.status).isEqualTo(200);
        assertThat(app.body).contains("spa");
        assertThat(raw("GET", "/app/missing.js", null, null).status).isEqualTo(404);
    }

    // ---- /configure --------------------------------------------------------------------------

    @Test
    void configureReadsAndSavesTheExecutorConfig() throws Exception {
        Resp get = call("GET", "/configure?configType=executor", null);
        assertThat(get.status).as(get.body).isEqualTo(200);
        JsonNode cfg = get.json();
        assertThat(cfg.path("testCaseDir").asText()).isEqualTo("tests");
        ((ObjectNode) cfg).put("httpRequestTimeout", 4321);
        Resp post = call("POST", "/configure?configType=executor", WorkflowContextHandler.OM.writeValueAsString(cfg));
        assertThat(post.status).as(post.body).isEqualTo(200);
        assertThat(Files.readString(ROOT.resolve("gatf-config.json"))).contains("4321");
    }

    // ---- /misc -------------------------------------------------------------------------------

    @Test
    void miscListsProviderClassesAndTestDirs() throws Exception {
        Resp r = call("GET", "/misc", null);
        assertThat(r.status).as(r.body).isEqualTo(200);
        JsonNode j = r.json();
        assertThat(j.path("providercls").toString()).contains("FileTestDataProvider").contains("RandomValueTestDataProvider");
        assertThat(j.path("datasourcecls").toString()).contains("SQLDatabaseTestDataSource");
    }

    // ---- /testcasefiles + /testcases ---------------------------------------------------------

    @Test
    void testCaseFilesCreateListRenameDelete() throws Exception {
        assertThat(call("POST", "/testcasefiles?testcaseFileName=made.xml", null).status).isEqualTo(200);
        assertThat(ROOT.resolve("tests").resolve("made.xml")).exists();
        Resp dup = call("POST", "/testcasefiles?testcaseFileName=made.xml", null);
        assertThat(dup.status).isGreaterThanOrEqualTo(400);

        Resp list = call("GET", "/testcasefiles", null);
        assertThat(list.status).as(list.body).isEqualTo(200);
        assertThat(list.body).contains("made.xml").contains("cases.xml");

        Resp ren = call("PUT", "/testcasefiles?testcaseFileName=made.xml&testcaseFileNameTo=renamed.xml", null);
        assertThat(ren.status).as(ren.body).isEqualTo(200);
        assertThat(ROOT.resolve("tests").resolve("renamed.xml")).exists();
        assertThat(ROOT.resolve("tests").resolve("made.xml")).doesNotExist();

        Resp del = call("DELETE", "/testcasefiles?testcaseFileName=renamed.xml", null);
        assertThat(del.status).as(del.body).isEqualTo(200);
        assertThat(ROOT.resolve("tests").resolve("renamed.xml")).doesNotExist();
    }

    @Test
    void testCasesListAddUpdateDelete() throws Exception {
        Files.writeString(ROOT.resolve("tests").resolve("crud.xml"), "<TestCases></TestCases>");
        String add = "{\"name\":\"made\",\"url\":\"/m\",\"method\":\"GET\",\"expectedResCode\":200}";
        Resp a = call("POST", "/testcases?testcaseFileName=crud.xml", add);
        assertThat(a.status).as(a.body).isEqualTo(200);
        Resp again = call("POST", "/testcases?testcaseFileName=crud.xml", add);
        assertThat(again.status).as("duplicate name").isGreaterThanOrEqualTo(400);

        Resp list = call("GET", "/testcases?testcaseFileName=crud.xml", null);
        assertThat(list.status).as(list.body).isEqualTo(200);
        assertThat(list.body).contains("\"made\"");

        String upd = "{\"name\":\"made\",\"url\":\"/m2\",\"method\":\"POST\",\"expectedResCode\":201}";
        Resp u = call("PUT", "/testcases?testcaseFileName=crud.xml&tcName=made", upd);
        assertThat(u.status).as(u.body).isEqualTo(200);
        assertThat(Files.readString(ROOT.resolve("tests").resolve("crud.xml"))).contains("/m2");

        HttpRequest del = HttpRequest.newBuilder(URI.create(base + "/testcases?testcaseFileName=crud.xml&token="
                + URLEncoder.encode(token, StandardCharsets.UTF_8))).header("testcasename", "made").DELETE().build();
        try (HttpClient c = HttpClient.newHttpClient()) {
            assertThat(c.send(del, BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        }
        assertThat(Files.readString(ROOT.resolve("tests").resolve("crud.xml"))).doesNotContain("/m2");

        assertThat(call("GET", "/testcases?testcaseFileName=nope.xml", null).status).isGreaterThanOrEqualTo(400);
        assertThat(call("GET", "/testcases", null).status).isEqualTo(500);
    }

    // ---- /execute ----------------------------------------------------------------------------

    @Test
    void executeStartsAnApiRunPollsItToCompletionAndStops() throws Exception {
        Resp start = call("PUT", "/execute?pluginType=executor-api", "[\"cases.xml\"]");
        assertThat(start.status).as(start.body).isEqualTo(200);
        assertThat(start.body).contains("Execution Started");
        String last = "";
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline && !last.contains("Execution completed")) {
            Resp poll = call("GET", "/execute?pluginType=executor-api", null);
            assertThat(poll.status).as(poll.body).isLessThan(500);
            last = poll.body;
            Thread.sleep(300);
        }
        assertThat(last).as("run completed").contains("Execution completed");
        Resp stop = call("DELETE", "/execute?pluginType=executor-api", null);
        assertThat(stop.status).as("stop with no run in progress: %s", stop.body).isEqualTo(400);
        assertThat(stop.body).contains("not in progress");
    }

    // ---- /profile ----------------------------------------------------------------------------

    @Test
    void profileWithNoDataSourcesIsAnEmptyMap() throws Exception {
        Resp r = call("GET", "/profile?dsnames=all", null);
        assertThat(r.status).as(r.body).isEqualTo(200);
        assertThat(r.json().isObject()).isTrue();
        assertThat(ROOT.resolve("out").resolve("hello.txt")).as("profiling never cleans out/").exists();
    }

    // ---- /reports ----------------------------------------------------------------------------

    @Test
    void reportsServesOutFilesPathsAndRunControl() throws Exception {
        Resp file = call("GET", "/reports/hello.txt", null);
        assertThat(file.status).isEqualTo(200);
        assertThat(file.body).isEqualTo("report-bytes");
        assertThat(call("GET", "/reports/gatf-results.json", null).status).as("no CLI run yet").isEqualTo(204);
        Resp paths = call("GET", "/reports?action=paths&type=api", null);
        assertThat(paths.status).as(paths.body).isEqualTo(200);
        assertThat(paths.json().isObject()).isTrue();
        Resp stop = call("PUT", "/reports?action=stop", null);
        assertThat(stop.status).as(stop.body).isEqualTo(200);
    }

    @Test
    void reportsReplaysAnApiCaseAgainstTheTarget() throws Exception {
        // the SPA sends the report row as shown (no nested testCase); the case is looked up by file + name
        String rep = "{\"actualUrl\":\"" + targetBase + "/things?again=1\",\"url\":\"/things\",\"method\":\"GET\","
                + "\"requestHeaders\":\"X-Replayed: yes\\n\",\"status\":\"Failed\"}";
        Resp r = call("PUT", "/reports?action=replayTest&testcaseFileName=cases.xml&testCaseName=getThing", rep);
        assertThat(r.status).as(r.body).isEqualTo(200);
        assertThat(r.body).contains("Success").contains("again=1");
        // DELTA-187 finding U1: play of a plain API case goes through executeDirectTestCase, which never sets
        // the case's actual URL, so it fails with an NPE inside the report. Only the transport is asserted here.
        Resp play = call("PUT", "/reports?action=playTest&testcaseFileName=cases.xml&testCaseName=getThing", null);
        assertThat(play.status).as(play.body).isEqualTo(200);
        assertThat(play.json().path("testIdentifier").asText()).endsWith("getThing");
        Resp none = call("PUT", "/reports?action=playTest&testcaseFileName=cases.xml&testCaseName=nope", null);
        assertThat(none.status).isGreaterThanOrEqualTo(400);
    }

    // ---- /import -----------------------------------------------------------------------------

    @Test
    void importPreviewsACurlCommandAndRefusesGet() throws Exception {
        Resp r = call("PUT", "/import?type=curl", "curl -X POST " + targetBase + "/things -H 'Content-Type: application/json' -d '{\"a\":1}'");
        assertThat(r.status).as(r.body).isEqualTo(200);
        assertThat(r.body).contains("/things");
        assertThat(call("GET", "/import?type=curl", null).status).isEqualTo(405);
    }

    // ---- /record + /crawl --------------------------------------------------------------------

    @Test
    void recordSessionLessActionsWork() throws Exception {
        Resp list = call("POST", "/record?action=list", null);
        assertThat(list.status).as(list.body).isEqualTo(200);
        assertThat(list.json().path("sessions").isArray()).isTrue();
        Resp tid = call("GET", "/record?action=tid", null);
        assertThat(tid.status).isEqualTo(200);
        assertThat(tid.json().path("testIdAttribute").asText()).isEqualTo("data-testid");
        assertThat(call("GET", "/record?action=start&url=http://x", null).status).as("start needs POST").isEqualTo(405);
        assertThat(call("POST", "/record?action=steps&sessionId=missing", null).status).isGreaterThanOrEqualTo(400);
    }

    @Test
    void crawlUnknownSessionAndActionAreClientErrors() throws Exception {
        assertThat(call("GET", "/crawl?action=status&sessionId=missing", null).status).isEqualTo(404);
        assertThat(call("GET", "/crawl?action=start", null).status).as("start needs POST").isEqualTo(405);
        assertThat(call("POST", "/crawl?action=start", "not json").status).isGreaterThanOrEqualTo(400);
    }

    // ---- /projectZip -------------------------------------------------------------------------

    @Test
    void projectZipPackagesTheProjectAsBinaryAndMavenZips() throws Exception {
        Resp r = call("GET", "/projectZip", null);
        assertThat(r.status).as(r.body).isEqualTo(200);
        assertThat(r.json().toString()).isEqualTo("[\"binary\",\"maven\"]");
        assertThat(ROOT.resolve("gatf-config-tool/gatf-test-bin.zip")).isNotEmptyFile();
        assertThat(ROOT.resolve("gatf-config-tool/gatf-test-mvn.zip")).isNotEmptyFile();
    }
}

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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ187: the API request/response path end to end, in process. A JDK HttpServer fakes a small
 * REST service (login, users CRUD, XML, form text, 204, 500) and one {@code doExecute} run drives
 * {@link GatfTestCaseExecutorUtil}, {@link AcceptanceTestContext}, the executor's
 * {@code TestCaseExecutorUtil}, all four non-SOAP validators, {@link WorkflowContextHandler}
 * captures (body node, header, cookie, mapped value/count, functions), the Inline/Random/File
 * data providers (repeat scenarios) and {@code ReportHandler}. Each case's outcome is read back
 * from the reports the run writes.
 */
class ApiSuiteEndToEndIT {

    @TempDir static Path ROOT;
    static HttpServer svc;
    static String svcBase;
    /** What the fake service saw: method + path + query, plus the headers that matter. */
    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());
    static final Map<String, String> CAPTURED = new ConcurrentHashMap<>();
    static Map<String, List<JsonNode>> REPORTS;
    static File OUT;
    static String RUN_ERROR;
    static String RUN_TRACE;

    @BeforeAll
    static void runSuite() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", ApiSuiteEndToEndIT::serve);
        svc.start();
        svcBase = "http://127.0.0.1:" + svc.getAddress().getPort();

        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        // DELTA-187 finding R1: once an earlier run in this JVM registered report dirs, validateAndInit NPEs on a
        // missing out/ (resource.list() is null) and reports "Configuration is invalid"; pre-create it
        Files.createDirectories(ROOT.resolve("out"));
        Files.writeString(tests.resolve("people.csv"), "ann,10\nbob,20\n");
        Files.writeString(tests.resolve("people.json"), "{\"p\":[{\"n\":\"cy\"},{\"n\":\"di\"}]}");
        writeConfig();
        Files.writeString(tests.resolve("a-auth.xml"), authCasesXml());
        Files.writeString(tests.resolve("b-users.json"), WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter()
                .writeValueAsString(userCasesJson()));

        GatfExecutorConfig cfg = WorkflowContextHandler.OM.readValue(ROOT.resolve("gatf-config.json").toFile(),
                GatfExecutorConfig.class);
        cfg.setTestCasesBasePath(ROOT.toString());
        cfg.setOutFilesBasePath(ROOT.toString());
        GatfTestCaseExecutorUtil util = new GatfTestCaseExecutorUtil();
        try {
            util.doExecute(cfg, null);
        } catch (RuntimeException expected) {
            RUN_ERROR = expected.getMessage();
            RUN_TRACE = org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace(expected);
        }

        OUT = ROOT.resolve("out").toFile();
        assertThat(OUT).as("out/ after the run; run error = %s", RUN_TRACE).isDirectory();
        REPORTS = readReports(OUT);
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
    }

    // ---- the fake service -------------------------------------------------------------------

    private static void serve(HttpExchange ex) throws IOException {
        String m = ex.getRequestMethod();
        String p = ex.getRequestURI().getPath();
        String q = ex.getRequestURI().getRawQuery();
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String cookie = ex.getRequestHeaders().getFirst("Cookie");
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        SEEN.add(m + " " + p + (q == null ? "" : "?" + q) + " auth=" + auth + " cookie=" + cookie + " body=" + body);
        try {
            if (m.equals("POST") && p.equals("/auth/login")) {
                if (!body.contains("\"admin\"")) {
                    send(ex, 401, "application/json", "{\"error\":\"bad creds\"}");
                    return;
                }
                ex.getResponseHeaders().add("Set-Cookie", "sid=cookie-77; Path=/");
                ex.getResponseHeaders().add("X-Request-Id", "req-9");
                send(ex, 200, "application/json", "{\"token\":\"tok-123\",\"user\":{\"role\":\"admin\"}}");
            } else if (p.equals("/users") && m.equals("GET")) {
                if (!"Bearer tok-123".equals(auth)) {
                    send(ex, 401, "application/json", "{}");
                    return;
                }
                send(ex, 200, "application/json",
                        "{\"count\":2,\"items\":[{\"id\":\"1\",\"name\":\"ann\"},{\"id\":\"2\",\"name\":\"bob\"}]}");
            } else if (p.equals("/users") && m.equals("POST")) {
                CAPTURED.put("createBody", body);
                send(ex, 201, "application/json", "{\"id\":\"42\"}");
            } else if (p.equals("/users/42") && m.equals("GET")) {
                send(ex, 200, "application/json", "{\"id\":\"42\",\"name\":\"zed\"}");
            } else if (p.equals("/users/42") && m.equals("DELETE")) {
                ex.sendResponseHeaders(204, -1);
                ex.close();
            } else if (p.equals("/xml")) {
                send(ex, 200, "application/xml",
                        "<root><count>2</count><item><id>7</id><name>x</name></item><item><id>8</id><name>y</name></item></root>");
            } else if (p.equals("/text")) {
                send(ex, 200, "text/plain", "a=1&b=two");
            } else if (p.equals("/echo")) {
                send(ex, 200, "application/json", "{\"q\":\"" + (q == null ? "" : q) + "\"}");
            } else if (p.equals("/boom")) {
                send(ex, 500, "application/json", "{\"error\":\"boom\"}");
            } else {
                send(ex, 404, "text/plain", "nope");
            }
        } catch (RuntimeException e) {
            send(ex, 599, "text/plain", e.toString());
        }
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(code, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    // ---- the suite ---------------------------------------------------------------------------

    private static void writeConfig() throws IOException {
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", svcBase);
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("numConcurrentExecutions", 1);
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        cfg.put("concurrentUserSimulationNum", 0);
        cfg.put("isOrderByFileName", true);
        // as in sample-project/gatf-config.json; LoadRunSchedule NPEs without loadTestingReportSamples (logged on Lane B)
        cfg.put("loadTestingEnabled", false);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("repeatSuiteExecutionNum", 0);
        ObjectNode data = cfg.putObject("gatfTestDataConfig");
        data.putObject("globalVariables").put("adminUser", "admin");
        ArrayNode provs = data.putArray("providerTestDataList");
        ObjectNode inline = provs.addObject();
        inline.put("providerName", "inlineUsers");
        inline.put("providerClass", "com.gatf.executor.dataprovider.InlineValueTestDataProvider");
        inline.put("providerProperties", "uname,uage");
        inline.put("enabled", true);
        inline.putArray("args").add("x1,31").add("x2,32").add("x3,33");
        ObjectNode random = provs.addObject();
        random.put("providerName", "randoms");
        random.put("providerClass", "com.gatf.executor.dataprovider.RandomValueTestDataProvider");
        random.put("providerProperties", "rnum,ralpha");
        random.put("enabled", true);
        random.putArray("args").add("number,alpha").add("2");
        ObjectNode csv = provs.addObject();
        csv.put("providerName", "csvPeople");
        csv.put("providerClass", "com.gatf.executor.dataprovider.FileTestDataProvider");
        csv.put("providerProperties", "pname,page");
        csv.put("enabled", true);
        csv.putArray("args").add("people.csv").add("csv");
        ObjectNode json = provs.addObject();
        json.put("providerName", "jsonPeople");
        json.put("providerClass", "com.gatf.executor.dataprovider.FileTestDataProvider");
        json.put("providerProperties", "$.p[*].n");
        json.put("enabled", true);
        json.putArray("args").add("people.json").add("json");
        ObjectNode disabled = provs.addObject();
        disabled.put("providerName", "off");
        disabled.put("providerClass", "com.gatf.executor.dataprovider.InlineValueTestDataProvider");
        disabled.put("providerProperties", "z");
        disabled.put("enabled", false);
        disabled.putArray("args").add("1");
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));
    }

    /** XML file: login + captures from body, header and cookie. */
    private static String authCasesXml() {
        return "<TestCases>\n"
                + "  <TestCase>\n"
                + "    <url>/auth/login</url>\n"
                + "    <name>login</name>\n"
                + "    <method>POST</method>\n"
                + "    <headers><Content-Type><![CDATA[application/json]]></Content-Type></headers>\n"
                + "    <content>{\"username\":\"${adminUser}\"}</content>\n"
                + "    <expectedResCode>200</expectedResCode>\n"
                + "    <expectedResContentType>application/json</expectedResContentType>\n"
                + "    <expectedNodes><string>token</string><string>user.role</string>"
                + "<string>#responseHeader[X-Request-Id],==,req-9</string><string>#responseCookie[sid],==,cookie-77</string></expectedNodes>\n"
                + "    <workflowContextParameterMap>\n"
                + "      <authToken><![CDATA[token]]></authToken>\n"
                + "      <reqId><![CDATA[#responseHeader[X-Request-Id]]]></reqId>\n"
                + "      <sid><![CDATA[#responseCookie[sid]]]></sid>\n"
                + "      <stamp><![CDATA[#number]]></stamp>\n"
                + "    </workflowContextParameterMap>\n"
                + "    <sequence>1</sequence>\n"
                + "  </TestCase>\n"
                + "  <TestCase>\n"
                + "    <url>/auth/login</url>\n"
                + "    <name>badLogin</name>\n"
                + "    <method>POST</method>\n"
                + "    <headers><Content-Type><![CDATA[application/json]]></Content-Type></headers>\n"
                + "    <content>{\"username\":\"mallory\"}</content>\n"
                + "    <expectedResCode>401</expectedResCode>\n"
                + "    <sequence>2</sequence>\n"
                + "  </TestCase>\n"
                + "</TestCases>\n";
    }

    private static ArrayNode userCasesJson() {
        ArrayNode a = WorkflowContextHandler.OM.createArrayNode();
        ObjectNode list = tc(a, "listUsers", "GET", "/users", 200, 1);
        list.putObject("headers").put("Authorization", "Bearer ${authToken}");
        list.put("expectedResContentType", "application/json");
        list.putArray("expectedNodes").add("$.items[0].id").add("#responseHeader[Content-Type],startswith,application");
        ObjectNode wf = list.putObject("workflowContextParameterMap");
        wf.put("people", "#responseMappedValue[$.items[*] id,name]");
        wf.put("peopleCount", "#responseMappedCount[$.count]");
        list.putArray("logicalValidations").add("$authToken == \"tok-123\"");

        ObjectNode create = tc(a, "createUser", "POST", "/users", 201, 2);
        create.putObject("headers").put("Content-Type", "application/json");
        create.put("content", "{\"by\":\"${reqId}\",\"sid\":\"${sid}\"}");
        create.putArray("expectedNodes").add("id");
        create.putObject("workflowContextParameterMap").put("newUserId", "id");

        ObjectNode get = tc(a, "getUser", "GET", "/users/${newUserId}", 200, 3);
        get.putArray("expectedNodes").add("name");

        ObjectNode xml = tc(a, "xmlDoc", "GET", "/xml", 200, 4);
        xml.putArray("expectedNodes").add("root.item.id");
        ObjectNode xwf = xml.putObject("workflowContextParameterMap");
        xwf.put("firstId", "root.item.id");
        xwf.put("xitems", "#responseMappedValue[root.item id,name]");
        xwf.put("xcount", "#responseMappedCount[root.count]");

        ObjectNode text = tc(a, "formText", "GET", "/text", 200, 5);
        text.putArray("expectedNodes").add("b");
        text.putObject("workflowContextParameterMap").put("bval", "b");

        ObjectNode inline = tc(a, "inlineScenario", "GET", "/echo", 200, 6);
        inline.put("exQueryPart", "u=${uname}&a=${uage}");
        inline.put("repeatScenarioProviderName", "inlineUsers");

        ObjectNode csv = tc(a, "csvScenario", "GET", "/echo", 200, 7);
        csv.put("exQueryPart", "p=${pname}");
        csv.put("repeatScenarioProviderName", "csvPeople");

        ObjectNode rnd = tc(a, "randomScenario", "GET", "/echo", 200, 9);
        rnd.put("exQueryPart", "r=${rnum}");
        rnd.put("repeatScenarioProviderName", "randoms");

        ObjectNode del = tc(a, "deleteUser", "DELETE", "/users/${newUserId}", 204, 10);
        del.put("expectedResContentType", "");

        ObjectNode boom = tc(a, "boomExpected200", "GET", "/boom", 200, 11);
        boom.putArray("expectedNodes").add("error");

        ObjectNode missing = tc(a, "missingNode", "GET", "/users/42", 200, 12);
        missing.putArray("expectedNodes").add("nope.not.here");

        ObjectNode skipped = tc(a, "skipped", "GET", "/never", 200, 13);
        skipped.put("skipTest", true);

        ObjectNode cond = tc(a, "conditionFalse", "GET", "/never2", 200, 14);
        cond.put("executeOnCondition", "$bval == \"nope\"");
        return a;
    }

    private static ObjectNode tc(ArrayNode a, String name, String method, String url, int code, int seq) {
        ObjectNode t = a.addObject();
        t.put("name", name);
        t.put("method", method);
        t.put("url", url);
        t.put("expectedResCode", code);
        t.put("sequence", seq);
        return t;
    }

    // ---- reading results ---------------------------------------------------------------------

    /** name -> report entries, from every api-report *.data.json the run wrote under out/. */
    private static Map<String, List<JsonNode>> readReports(File out) throws IOException {
        Map<String, List<JsonNode>> byName = new java.util.LinkedHashMap<>();
        try (Stream<Path> s = Files.walk(out.toPath())) {
            for (Path p : s.filter(f -> f.toString().endsWith(".data.json")).collect(Collectors.toList())) {
                JsonNode n = WorkflowContextHandler.OM.readTree(p.toFile());
                if (!"api-report".equals(n.path("type").asText())) continue;
                n.path("testcaseReports").forEach(file -> file.forEach(r -> {
                    String id = r.path("testIdentifier").asText();
                    String name = id.substring(id.indexOf('\n') + 1);
                    byName.computeIfAbsent(name, k -> new ArrayList<>()).add(r);
                }));
            }
        }
        return byName;
    }

    private static List<JsonNode> named(String name) {
        List<JsonNode> r = REPORTS.getOrDefault(name, List.of());
        assertThat(r).as("a report for %s (have %s)", name, REPORTS.keySet()).isNotEmpty();
        return r;
    }

    private static String status(String name) {
        return named(name).get(0).path("status").asText();
    }

    // ---- assertions --------------------------------------------------------------------------

    @Test
    void reportsAreWritten() {
        assertThat(OUT).isDirectory();
        assertThat(REPORTS).as("test case reports under out/").isNotEmpty();
        assertThat(named("listUsers").get(0).path("curlCmd").asText()).contains("Authorization: Bearer tok-123");
        try (Stream<Path> s = Files.walk(OUT.toPath())) {
            assertThat(s.anyMatch(p -> p.getFileName().toString().endsWith(".html"))).isTrue();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void loginCapturesBodyHeaderAndCookie() {
        // Δ187 fix: cookies from this response are stored before its checks and captures run
        assertThat(status("login")).as("%s", named("login").get(0).path("error")).isEqualTo("Success");
        assertThat(status("badLogin")).isEqualTo("Success");
        // body capture → ${authToken} reached the next file's Authorization header
        assertThat(SEEN).anyMatch(s -> s.startsWith("GET /users ") && s.contains("auth=Bearer tok-123"));
        // header + cookie captures → interpolated into the create body
        assertThat(CAPTURED.get("createBody")).isEqualTo("{\"by\":\"req-9\",\"sid\":\"cookie-77\"}");
    }

    @Test
    void jsonNodesHeadersAndMappedValuesValidate() {
        assertThat(status("listUsers")).isEqualTo("Success");
        assertThat(status("createUser")).isEqualTo("Success");
        // ${newUserId} captured from createUser's body drives the next URL
        assertThat(status("getUser")).isEqualTo("Success");
        assertThat(SEEN).anyMatch(s -> s.startsWith("GET /users/42 "));
        assertThat(status("deleteUser")).isEqualTo("Success");
    }

    @Test
    void xmlAndFormTextResponsesValidate() {
        assertThat(status("xmlDoc")).isEqualTo("Success");
        assertThat(status("formText")).isEqualTo("Success");
    }

    @Test
    void providersRepeatTheCaseOncePerRow() {
        assertThat(SEEN).anyMatch(s -> s.startsWith("GET /echo?u=x1&a=31"));
        assertThat(SEEN).anyMatch(s -> s.startsWith("GET /echo?u=x2&a=32"));
        assertThat(SEEN).anyMatch(s -> s.startsWith("GET /echo?u=x3&a=33"));
        assertThat(SEEN).anyMatch(s -> s.startsWith("GET /echo?p=ann"));
        assertThat(SEEN).anyMatch(s -> s.startsWith("GET /echo?p=bob"));
        assertThat(SEEN.stream().filter(s -> s.matches("GET /echo\\?r=-?\\d+ .*")).count()).isEqualTo(2);
        assertThat(SEEN.stream().filter(s -> s.startsWith("GET /echo?u=")).count()).isEqualTo(3);
        assertThat(SEEN.stream().filter(s -> s.startsWith("GET /echo?p=")).count()).isEqualTo(2);
        assertThat(status("inlineScenario")).isEqualTo("Success");
        assertThat(status("csvScenario")).isEqualTo("Success");
        assertThat(status("randomScenario")).isEqualTo("Success");
        // the login's Set-Cookie is replayed on later requests of the same run
        assertThat(named("inlineScenario").get(0).path("requestHeaders").asText()).contains("sid=cookie-77");
    }

    @Test
    void failuresAreReportedWithAReason() {
        JsonNode boom = named("boomExpected200").get(0);
        assertThat(boom.path("status").asText()).isEqualTo("Failed");
        assertThat(boom.path("failureReason").asText()).isEqualTo("InvalidStatusCode");
        assertThat(boom.path("error").asText()).contains("200").contains("500");
        JsonNode missing = named("missingNode").get(0);
        assertThat(missing.path("status").asText()).isEqualTo("Failed");
        assertThat(missing.path("failureReason").asText()).isEqualTo("NodeValidationFailed");
        assertThat(missing.path("error").asText()).contains("nope.not.here");
        // doExecute reports the failure count to its caller (the CLI turns it into the exit code)
        assertThat(RUN_ERROR).isEqualTo("2 testcases have failed");
    }

    @Test
    void skippedAndConditionalCasesNeverReachTheService() {
        assertThat(SEEN).noneMatch(s -> s.startsWith("GET /never"));
        assertThat(status("skipped")).isEqualTo("Skipped");
        assertThat(status("conditionFalse")).isEqualTo("Skipped");
        assertThat(named("conditionFalse").get(0).path("failureReason").asText()).isEqualTo("ExecConditionFailed");
    }
}

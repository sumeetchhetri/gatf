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
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ240e: an {@code authDataProvider} whose provider is {@code "enabled": false} used to fail the auth case with an
 * {@code IndexOutOfBoundsException} (its rows are an empty list). It fails with {@code provider <name> is disabled}, as
 * Δ232 made a case's own disabled provider fail, and never calls the auth URL.
 */
class AuthProviderDisabledIT {

    @TempDir static Path ROOT;
    static HttpServer svc;
    static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());
    static List<JsonNode> REPORTS = new ArrayList<>();
    static String RUN_ERROR;

    @BeforeAll
    static void runSuite() throws Exception {
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        svc.createContext("/", AuthProviderDisabledIT::serve);
        svc.start();
        String base = "http://127.0.0.1:" + svc.getAddress().getPort();

        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(config(base)));
        ArrayNode a = WorkflowContextHandler.OM.createArrayNode();
        ObjectNode login = a.addObject();
        login.put("name", "login");
        login.put("method", "GET");
        login.put("url", "/login");
        login.put("expectedResCode", 200);
        login.put("sequence", 1);
        Files.writeString(tests.resolve("auth-cases.json"), WorkflowContextHandler.OM.writeValueAsString(a));

        GatfExecutorConfig cfg = WorkflowContextHandler.OM.readValue(ROOT.resolve("gatf-config.json").toFile(), GatfExecutorConfig.class);
        cfg.setTestCasesBasePath(ROOT.toString());
        cfg.setOutFilesBasePath(ROOT.toString());
        try {
            new GatfTestCaseExecutorUtil().doExecute(cfg, null);
        } catch (RuntimeException expected) {
            RUN_ERROR = expected.getMessage();
        }
        try (Stream<Path> s = Files.walk(ROOT.resolve("out"))) {
            for (Path p : s.filter(f -> f.toString().endsWith(".data.json")).collect(Collectors.toList())) {
                JsonNode n = WorkflowContextHandler.OM.readTree(p.toFile());
                if (!"api-report".equals(n.path("type").asText())) continue;
                n.path("testcaseReports").forEach(file -> file.forEach(REPORTS::add));
            }
        }
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
    }

    private static void serve(HttpExchange ex) throws IOException {
        SEEN.add(ex.getRequestURI().getPath());
        byte[] b = "{\"token\":\"t1\"}".getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private static ObjectNode config(String base) {
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", base);
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", true);
        cfg.put("authUrl", "/login");
        cfg.put("authExtractAuth", "token,json,token,header");
        cfg.put("authParamsDetails", "username,header,password,header");
        cfg.put("authDataProvider", "creds");
        cfg.put("soapAuthEnabled", false);
        cfg.put("numConcurrentExecutions", 1);
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        cfg.put("concurrentUserSimulationNum", 0);
        cfg.put("isOrderByFileName", true);
        cfg.put("loadTestingEnabled", false);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("repeatSuiteExecutionNum", 0);
        ObjectNode data = cfg.putObject("gatfTestDataConfig");
        ObjectNode creds = data.putArray("providerTestDataList").addObject();
        creds.put("providerName", "creds");
        creds.put("providerClass", "com.gatf.executor.dataprovider.InlineValueTestDataProvider");
        creds.put("providerProperties", "username,password");
        creds.put("enabled", false);
        creds.putArray("args").add("ann,pw1");
        return cfg;
    }

    @Test
    void theAuthCaseFailsWithTheDisabledProviderMessage() {
        JsonNode login = null;
        for (JsonNode r : REPORTS) if (r.path("testIdentifier").asText().endsWith("login")) login = r;
        assertThat(login).as("a report for the auth case (have %s; run error %s)", REPORTS, RUN_ERROR).isNotNull();
        assertThat(login.path("status").asText()).isEqualTo("Failed");
        assertThat(login.path("error").asText()).isEqualTo("provider creds is disabled");
        assertThat(login.path("errorText").asText()).doesNotContain("IndexOutOfBounds");
        assertThat(SEEN).as("the auth URL is never called").doesNotContain("/login");
    }
}

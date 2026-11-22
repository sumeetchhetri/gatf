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

import com.gatf.GatfPlugin;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.generator.core.GatfTestGeneratorUtil;
import com.gatf.ui.http.GatfHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ240c: opening a project in the console (GET /configure and every handler that loads the config) leaves
 * gatf-config.json byte-identical with its mtime; only Save (POST /configure) writes it. The configs are minimal on
 * purpose: on base the load filled in the defaults (outFilesDir, enabled, timeouts, …) and wrote the file back.
 */
class ConfigWriteBackIT {

    @TempDir static Path ROOT;
    static GatfHttpServer server;
    static String base;
    static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static final String MINIMAL = "{\n  \"baseUrl\" : \"http://localhost\",\n  \"testCaseDir\" : \"tests\"\n}\n";
    static final FileTime OLD = FileTime.fromMillis(1_600_000_000_000L);

    @BeforeAll
    static void startServer() throws Exception {
        GatfConfigToolUtil.authSrc = null;
        Files.createDirectories(ROOT.resolve("tests"));
        Files.writeString(ROOT.resolve("tests/a.sel"), "open chrome\n");
        Files.createDirectories(ROOT.resolve("configs"));
        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(ROOT.toAbsolutePath().toString());
        Function<String, GatfPlugin> f = type ->
                type.startsWith("executor") ? new GatfTestCaseExecutorUtil() : new GatfTestGeneratorUtil();
        server = GatfHttpServer.create("127.0.0.1", 0);
        server.addHttpHandler(new GatfConfigurationHandler(mojo, f), "/configure");
        server.addHttpHandler(new GatfTestCaseFilesHandler(mojo), "/testcasefiles");
        server.addHttpHandler(new GatfMiscHandler(mojo), "/misc");
        server.start();
        base = "http://127.0.0.1:" + server.getPort();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.shutdownNow();
    }

    static HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60));
        if (body != null) b.header("Content-Type", "application/json");
        b.method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
        return CLIENT.send(b.build(), BodyHandlers.ofString());
    }

    static Path minimal(String rel) throws Exception {
        Path p = ROOT.resolve(rel);
        Files.writeString(p, MINIMAL);
        Files.setLastModifiedTime(p, OLD);
        return p;
    }

    static void assertUntouched(Path p) throws Exception {
        assertThat(Files.readString(p)).as("bytes of %s", p).isEqualTo(MINIMAL);
        assertThat(Files.getLastModifiedTime(p)).as("mtime of %s", p).isEqualTo(OLD);
    }

    @Test
    void loadingTheProjectNeverWritesTheConfig() throws Exception {
        Path cfg = minimal("gatf-config.json");
        HttpResponse<String> r = send("GET", "/configure?configType=executor", null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.body()).as("defaults are still filled in, in memory").contains("\"outFilesDir\":\"out\"").contains("\"httpRequestTimeout\":10000");
        send("GET", "/testcasefiles", null);
        send("GET", "/misc", null);
        send("GET", "/configure?configType=executor", null);   // a reload
        assertUntouched(cfg);
    }

    @Test
    void switchingToAnotherConfigNeverWritesEither() throws Exception {
        minimal("gatf-config.json");
        Path other = minimal("configs/staging.json");
        HttpResponse<String> r = send("GET", "/configure?configType=executor&config=configs/staging.json", null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        send("GET", "/testcasefiles?config=configs/staging.json", null);
        assertUntouched(other);
        assertUntouched(ROOT.resolve("gatf-config.json"));
    }

    @Test
    void saveStillWritesTheConfig() throws Exception {
        Path cfg = minimal("gatf-config.json");
        String body = send("GET", "/configure?configType=executor", null).body();
        HttpResponse<String> r = send("POST", "/configure?configType=executor", body.replace("http://localhost", "http://saved.example"));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(Files.readString(cfg)).contains("http://saved.example").contains("\"outFilesDir\"");
        assertThat(Files.getLastModifiedTime(cfg)).isNotEqualTo(OLD);
    }

    @Test
    void theGeneratorConfigIsNotRewrittenOnLoadEither() throws Exception {
        Path gen = ROOT.resolve("gatf-generator.xml");
        String xml = "<configuration>\n  <enabled>true</enabled>\n</configuration>\n";
        Files.writeString(gen, xml);
        Files.setLastModifiedTime(gen, OLD);
        HttpResponse<String> r = send("GET", "/configure?configType=generator", null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(Files.readString(gen)).isEqualTo(xml);
        assertThat(Files.getLastModifiedTime(gen)).isEqualTo(OLD);
    }

    @Test
    void aProjectWithNoConfigStillGetsOneCreated() throws Exception {
        Path dir = Files.createTempDirectory("gatf-noconfig");
        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(dir.toString());
        com.gatf.executor.core.GatfExecutorConfig c = GatfConfigToolUtil.getGatfExecutorConfig(mojo, null);
        assertThat(c).isNotNull();
        assertThat(Files.readString(dir.resolve("gatf-config.json"))).contains("\"outFilesDir\"").contains("autoWait");
    }
}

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

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.db.DbConfig;
import com.gatf.db.DbQuery;
import com.gatf.db.JdbcDbProvider;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.dataprovider.SQLDatabaseTestDataSource;

/** Δ201: /datasources in-process (Grizzly + H2): list, test connection, read-only console; never a password. */
class GatfDataSourceHandlerIT {

    static final String PW = "Handler-Pw-5150";
    @TempDir static Path ROOT;
    static HttpServer server;
    static String base;
    static JdbcDbProvider keep;

    @BeforeAll
    static void start() throws Exception {
        String url = "jdbc:h2:mem:dshandler;DB_CLOSE_DELAY=-1";
        keep = new JdbcDbProvider();
        keep.open(DbConfig.builder("k").url(url).driverClass("org.h2.Driver").user("sa").password(PW).build());
        keep.execute(DbQuery.of("create table t(id int primary key)").build());
        keep.execute(DbQuery.of("insert into t values (1), (2)").build());

        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        Files.createDirectories(ROOT.resolve("tests"));
        ArrayNode list = cfg.putObject("gatfTestDataConfig").putArray("dataSourceList");
        ObjectNode ds = list.addObject();
        ds.put("dataSourceName", "shop");
        ds.put("dataSourceClass", SQLDatabaseTestDataSource.class.getName());
        ds.putArray("args").add(url).add("org.h2.Driver").add("sa").add(PW);
        ds.put("allowWrites", true);
        ObjectNode bad = list.addObject();
        bad.put("dataSourceName", "down");
        bad.put("dataSourceClass", SQLDatabaseTestDataSource.class.getName());
        bad.putArray("args").add("jdbc:h2:tcp://127.0.0.1:1/x").add("org.h2.Driver").add("sa").add(PW);
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));

        Path tool = Files.createDirectories(ROOT.resolve("gatf-config-tool"));   // templates the root context unpacks
        Files.writeString(tool.resolve("README_BINARY"), "binary");
        Files.writeString(tool.resolve("README_MAVEN"), "maven");
        Files.writeString(tool.resolve("pom.xml"), "<project/>");

        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(ROOT.toAbsolutePath().toString());
        server = new HttpServer();
        NetworkListener nl = new NetworkListener("ds-it", "127.0.0.1", 0);
        server.addListener(nl);
        GatfConfigToolUtil.handleRootContext(server, mojo);   // "/login"
        server.getServerConfiguration().addHttpHandler(new GatfDataSourceHandler(mojo), "/datasources");
        server.start();
        base = "http://127.0.0.1:" + nl.getPort();
    }

    @AfterAll
    static void stop() {
        GatfConfigToolUtil.authSrc = null;
        if (server != null) server.shutdownNow();
        if (keep != null) keep.close();
    }

    String token;

    @BeforeEach
    void loginOn() throws Exception {
        Properties p = new Properties();
        p.setProperty("admin", "s3cret");
        GatfConfigToolUtil.authSrc = p;
        HttpResponse<String> r = raw("POST", "/login?username=admin&password=s3cret", null);
        assertThat(r.statusCode()).isEqualTo(200);
        token = WorkflowContextHandler.OM.readTree(r.body()).path("token").asText();
    }

    @AfterEach
    void loginOff() {
        GatfConfigToolUtil.authSrc = null;   // other ITs in this JVM run with auth off
    }

    static HttpResponse<String> raw(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60));
        if (body != null) b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try (HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()) {
            return c.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    HttpResponse<String> get(String path) throws Exception {
        return raw("GET", path + (path.contains("?") ? "&" : "?") + "token=" + URLEncoder.encode(token, StandardCharsets.UTF_8), null);
    }

    HttpResponse<String> post(String path, String body) throws Exception {
        return raw("POST", path + (path.contains("?") ? "&" : "?") + "token=" + URLEncoder.encode(token, StandardCharsets.UTF_8), body);
    }

    @Test
    void everyRouteNeedsTheLogin() throws Exception {
        assertThat(raw("GET", "/datasources", null).statusCode()).isEqualTo(401);
        assertThat(raw("POST", "/datasources/test", "{\"name\": \"shop\"}").statusCode()).isEqualTo(401);
        assertThat(raw("POST", "/datasources/query?token=forged", "{\"name\": \"shop\", \"query\": \"select 1\"}").statusCode()).isEqualTo(401);
    }

    @Test
    void listsWithoutPasswords() throws Exception {
        HttpResponse<String> r = get("/datasources");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).doesNotContain(PW);
        JsonNode j = WorkflowContextHandler.OM.readTree(r.body());
        assertThat(j.get("dataSources").get(0).get("name").asText()).isEqualTo("shop");
        assertThat(j.get("dataSources").get(0).get("allowWrites").asBoolean()).isTrue();
        assertThat(j.get("dataSources").get(0).get("hasPassword").asBoolean()).isTrue();
        assertThat(post("/datasources", "{}").statusCode()).isEqualTo(405);
        assertThat(get("/datasources/other").statusCode()).isEqualTo(404);
    }

    @Test
    void testConnectionSuccessAndFailure() throws Exception {
        HttpResponse<String> ok = post("/datasources/test", "{\"name\": \"shop\"}");
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.body()).contains("\"ok\":true").doesNotContain(PW);
        HttpResponse<String> down = post("/datasources/test", "{\"name\": \"down\"}");
        assertThat(down.body()).contains("\"ok\":false").doesNotContain(PW);
        assertThat(post("/datasources/test", "{\"name\": \"nope\"}").statusCode()).isEqualTo(404);
        assertThat(get("/datasources/test").statusCode()).isEqualTo(405);
        assertThat(post("/datasources/test", "not json").statusCode()).isEqualTo(400);
    }

    @Test
    void consoleRunsASelectAndRefusesTheRest() throws Exception {
        HttpResponse<String> r = post("/datasources/query", "{\"name\": \"shop\", \"query\": \"select id from t order by id\", \"maxRows\": 1}");
        assertThat(r.statusCode()).isEqualTo(200);
        JsonNode j = WorkflowContextHandler.OM.readTree(r.body());
        assertThat(j.get("rows")).hasSize(1);
        assertThat(j.get("truncated").asBoolean()).isTrue();
        HttpResponse<String> del = post("/datasources/query", "{\"name\": \"shop\", \"query\": \"delete from t\"}");
        assertThat(del.statusCode()).isEqualTo(400);
        assertThat(del.body()).contains("\"refused\":true").contains("SELECT only");
        assertThat(((Number) keep.query(DbQuery.of("select count(*) c from t").build()).rows().get(0).get("C")).intValue()).isEqualTo(2);
    }
}

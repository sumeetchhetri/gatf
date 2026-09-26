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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.WorkflowContextHandler;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Δ187: REST contract tests. Each {@code GET /api/*} resource (and the api-report data file the SPA
 * renders) is reduced to a JSON-schema snapshot, compared with the committed snapshot under
 * {@code src/test/resources/contract/rest/}, and then checked against the TypeScript interface the
 * SPA reads it as ({@code frontend/src/api.ts}, {@code frontend/src/report/history.ts}): every key the
 * server sends must be declared, every required TS field must be sent, and primitive kinds must agree.
 *
 * <p>Snapshots are refreshed like the codegen goldens: {@code -Dgatf.golden.update=true}.
 */
class RestContractIT {

    @TempDir static Path ROOT;
    static HttpServer server;
    static String base;
    static com.sun.net.httpserver.HttpServer target;
    static final Path SNAPSHOTS = Path.of("src/test/resources/contract/rest");
    static final Path FRONTEND = Path.of("../frontend/src");
    static final boolean UPDATE = Boolean.getBoolean("gatf.golden.update");
    static final Map<String, JsonNode> BODIES = new LinkedHashMap<>();

    /** route (as fetched) -> snapshot name; the TS checks below name the interface for each. */
    static final Map<String, String> ROUTES = new LinkedHashMap<>();
    static {
        ROUTES.put("/api/health", "health");
        ROUTES.put("/api/plugins", "plugins");
        ROUTES.put("/api/history?limit=5", "history");
        ROUTES.put("/api/reports", "reports");
        ROUTES.put("/api/configs", "configs");
        ROUTES.put("/api/config", "config");
        ROUTES.put("/api/testfiles", "testfiles");
        ROUTES.put("/api/testfile?path=cases.xml", "testfile");
    }

    @BeforeAll
    static void seedAndStart() throws Exception {
        GatfConfigToolUtil.authSrc = null;
        target = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        target.createContext("/", ex -> {
            byte[] b = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        target.start();

        String abs = ROOT.toAbsolutePath().toString();
        Path tests = Files.createDirectories(ROOT.resolve("tests"));
        Files.createDirectories(ROOT.resolve("out"));
        ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
        cfg.put("baseUrl", "http://127.0.0.1:" + target.getAddress().getPort());
        cfg.put("testCaseDir", "tests");
        cfg.put("outFilesDir", "out");
        cfg.put("enabled", true);
        cfg.put("authEnabled", false);
        cfg.put("soapAuthEnabled", false);
        cfg.put("loadTestingReportSamples", 3);
        cfg.put("loadTestingTime", 0);
        cfg.put("concurrentUserRampUpTime", 0);
        cfg.put("concurrentUserSimulationNum", 0);   // the run NPEs without these (DELTA-187 finding R2)
        cfg.put("httpConnectionTimeout", 5000);
        cfg.put("httpRequestTimeout", 5000);
        Files.writeString(ROOT.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));
        Files.writeString(tests.resolve("cases.xml"), "<TestCases>\n  <TestCase>\n    <url>/a</url>\n    <name>ok</name>\n"
                + "    <method>GET</method>\n    <expectedResCode>200</expectedResCode>\n"
                + "    <expectedNodes><string>id</string></expectedNodes>\n  </TestCase>\n  <TestCase>\n"
                + "    <url>/b</url>\n    <name>bad</name>\n    <method>GET</method>\n    <expectedResCode>201</expectedResCode>\n"
                + "  </TestCase>\n</TestCases>\n");

        // one real API run, so /api/reports lists a report and its data file exists
        GatfExecutorConfig run = WorkflowContextHandler.OM.readValue(ROOT.resolve("gatf-config.json").toFile(), GatfExecutorConfig.class);
        run.setTestCasesBasePath(abs);
        run.setOutFilesBasePath(abs);
        try {
            new GatfTestCaseExecutorUtil().doExecute(run, null);
        } catch (RuntimeException expectedOneFailure) {
            assertThat(expectedOneFailure.getMessage()).isEqualTo("1 testcases have failed");   // "bad" expects 201
        }

        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(abs);
        server = new HttpServer();
        NetworkListener nl = new NetworkListener("contract", "127.0.0.1", 0);
        server.addListener(nl);
        server.getServerConfiguration().addHttpHandler(new GatfApiHandler(mojo), "/api");
        server.getServerConfiguration().addHttpHandler(new GatfReportsHandler(mojo, t -> new GatfTestCaseExecutorUtil()), "/reports");
        server.start();
        base = "http://127.0.0.1:" + nl.getPort();

        for (Map.Entry<String, String> e : ROUTES.entrySet()) {
            HttpResponse<String> r = get(e.getKey());
            assertThat(r.statusCode()).as("%s -> %s", e.getKey(), r.body()).isEqualTo(200);
            BODIES.put(e.getValue(), WorkflowContextHandler.OM.readTree(r.body()));
        }
        // the report data files the SPA renders, fetched through the URLs /api/reports hands out
        for (JsonNode rep : BODIES.get("reports").path("reports")) {
            String dataUrl = rep.path("dataUrl").asText("");
            if (dataUrl.isEmpty()) continue;
            HttpResponse<String> r = get(dataUrl.startsWith("/") ? dataUrl : "/" + dataUrl);
            assertThat(r.statusCode()).as(dataUrl).isEqualTo(200);
            JsonNode data = WorkflowContextHandler.OM.readTree(r.body());
            BODIES.putIfAbsent("data-" + data.path("type").asText(), data);
            if (dataUrl.endsWith("/index.data.json")) {   // the timing (TA) report sits beside the API index
                HttpResponse<String> ta = get((dataUrl.startsWith("/") ? "" : "/") + dataUrl.replace("/index.data.json", "/index-ta.data.json"));
                if (ta.statusCode() == 200) BODIES.putIfAbsent("data-ta-report", WorkflowContextHandler.OM.readTree(ta.body()));
            }
        }
    }

    @AfterAll
    static void stop() {
        if (server != null) server.shutdownNow();
        if (target != null) target.stop(0);
    }

    static HttpResponse<String> get(String path) throws Exception {
        try (HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()) {
            return c.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }

    // ---- schema derivation ---------------------------------------------------------------------

    /** A JSON-schema subset: type, properties (sorted), items. Array items are the union of all elements. */
    static ObjectNode schema(JsonNode n) {
        ObjectNode s = WorkflowContextHandler.OM.createObjectNode();
        if (n == null || n.isNull()) {
            s.put("type", "null");
        } else if (n.isObject()) {
            s.put("type", "object");
            TreeMap<String, JsonNode> props = new TreeMap<>();
            n.fields().forEachRemaining(f -> props.put(f.getKey(), schema(f.getValue())));
            ObjectNode p = s.putObject("properties");
            props.forEach(p::set);
        } else if (n.isArray()) {
            s.put("type", "array");
            JsonNode merged = null;
            for (JsonNode el : n) merged = merge(merged, schema(el));
            if (merged != null) s.set("items", merged);
        } else if (n.isTextual()) {
            s.put("type", "string");
        } else if (n.isBoolean()) {
            s.put("type", "boolean");
        } else {
            s.put("type", "number");
        }
        return s;
    }

    static JsonNode merge(JsonNode a, JsonNode b) {
        if (a == null) return b;
        if (!a.path("type").asText().equals(b.path("type").asText())) {
            // first-seen type wins, but a null never hides a real type
            return a.path("type").asText().equals("null") ? b : a;
        }
        if (a.path("type").asText().equals("object")) {
            ObjectNode m = ((ObjectNode) a).deepCopy();
            ObjectNode mp = (ObjectNode) m.get("properties");
            TreeMap<String, JsonNode> all = new TreeMap<>();
            mp.fields().forEachRemaining(f -> all.put(f.getKey(), f.getValue()));
            b.path("properties").fields().forEachRemaining(f -> all.merge(f.getKey(), f.getValue(), RestContractIT::merge));
            mp.removeAll();
            all.forEach(mp::set);
            return m;
        }
        return a;
    }

    /**
     * Values that differ between runs/machines are normalised away before the snapshot: plugin lists
     * (the SDK registry is per-JVM) keep their element shape only.
     */
    static JsonNode snapshotOf(String name) {
        ObjectNode s = schema(BODIES.get(name));
        if (name.equals("config")) {
            // the executor config itself grows with every card (GatfExecutorConfig fields): keep it opaque here
            ((ObjectNode) s.path("properties")).putObject("config").put("type", "object");
        }
        return s;
    }

    static Stream<String> snapshotNames() {
        return Stream.of("health", "plugins", "history", "reports", "configs", "config", "testfiles", "testfile",
                "data-api-report", "data-ta-report");
    }

    @ParameterizedTest(name = "{0} matches its committed schema snapshot")
    @MethodSource("snapshotNames")
    void schemaSnapshot(String name) throws IOException {
        assertThat(BODIES).as("fetched %s", name).containsKey(name);
        String actual = WorkflowContextHandler.OM.writerWithDefaultPrettyPrinter().writeValueAsString(snapshotOf(name)) + "\n";
        Path file = SNAPSHOTS.resolve(name + ".schema.json");
        if (UPDATE) {
            Files.createDirectories(SNAPSHOTS);
            Files.writeString(file, actual);
        }
        assertThat(file).as("snapshot %s (refresh with -Dgatf.golden.update=true)", file).exists();
        assertThat(actual).as("REST shape of %s changed; if intended, refresh with -Dgatf.golden.update=true and "
                + "update frontend/src/api.ts", name).isEqualTo(Files.readString(file));
    }

    // ---- the TypeScript side -------------------------------------------------------------------

    record TsField(String name, boolean optional, String type) {}

    record TsInterface(String name, Map<String, TsField> fields, boolean indexSignature) {}

    static final Map<String, TsInterface> TS = new TreeMap<>();

    static synchronized TsInterface ts(String name) throws IOException {
        if (TS.isEmpty()) {
            try (Stream<Path> s = Files.walk(FRONTEND)) {
                for (Path p : s.filter(f -> f.toString().endsWith(".ts") && !f.toString().endsWith(".test.ts")).toList()) {
                    parseInterfaces(Files.readString(p), TS);
                }
            }
        }
        TsInterface i = TS.get(name);
        assertThat(i).as("TS interface %s in frontend/src", name).isNotNull();
        return i;
    }

    static final Pattern IFACE = Pattern.compile("export interface (\\w+)\\s*\\{");
    static final Pattern FIELD = Pattern.compile("^\\s*(\\w+)(\\?)?\\s*:\\s*(.+?);?\\s*(//.*)?$");

    static void parseInterfaces(String src, Map<String, TsInterface> into) {
        Matcher m = IFACE.matcher(src);
        while (m.find()) {
            int depth = 1;
            int i = m.end();
            int start = i;
            while (i < src.length() && depth > 0) {
                char c = src.charAt(i++);
                if (c == '{') depth++;
                else if (c == '}') depth--;
            }
            String body = src.substring(start, i - 1);
            Map<String, TsField> fields = new LinkedHashMap<>();
            boolean index = false;
            int d = 0;
            for (String line : body.split("\n")) {
                if (d == 0) {
                    if (line.trim().startsWith("[")) index = true;
                    Matcher f = FIELD.matcher(line);
                    if (f.matches()) fields.put(f.group(1), new TsField(f.group(1), f.group(2) != null, f.group(3).trim()));
                }
                for (char c : line.toCharArray()) {
                    if (c == '{') d++;
                    else if (c == '}') d--;
                }
            }
            into.put(m.group(1), new TsInterface(m.group(1), fields, index));
        }
    }

    /** JSON kinds a TS type admits, or null when the type is not a plain primitive union. */
    static List<String> kinds(String tsType) {
        List<String> out = new ArrayList<>();
        for (String part : tsType.split("\\|")) {
            String t = part.trim();
            if (t.equals("string") || t.startsWith("'")) out.add("string");
            else if (t.equals("number")) out.add("number");
            else if (t.equals("boolean") || t.equals("true") || t.equals("false")) out.add("boolean");
            else if (t.equals("null")) out.add("null");
            else return null;
        }
        return out;
    }

    /** Problems found comparing one JSON object against a TS interface. */
    static List<String> check(String where, JsonNode obj, String iface) throws IOException {
        List<String> problems = new ArrayList<>();
        TsInterface t = ts(iface);
        for (Iterator<String> it = obj.fieldNames(); it.hasNext();) {
            String k = it.next();
            TsField f = t.fields().get(k);
            if (f == null) {
                if (!t.indexSignature()) problems.add(where + "." + k + " is sent but not declared in " + iface);
                continue;
            }
            List<String> allowed = kinds(f.type());
            String kind = obj.get(k).isNull() ? "null" : obj.get(k).isTextual() ? "string"
                    : obj.get(k).isNumber() ? "number" : obj.get(k).isBoolean() ? "boolean" : "other";
            if (allowed != null && !allowed.contains(kind)) {
                problems.add(where + "." + k + " is " + kind + " but " + iface + " declares " + f.type());
            }
        }
        for (TsField f : t.fields().values()) {
            if (!f.optional() && !obj.has(f.name())) problems.add(where + "." + f.name() + " is required by " + iface + " but not sent");
        }
        return problems;
    }

    static List<String> checkEach(String where, JsonNode arr, String iface) throws IOException {
        List<String> problems = new ArrayList<>();
        assertThat(arr.isArray()).as("%s is an array", where).isTrue();
        assertThat(arr.size()).as("%s has elements to check", where).isPositive();
        int i = 0;
        for (JsonNode el : arr) problems.addAll(check(where + "[" + i++ + "]", el, iface));
        return problems;
    }

    /**
     * Drift found by Δ187 and logged in DELTA-187 (C1, C2). This list may only shrink: a new mismatch fails,
     * and a fixed one fails too until it is removed from here.
     */
    static final List<String> KNOWN_DRIFT = List.of(
            "api-report.suiteStats.exStats is sent but not declared in TestSuiteStats",
            "api-report.testcaseStats[0].workflowName is required by TestCaseStat but not sent",
            "api-report.testcaseStats[1].workflowName is required by TestCaseStat but not sent");

    static void assertNoNewDrift(List<String> problems, String prefix) {
        List<String> known = KNOWN_DRIFT.stream().filter(k -> k.startsWith(prefix)).toList();
        assertThat(problems).as("REST/TS drift (update frontend/src/api.ts or the server)").containsExactlyInAnyOrderElementsOf(known);
    }

    @Test
    void reportsMatchReportsIndexAndReportArtifact() throws IOException {
        JsonNode b = BODIES.get("reports");
        List<String> p = new ArrayList<>(check("reports", b, "ReportsIndex"));
        p.addAll(checkEach("reports.reports", b.path("reports"), "ReportArtifact"));
        assertThat(p).isEmpty();
    }

    @Test
    void configsMatchConfigsIndexAndConfigInfo() throws IOException {
        JsonNode b = BODIES.get("configs");
        List<String> p = new ArrayList<>(check("configs", b, "ConfigsIndex"));
        p.addAll(checkEach("configs.configs", b.path("configs"), "ConfigInfo"));
        assertThat(p).isEmpty();
    }

    @Test
    void configMatchesConfigResponse() throws IOException {
        assertThat(check("config", BODIES.get("config"), "ConfigResponse")).isEmpty();
    }

    @Test
    void testfilesMatchTestFilesIndexAndTestFile() throws IOException {
        JsonNode b = BODIES.get("testfiles");
        List<String> p = new ArrayList<>(check("testfiles", b, "TestFilesIndex"));
        p.addAll(checkEach("testfiles.files", b.path("files"), "TestFile"));
        assertThat(p).isEmpty();
        assertThat(b.path("files").get(0).path("kind").asText()).isIn("sel", "xml", "other");
    }

    @Test
    void testfileMatchesTestFileContent() throws IOException {
        assertThat(check("testfile", BODIES.get("testfile"), "TestFileContent")).isEmpty();
    }

    @Test
    void pluginsMatchPluginInfo() throws IOException {
        assertThat(checkEach("plugins", BODIES.get("plugins"), "PluginInfo")).isEmpty();
    }

    @Test
    void historyMatchesHistoryIndex() throws IOException {
        JsonNode b = BODIES.get("history");
        List<String> p = new ArrayList<>(check("history", b, "HistoryIndex"));
        for (JsonNode run : b.path("runs")) p.addAll(check("history.runs[]", run, "HistoryRun"));
        assertThat(p).isEmpty();
    }

    @Test
    void apiReportDataMatchesApiReportData() throws IOException {
        JsonNode d = BODIES.get("data-api-report");
        List<String> p = new ArrayList<>(check("api-report", d, "ApiReportData"));
        p.addAll(check("api-report.suiteStats", d.path("suiteStats"), "TestSuiteStats"));
        p.addAll(checkEach("api-report.suiteStats.groupStats", d.path("suiteStats").path("groupStats"), "TestGroupStats"));
        for (JsonNode file : d.path("testcaseReports")) p.addAll(checkEach("api-report.testcaseReports[file]", file, "TestCaseReport"));
        assertNoNewDrift(p, "api-report.suiteStats");
    }

    @Test
    void apiTestCaseStatsMatchTestCaseStat() throws IOException {
        // DELTA-187 finding C1: TestCaseStat declares workflowName as required, but the server never sends it
        List<String> p = checkEach("api-report.testcaseStats", BODIES.get("data-api-report").path("testcaseStats"), "TestCaseStat");
        assertNoNewDrift(p, "api-report.testcaseStats");
    }

    @Test
    void taReportDataMatchesTAReportData() throws IOException {
        assertThat(check("ta-report", BODIES.get("data-ta-report"), "TAReportData")).isEmpty();
    }

    @Test
    void healthIsAFixedDocument() {
        JsonNode h = BODIES.get("health");
        assertThat(h.path("ok").asBoolean()).isTrue();
        assertThat(h.path("service").asText()).isEqualTo("gatf");
        assertThat(h.path("api").asText()).isEqualTo("v1");
    }

    @Test
    void unknownResourcesAndWritesAreRejected() throws Exception {
        assertThat(get("/api/nope").statusCode()).isEqualTo(404);
        try (HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(base + "/api/health"))
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).isEqualTo(405);
        }
        assertThat(get("/api/live?file=none.sel&after=0").statusCode()).as("no frame yet").isIn(204, 404);
    }

    @Test
    void coverageNeedsAReportInsideTheOutDir() throws Exception {
        assertThat(get("/api/coverage").statusCode()).isEqualTo(400);
        assertThat(get("/api/coverage?report=../../etc").statusCode()).as("outside the reports dir").isEqualTo(400);
        assertThat(get("/api/coverage?report=no-such-run").statusCode()).isEqualTo(400);
        String dataUrl = BODIES.get("reports").path("reports").get(0).path("dataUrl").asText();
        String report = dataUrl.replaceFirst("^/?reports/", "");
        HttpResponse<String> r = get("/api/coverage?report=" + java.net.URLEncoder.encode(report, StandardCharsets.UTF_8));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(WorkflowContextHandler.OM.readTree(r.body()).isObject()).isTrue();
    }

    @Test
    void liveValidatesItsParametersAndAnswers204WhenNoFrameIsNewer() throws Exception {
        assertThat(get("/api/live").statusCode()).isEqualTo(400);
        assertThat(get("/api/live?file=a.sel&after=x").statusCode()).isEqualTo(400);
        assertThat(get("/api/live?file=a.sel&after=0").statusCode()).isEqualTo(204);
    }

    @Test
    void theSnapshotCheckFailsOnAChangedShape() throws Exception {
        // adversarial: the comparison is not vacuous - one added key changes the snapshot text
        ObjectNode changed = ((ObjectNode) BODIES.get("health")).deepCopy();
        changed.put("extra", 1);
        String a = WorkflowContextHandler.OM.writeValueAsString(schema(BODIES.get("health")));
        String b = WorkflowContextHandler.OM.writeValueAsString(schema(changed));
        assertThat(a).isNotEqualTo(b);
        assertThat(check("x", changed, "ConfigInfo")).anyMatch(p -> p.contains("extra is sent but not declared"));
    }

    @Test
    void theTsParserReadsOptionalAndIndexSignatures() {
        Map<String, TsInterface> m = new TreeMap<>();
        parseInterfaces("export interface A {\n  x: string; // c\n  y?: number | null;\n  z: { a: string; b?: number }[];\n"
                + "  [k: string]: unknown;\n}\n", m);
        TsInterface a = m.get("A");
        assertThat(a.fields()).containsOnlyKeys("x", "y", "z");
        assertThat(a.fields().get("y").optional()).isTrue();
        assertThat(a.indexSignature()).isTrue();
        assertThat(kinds("number | null")).containsExactly("number", "null");
        assertThat(kinds("'a' | 'b'")).containsExactly("string", "string");
        assertThat(kinds("Record<string, unknown>")).isNull();
        assertThat(new File(FRONTEND.toFile(), "api.ts")).exists();
    }
}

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
package com.gatf.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Δ167 — OpenAPI drift: untested operations, undocumented endpoints and response shape drift across a run. */
class LiveDriftTest {

    private static final ObjectMapper OM = new ObjectMapper();
    private static final String BODY_SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final String INV_SHA = "89abcdef0123456789abcdef0123456789abcdef";

    @TempDir
    Path tmp;

    private static File spec(String name) throws Exception {
        return new File(LiveDriftTest.class.getResource("/imports/openapi/" + name).toURI());
    }

    private static Path run() throws Exception {
        return new File(LiveDriftTest.class.getResource("/contract/drift/petstore-run/index.data.json").toURI()).getParentFile().toPath();
    }

    /** A UI run's trace zip: network.har with stored bodies, as TraceRecorder writes it. */
    private Path traceZip(String har, String... bodies) throws Exception {
        Path z = tmp.resolve("ui-trace.zip");
        try (ZipOutputStream zo = new ZipOutputStream(new FileOutputStream(z.toFile()))) {
            zo.putNextEntry(new ZipEntry("network.har"));
            zo.write(har.getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i + 1 < bodies.length; i += 2) {
                zo.putNextEntry(new ZipEntry("resources/" + bodies[i]));
                zo.write(bodies[i + 1].getBytes(StandardCharsets.UTF_8));
            }
        }
        return z;
    }

    private static String entry(String method, String url, int status, String mime, String file) {
        return "{\"request\":{\"method\":\"" + method + "\",\"url\":\"" + url + "\",\"headers\":[]},\"response\":{\"status\":" + status
                + ",\"headers\":[],\"content\":{\"size\":1,\"mimeType\":\"" + mime + "\"" + (file == null ? "" : ",\"_file\":\"resources/" + file + "\"")
                + "}}}";
    }

    private static String har(String... entries) {
        return "{\"log\":{\"version\":\"1.2\",\"creator\":{\"name\":\"gatf\"},\"entries\":[" + String.join(",", entries) + "]}}";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> d, String k) {
        return (List<Map<String, Object>>) d.get(k);
    }

    private static List<String> col(List<Map<String, Object>> rows, String k) {
        return rows.stream().map(r -> String.valueOf(r.get(k))).collect(Collectors.toList());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> summary(Map<String, Object> d) {
        return (Map<String, Object>) d.get("summary");
    }

    private Map<String, Object> petstoreDrift() throws Exception {
        Path z = traceZip(har(
                entry("GET", "https://app.example/index.html", 200, "text/html", null),
                entry("GET", "https://petstore3.swagger.io/api/v3/store/order/7?debug=1", 200, "application/json", BODY_SHA),
                entry("GET", "https://petstore3.swagger.io/api/v3/store/inventory", 200, "application/json", INV_SHA),
                entry("OPTIONS", "https://petstore3.swagger.io/api/v3/store/inventory", 204, "", null),
                entry("GET", "https://petstore3.swagger.io/api/v3/static/logo.png", 200, "image/png", null),
                entry("GET", "https://petstore3.swagger.io/api/v3/pet/77", 200, "application/json", null),
                entry("GET", "https://app.example/pet/123", 200, "text/html", null),                     // an SPA page, not getPetById
                entry("POST", "https://www.google-analytics.com/g/collect", 204, "", null)),              // third party

                BODY_SHA, "{\"id\":7}", INV_SHA, "{\"available\":\"many\"}");
        return DriftReport.build(spec("petstore-v3.yaml"), "petstore-v3.yaml", Arrays.asList(run(), z), tmp, null);
    }

    // ---- accept: the Petstore run lists an undocumented endpoint and an untested operation ----

    @Test
    void petstoreRunListsUndocumentedEndpointAndUntestedOperation() throws Exception {
        Map<String, Object> d = petstoreDrift();
        assertThat(d.get("type")).isEqualTo("openapi-drift");
        assertThat(d.get("drift")).isEqualTo(true);
        assertThat(d.get("bases")).isEqualTo(Collections.singletonList("/api/v3"));

        // untested: never called, or only by a skipped case (deletePet)
        assertThat(col(list(d, "untested"), "operation")).containsExactly(
                "updatePet (PUT /pet)", "deletePet (DELETE /pet/{petId})", "uploadFile (POST /pet/{petId}/uploadImage)", "placeOrder (POST /store/order)");

        // undocumented: an unknown path (API report and HAR), and a known path with an undeclared method
        List<Map<String, Object>> un = list(d, "undocumented");
        assertThat(un).extracting(r -> r.get("method") + " " + r.get("path")).containsExactlyInAnyOrder(
                "GET /store/stats", "PATCH /pet/{petId}", "GET /store/order/{id}");
        Map<String, Object> patch = un.stream().filter(r -> r.get("method").equals("PATCH")).findFirst().get();
        assertThat(patch.get("reason")).isEqualTo("method not documented for /pet/{petId}");
        Map<String, Object> order = un.stream().filter(r -> "/store/order/{id}".equals(r.get("path"))).findFirst().get();
        assertThat(order.get("reason")).isEqualTo("path not in the spec");
        assertThat(order.get("sources")).isEqualTo(Collections.singletonList("ui-trace.zip"));

        Map<String, Object> s = summary(d);
        assertThat(s.get("operations")).isEqualTo(10);
        assertThat(s.get("tested")).isEqualTo(6);
        assertThat(s.get("untested")).isEqualTo(4);
        assertThat(s.get("undocumented")).isEqualTo(3);
        // index.html and the /pet/123 page (outside /api/v3), the OPTIONS preflight, logo.png and the analytics beacon
        assertThat(s.get("outOfScope")).isEqualTo(5);
    }

    @Test
    void shapeDriftIsAggregatedAcrossTheRun() throws Exception {
        Map<String, Object> d = petstoreDrift();
        Map<String, Map<String, Object>> byOp = list(d, "shapes").stream().collect(Collectors.toMap(r -> (String) r.get("operation"), r -> r));
        assertThat(byOp.keySet()).containsExactlyInAnyOrder("getPetById (GET /pet/{petId})", "findPetsByStatus (GET /pet/findByStatus)",
                "getInventory (GET /store/inventory)", "loginUser (GET /user/login)");

        Map<String, Object> pet = byOp.get("getPetById (GET /pet/{petId})");
        // 10-13 from the API run (13 had reportResponseContent=false: status only), 77 from the HAR (no stored body: status only)
        assertThat(pet.get("checked")).isEqualTo(5);
        assertThat(pet.get("failing")).isEqualTo(2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> f = (List<Map<String, Object>>) pet.get("failures");
        assertThat(f.get(0)).containsEntry("message", "/photoUrls: required property missing (expected 'photoUrls' present)").containsEntry("count", 2);
        assertThat(col(f, "message")).anyMatch(m -> m.startsWith("/status: "));   // "lost" is not in the enum

        // array indices fold to * so the same item drift counts once per response
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fs = (List<Map<String, Object>>) byOp.get("findPetsByStatus (GET /pet/findByStatus)").get("failures");
        assertThat(col(fs, "message")).contains("/*/name: required property missing (expected 'name' present)");

        // the HAR body of the inventory call came from the trace zip's resources/
        assertThat(byOp.get("getInventory (GET /store/inventory)").get("failing")).isEqualTo(1);
    }

    @Test
    void contractPointerMatchesEvenOutsideTheBasePath() throws Exception {
        // a sidecar that kept the case (API reports drop it today): the contract names the operation, whatever the URL
        SpecDoc d = SpecDoc.load(spec("petstore-v3.yaml"));
        LiveDrift.Observation o = new LiveDrift.Observation("POST", "http://localhost:8080/pet", 200, "application/json",
                "{\"name\":\"a\",\"photoUrls\":[]}", true, "r");
        o.contract = "specs/petstore-v3.yaml#/paths/~1pet/post";
        Map<String, Object> r = LiveDrift.compute(d, "petstore-v3.yaml", Collections.singletonList(o), null);
        assertThat(col(list(r, "tested"), "operation")).containsExactly("addPet (POST /pet)");
        o.contract = "other.yaml#/paths/~1pet/post";   // another spec's pointer is ignored: matched by URL, and :8080/pet is no operation path under /api/v3
        assertThat(col(list(LiveDrift.compute(d, "petstore-v3.yaml", Collections.singletonList(o), null), "tested"), "operation"))
                .containsExactly("addPet (POST /pet)");   // lenient root match for API cases
    }

    @Test
    void responseDataNeverReachesFailureKeysOrPaths() throws Exception {
        SpecDoc d = SpecDoc.load(spec("petstore-v3.yaml"));
        List<LiveDrift.Observation> obs = new ArrayList<>();
        // map keys under additionalProperties, a multi-line actual value
        obs.add(new LiveDrift.Observation("GET", "/api/v3/store/inventory", 200, "application/json", "{\"sk_live_KEY123\":\"x\"}", true, "r"));
        obs.add(new LiveDrift.Observation("GET", "/api/v3/pet/1", 200, "application/json", "{\"name\":7,\"photoUrls\":[\"SECRET-TOKEN-abc\\nmore\", 3]}", true, "r"));
        // token-like path segments: a JWT with dots, matrix session ids, a 16-char reset token
        obs.add(new LiveDrift.Observation("GET", "/api/v3/verify/eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl", 200, "application/json", "{}", true, "r"));
        obs.add(new LiveDrift.Observation("GET", "/api/v3/cart;jsessionid=0123456789abcdef0123456789abcdef", 200, "application/json", "{}", true, "r"));
        obs.add(new LiveDrift.Observation("POST", "/api/v3/reset/Zx9kQ2mP7wLr4tYb", 200, "application/json", "{}", true, "r"));
        Map<String, Object> r = LiveDrift.compute(d, "p", obs, null);
        String json = OM.writeValueAsString(r) + DriftHtml.render(r);
        assertThat(json).doesNotContain("sk_live").doesNotContain("SECRET-TOKEN").doesNotContain("eyJ").doesNotContain("0123456789abcdef")
                .doesNotContain("Zx9kQ2mP7wLr4tYb");
        assertThat(col(list(r, "undocumented"), "path")).containsExactlyInAnyOrder("/verify/{id}", "/cart", "/reset/{id}");
        assertThat(json).contains("/{key}: wrong type (expected integer)").contains("/photoUrls/*: wrong type (expected string)");
    }

    @Test
    void secretsNeverReachTheReport() throws Exception {
        String json = OM.writeValueAsString(petstoreDrift());
        assertThat(json).doesNotContain("SECRET123").doesNotContain("secretpw").doesNotContain("hunter2");
        assertThat(json).contains("/api/v3/store/stats?api_key=[redacted]");
        String html = DriftHtml.render(petstoreDrift());
        assertThat(html).doesNotContain("SECRET123").doesNotContain("hunter2");
    }

    @Test
    void failureKeyDropsActualValuesAndFoldsIndices() {
        Set<String> names = new java.util.HashSet<>(Arrays.asList("items", "id", "pets"));
        assertThat(LiveDrift.failureKey("/pets/tok_9: wrong type (expected integer, actual \"a\nb\")", names)).isEqualTo("/pets/{key}: wrong type (expected integer)");
        assertThat(LiveDrift.failureKey("/: wrong type (expected object, actual array)", names)).isEqualTo("/: wrong type (expected object)");
        assertThat(LiveDrift.failureKey("/x: odd (expected a\nb)", names)).isEqualTo("/{key}: odd (expected a …");
        // a map key containing ": " must not escape the fold
        assertThat(LiveDrift.failureKey("/pets/user: SECRETVALUE: wrong type (expected integer, actual string)", names))
                .isEqualTo("/pets/{key}: wrong type (expected integer)");
        assertThat(LiveDrift.failureKey("/items/3/id: wrong type (expected integer, actual \"x-secret\")"))
                .isEqualTo("/items/*/id: wrong type (expected integer)");
        assertThat(LiveDrift.failureKey("/: body is not valid JSON (expected JSON, actual Unexpected character ('p' (code 112)))"))
                .isEqualTo("/: body is not valid JSON (expected JSON)");
        assertThat(LiveDrift.failureKey("status 500 is not declared (declared: 200, 404)")).isEqualTo("status 500 is not declared (declared: 200, 404)");
    }

    // ---- matching ----

    @Test
    void concretePathsWinOverTemplatesAndMethodsMatter() throws Exception {
        SpecDoc d = SpecDoc.load(spec("petstore-v3.yaml"));
        List<LiveDrift.Operation> ops = LiveDrift.operations(d);
        assertThat(LiveDrift.match(ops, "GET", LiveDrift.decodedSegments("/pet/findByStatus"))[0].path).isEqualTo("/pet/findByStatus");
        assertThat(LiveDrift.match(ops, "GET", LiveDrift.decodedSegments("/pet/5"))[0].path).isEqualTo("/pet/{petId}");
        assertThat(LiveDrift.match(ops, "DELETE", LiveDrift.decodedSegments("/pet/findByStatus"))[0].path).isEqualTo("/pet/{petId}");
        LiveDrift.Operation[] m = LiveDrift.match(ops, "PATCH", LiveDrift.decodedSegments("/pet/5"));
        assertThat(m[0]).isNull();
        assertThat(m[1].path).isEqualTo("/pet/{petId}");
        assertThat(LiveDrift.match(ops, "GET", LiveDrift.decodedSegments("/pet"))[1].path).isEqualTo("/pet");
        assertThat(LiveDrift.match(ops, "GET", LiveDrift.decodedSegments("/nope"))).containsOnlyNulls();
        // percent-encoded literal segment; empty template param never matches an empty segment
        assertThat(LiveDrift.match(ops, "GET", LiveDrift.decodedSegments("/store/%69nventory"))[0].path).isEqualTo("/store/inventory");
        assertThat(LiveDrift.match(ops, "GET", LiveDrift.decodedSegments("/pet//"))[0]).isNull();
    }

    @Test
    void mixedSegmentTemplates() {
        assertThat(LiveDrift.segment("{name}.{ext}").matcher("report.pdf").matches()).isTrue();
        assertThat(LiveDrift.segment("{name}.{ext}").matcher("report").matches()).isFalse();
        assertThat(LiveDrift.segment("v{n}").matcher("v2").matches()).isTrue();
        assertThat(LiveDrift.segment("a.b").matcher("aXb").matches()).isFalse();   // literal dot, not a regex
    }

    @Test
    void basePathsFromServersAndBasePath() throws Exception {
        assertThat(LiveDrift.basePaths(SpecDoc.load(spec("petstore-v2.json")))).containsExactly("/v2");
        assertThat(LiveDrift.basePaths(SpecDoc.load(spec("petstore-v3.yaml")))).containsExactly("/api/v3");
        SpecDoc rel = new SpecDoc(OM.readTree("{\"openapi\":\"3.0.0\",\"servers\":[{\"url\":\"/\"},{\"url\":\"/api/{ver}/\",\"variables\":{\"ver\":{\"default\":\"v1\"}}}],\"paths\":{}}"), null);
        assertThat(LiveDrift.basePaths(rel)).containsExactly("/api/v1", "");
        assertThat(LiveDrift.strip("/api/v1/x/", LiveDrift.basePaths(rel))).isEqualTo("/x");
        assertThat(LiveDrift.strip("/api/v10/x", Collections.singletonList("/api/v1"))).isNull();   // prefix must end at a segment
        assertThat(LiveDrift.normBases(Arrays.asList("./api", ".", "api/"))).containsExactly("/api", "");
        assertThat(LiveDrift.pathOf("http://h:8080/a/b?x=1#f")).isEqualTo("/a/b");
        assertThat(LiveDrift.pathOf("a/b")).isEqualTo("/a/b");
        assertThat(LiveDrift.pathOf("http://h")).isEqualTo("/");
    }

    @Test
    void swagger2RunAndBaseOverride() throws Exception {
        SpecDoc d = SpecDoc.load(spec("petstore-v2.json"));
        List<LiveDrift.Observation> obs = new ArrayList<>();
        obs.add(new LiveDrift.Observation("GET", "http://localhost:9000/store/inventory", 200, "application/json", "{\"a\":1}", true, "r"));
        obs.add(new LiveDrift.Observation("GET", "http://localhost:9000/store/report", 200, "application/json", "{}", true, "r"));
        Map<String, Object> def = LiveDrift.compute(d, "petstore-v2.json", obs, null);
        assertThat(summary(def).get("outOfScope")).isEqualTo(1);   // /store/report is outside /v2 and matches nothing
        assertThat(summary(def).get("matched")).isEqualTo(1);       // lenient: /store/inventory matched at the root
        LiveDrift.Options o = new LiveDrift.Options();
        o.bases = Collections.singletonList("/");
        Map<String, Object> over = LiveDrift.compute(d, "petstore-v2.json", obs, o);
        assertThat(col(list(over, "undocumented"), "path")).containsExactly("/store/report");
    }

    @Test
    void unknownBodyChecksStatusOnly() throws Exception {
        SpecDoc d = SpecDoc.load(spec("petstore-v3.yaml"));
        LiveDrift.Observation ok = new LiveDrift.Observation("GET", "/api/v3/pet/1", 200, "application/json", null, false, "h");
        LiveDrift.Observation bad = new LiveDrift.Observation("GET", "/api/v3/pet/1", 418, "application/json", null, false, "h");
        Map<String, Object> r = LiveDrift.compute(d, "p", Arrays.asList(ok, bad), null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> f = (List<Map<String, Object>>) list(r, "shapes").get(0).get("failures");
        assertThat(col(f, "message")).containsExactly("status 418 is not declared (declared: 200, 404)");
    }

    @Test
    void limitsBoundTheReport() throws Exception {
        SpecDoc d = SpecDoc.load(spec("petstore-v3.yaml"));
        List<LiveDrift.Observation> obs = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            obs.add(new LiveDrift.Observation("GET", "/api/v3/pet/" + i, 200, "application/json", "{\"f" + i + "\":1}", true, "r"));
            obs.add(new LiveDrift.Observation("GET", "/api/v3/zone" + i + "/x", 200, "application/json", "{}", true, "r"));
        }
        LiveDrift.Options o = new LiveDrift.Options();
        o.maxChecksPerOperation = 10;
        o.maxUndocumented = 5;
        o.maxSamples = 1;
        Map<String, Object> r = LiveDrift.compute(d, "p", obs, o);
        Map<String, Object> pet = list(r, "shapes").get(0);
        assertThat(pet.get("checked")).isEqualTo(10);
        assertThat(pet.get("checksSkipped")).isEqualTo(20);
        assertThat(list(r, "undocumented")).hasSize(5);
        assertThat(summary(r).get("undocumentedDropped")).isEqualTo(25);
        assertThat((List<?>) list(r, "undocumented").get(0).get("samples")).hasSize(1);
    }

    @Test
    void idLikeSegmentsGroupAndTokensAreMasked() {
        assertThat(LiveDrift.normalisePath("/users/42/orders/9b2f6c1e-1d2a-4b3c-8d9e-0f1a2b3c4d5e/x")).isEqualTo("/users/{id}/orders/{id}/x");
        assertThat(LiveDrift.normalisePath("/reset/eyJhbGciOiJIUzI1NiJ9abc123xyz")).isEqualTo("/reset/{id}");
        assertThat(LiveDrift.normalisePath("/v/a.b-c_d;jsessionid=XYZ")).isEqualTo("/v/a.b-c_d");
        assertThat(LiveDrift.mask("https://h/cart;jsessionid=ABC/x")).isEqualTo("https://h/cart;[redacted]/x");
        assertThat(LiveDrift.host("https://U@Api.X.com:8443/p?q")).isEqualTo("api.x.com:8443");
        assertThat(LiveDrift.host("https://api.x.com:443/v1")).isEqualTo("api.x.com");
        assertThat(LiveDrift.host("http://api.x.com:80")).isEqualTo("api.x.com");
        assertThat(LiveDrift.host("http://api.x.com:443")).isEqualTo("api.x.com:443");
        assertThat(LiveDrift.normalisePath("/health")).isEqualTo("/health");
        assertThat(LiveDrift.mask("https://u:p@h/reset/eyJhbGciOiJIUzI1NiJ9abc123xyz?t=1")).isEqualTo("https://[redacted]@h/reset/[redacted]?t=[redacted]");
        assertThat(LiveDrift.mask("/a/b")).isEqualTo("/a/b");
    }

    // ---- sources ----

    @Test
    void unreadableAndForeignFilesAreSkippedNotFatal() throws Exception {
        Files.writeString(tmp.resolve("broken.data.json"), "{nope", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("sel.data.json"), "{\"type\":\"selenium-report\"}", StandardCharsets.UTF_8);
        Files.write(tmp.resolve("x-trace.zip"), new byte[] { 1, 2, 3 });
        Files.writeString(tmp.resolve("plain.json"), "{\"a\":1}", StandardCharsets.UTF_8);
        DriftSources.Result r = DriftSources.read(Arrays.asList(tmp, tmp.resolve("plain.json"), tmp.resolve("missing.har")), tmp, null);
        assertThat(r.observations).isEmpty();
        assertThat(r.skipped).anyMatch(s -> s.startsWith("broken.data.json: unreadable"))
                .anyMatch(s -> s.startsWith("x-trace.zip: unreadable"))
                .anyMatch(s -> s.startsWith("plain.json: neither"))
                .anyMatch(s -> s.startsWith("missing.har: not found"));
        assertThat(r.skipped).noneMatch(s -> s.startsWith("sel.data.json"));
    }

    @Test
    void plainHarWithInlineBodiesAndSizeCaps() throws Exception {
        String h = "{\"log\":{\"entries\":[{\"request\":{\"method\":\"GET\",\"url\":\"https://x/api/v3/store/inventory\"},"
                + "\"response\":{\"status\":200,\"content\":{\"mimeType\":\"application/json\",\"text\":\"eyJhIjoiYiJ9\",\"encoding\":\"base64\"}}},"
                + "{\"request\":{\"method\":\"GET\",\"url\":\"data:image/png;base64,AA\"},\"response\":{\"status\":200}}]}}";
        Path f = tmp.resolve("site.har");
        Files.writeString(f, h, StandardCharsets.UTF_8);
        DriftSources.Result r = DriftSources.read(Collections.singletonList(f), tmp, null);
        assertThat(r.observations).hasSize(1);
        assertThat(r.observations.get(0).body).isEqualTo("{\"a\":\"b\"}");
        assertThat(r.observations.get(0).bodyKnown).isTrue();
        DriftSources.Limits l = new DriftSources.Limits();
        l.maxHar = 10;
        assertThat(DriftSources.read(Collections.singletonList(f), tmp, l).skipped).containsExactly("site.har: too large");
    }

    @Test
    void runReadingAndContractSpecsFromTestFiles() throws Exception {
        DriftSources.Result r = DriftSources.read(Collections.singletonList(run()), run(), null);
        assertThat(r.read).containsExactly("index.data.json (11 cases)");   // the skipped deletePet case did not run
        assertThat(r.contractSpecs).isEmpty();                              // API sidecars drop the case, so no contract
        Path t = Files.createDirectories(tmp.resolve("tests/api"));
        Files.writeString(t.resolve("petstore.openapi.yaml"), "openapi: 3.0.0\npaths: {}\n", StandardCharsets.UTF_8);
        Files.writeString(t.resolve("petstore.xml"), "<TestCases><TestCase><name>a</name><contract>petstore.openapi.yaml#/paths/~1pet/post</contract></TestCase>"
                + "<TestCase contract=\"../../outside.yaml#/paths/~1x/get\"/><TestCase contract=\"missing.json#/paths/~1x/get\"/></TestCases>", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("outside.yaml"), "openapi: 3.0.0\n", StandardCharsets.UTF_8);
        assertThat(DriftSources.contractSpecsIn(tmp.resolve("tests"), null)).containsExactly("api/petstore.openapi.yaml");
        // as at run time: the test dir when not beside the file; Windows separators; spaces in names
        Files.createDirectories(tmp.resolve("tests/specs"));
        Files.writeString(tmp.resolve("tests/root.yaml"), "openapi: 3.0.0\n", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("tests/specs/b.yaml"), "openapi: 3.0.0\n", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("tests/specs/pet store.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(t.resolve("more.xml"), "<a contract=\"root.yaml#/paths/~1a/get\"/><b>\n   specs\\b.yaml#/paths/~1b/get</b>"
                + "<c contract='specs/pet store.json#/paths/~1c/get'/>", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("tests/top.xml"), "<c contract='specs/pet store.json#/paths/~1c/get'/>", StandardCharsets.UTF_8);
        assertThat(DriftSources.contractSpecsIn(tmp.resolve("tests"), null))
                .containsExactly("api/petstore.openapi.yaml", "root.yaml", "specs/b.yaml", "specs/pet store.json");
        assertThat(DriftSources.contractSpecsIn(tmp.resolve("nope"), null)).isEmpty();
    }

    @Test
    void badBase64BodyIsUnknownNotGarbage() throws Exception {
        String h = "{\"log\":{\"entries\":[{\"request\":{\"method\":\"GET\",\"url\":\"https://x/a\"},"
                + "\"response\":{\"status\":200,\"content\":{\"mimeType\":\"application/json\",\"text\":\"%%%not base64\",\"encoding\":\"base64\"}}}]}}";
        Path f = tmp.resolve("b.har");
        Files.writeString(f, h, StandardCharsets.UTF_8);
        LiveDrift.Observation o = DriftSources.read(Collections.singletonList(f), tmp, null).observations.get(0);
        assertThat(o.bodyKnown).isFalse();
        assertThat(o.body).isNull();
    }

    @Test
    void notAnOpenApiDocumentIsRejected() throws Exception {
        Path f = tmp.resolve("x.json");
        Files.writeString(f, "{\"hello\":1}", StandardCharsets.UTF_8);
        try {
            DriftReport.build(f.toFile(), "x.json", Collections.singletonList(run()), tmp, null);
            throw new AssertionError("expected a failure");
        } catch (IllegalArgumentException e) {
            assertThat(e.getMessage()).startsWith("not an OpenAPI 3 / Swagger 2 document");
        }
    }

    @Test
    void htmlIsEscaped() {
        Map<String, Object> d = new java.util.LinkedHashMap<>();
        d.put("spec", "<script>x</script>");
        d.put("undocumented", Collections.singletonList(Map.of("method", "GET", "path", "/<b>", "reason", "r", "count", 1,
                "statuses", Collections.emptyList(), "samples", Collections.singletonList("/<img src=x onerror=1>"))));
        String html = DriftHtml.render(d);
        assertThat(html).doesNotContain("<script>x").doesNotContain("<img").contains("&lt;script&gt;").contains("/&lt;b&gt;");
    }
}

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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ167 — GET /api/drift without HTTP: confinement, spec auto-pick from contracts, 400 bodies. */
class DriftRequestTest {

    @TempDir
    Path tmp;
    File out, tests;

    @BeforeEach
    void setUp() throws Exception {
        out = Files.createDirectories(tmp.resolve("out/api-run")).getParent().toFile().getCanonicalFile();
        tests = Files.createDirectories(tmp.resolve("tests")).toFile().getCanonicalFile();
        Files.copy(Path.of(DriftRequestTest.class.getResource("/contract/drift/petstore-run/index.data.json").toURI()),
                tmp.resolve("out/api-run/index.data.json"));
        Files.copy(Path.of(DriftRequestTest.class.getResource("/imports/openapi/petstore-v3.yaml").toURI()), tmp.resolve("tests/petstore-v3.yaml"));
        Files.writeString(tmp.resolve("out/api-run/index.html"), "<html></html>", StandardCharsets.UTF_8);   // what /api/reports rows name
        Files.writeString(tmp.resolve("tests/petstore-tests.xml"),
                "<TestCases><TestCase><name>addPet</name><contract>petstore-v3.yaml#/paths/~1pet/post</contract></TestCase></TestCases>", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("secret.yaml"), "openapi: 3.0.0\npaths: {}\n", StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static <T> T get(Map<String, Object> m, String k) {
        return (T) m.get(k);
    }

    @Test
    void picksTheSpecTheCasesNameAndReportsDrift() {
        DriftRequest.Reply r = DriftRequest.handle(out, tests, "api-run/index.html", null, null);
        assertThat(r.status).isEqualTo(200);
        assertThat(r.body.get("spec")).isEqualTo("petstore-v3.yaml");
        assertThat(r.body.get("specs")).isEqualTo(Collections.singletonList("petstore-v3.yaml"));
        assertThat(r.body.get("report")).isEqualTo("api-run/index.html");
        Map<String, Object> s = get(r.body, "summary");
        assertThat(s.get("untested")).isEqualTo(4);
        assertThat(s.get("undocumented")).isEqualTo(2);
        assertThat(get(r.body, "read").toString()).contains("api-run/index.data.json");   // names relative to the reports dir
    }

    @Test
    void explicitSpecAndBaseOverride() {
        DriftRequest.Reply r = DriftRequest.handle(out, tests, "api-run", "petstore-v3.yaml", "/");
        assertThat(r.status).isEqualTo(200);
        assertThat(r.body.get("bases")).isEqualTo(Collections.singletonList(""));
        // with the root as base, every /api/v3/... request is outside the spec's paths
        List<Map<String, Object>> tested = get(r.body, "tested");
        assertThat(tested).isEmpty();
        assertThat((List<?>) get(r.body, "undocumented")).isNotEmpty();
    }

    @Test
    void badRequestsAnswer400() {
        assertThat(DriftRequest.handle(out, tests, null, null, null).body.get("error")).isEqualTo("report is required");
        for (String bad : Arrays.asList("../secret.yaml", "/etc", "nope", "a\0b")) {
            DriftRequest.Reply r = DriftRequest.handle(out, tests, bad, null, null);
            assertThat(r.status).as(bad).isEqualTo(400);
            assertThat(r.body.get("error")).isEqualTo("report must name a file or folder under the reports dir");
        }
        for (String bad : Arrays.asList("../secret.yaml", "missing.yaml", "x\0y", "/../../secret.yaml")) {
            DriftRequest.Reply r = DriftRequest.handle(out, tests, "api-run", bad, null);
            assertThat(r.status).as(bad).isEqualTo(400);
            assertThat(r.body.get("error")).isEqualTo("spec must name a file under the test dir");
            assertThat(r.body.get("specs")).isEqualTo(Collections.singletonList("petstore-v3.yaml"));
        }
    }

    @Test
    void noOrSeveralContractSpecsNeedAnExplicitSpec() throws Exception {
        Files.delete(tmp.resolve("tests/petstore-v3.yaml"));   // named by the cases but not in the test dir
        DriftRequest.Reply r = DriftRequest.handle(out, tests, "api-run", "", null);
        assertThat(r.status).isEqualTo(400);
        assertThat(r.body.get("error")).isEqualTo("spec is required (no test file names a contract spec)");
        assertThat(r.body.get("specs")).isEqualTo(Collections.emptyList());

        Files.writeString(tmp.resolve("tests/a.yaml"), "openapi: 3.0.0\n", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("tests/b.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(tmp.resolve("tests/two.xml"), "<x contract=\"a.yaml#/paths/~1a/get\"/><y>b.json#/paths/~1b/get</y>", StandardCharsets.UTF_8);
        DriftRequest.Reply several = DriftRequest.handle(out, tests, "api-run", null, null);
        assertThat(several.body.get("error")).isEqualTo("spec is required (the test files name several specs)");
        assertThat(several.body.get("specs")).isEqualTo(Arrays.asList("a.yaml", "b.json"));

        Files.writeString(tmp.resolve("tests/notes.txt"), "hello: [", StandardCharsets.UTF_8);
        DriftRequest.Reply r2 = DriftRequest.handle(out, tests, "api-run", "notes.txt", null);
        assertThat(r2.status).isEqualTo(400);
        assertThat((String) r2.body.get("error")).startsWith("spec unreadable: ");
        Files.writeString(tmp.resolve("tests/plain.json"), "{\"a\":1}", StandardCharsets.UTF_8);
        assertThat((String) DriftRequest.handle(out, tests, "api-run", "plain.json", null).body.get("error")).startsWith("not an OpenAPI 3 / Swagger 2 document");
    }
}

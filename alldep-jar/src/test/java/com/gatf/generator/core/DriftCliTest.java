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
package com.gatf.generator.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Δ167 — `gatf drift`: writes openapi-drift.json + .html, exit codes. */
class DriftCliTest {

    @TempDir
    Path tmp;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();

    private int run(String... args) {
        return DriftCli.run(args, tmp.toFile(), new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private static String res(String p) throws Exception {
        return new File(DriftCliTest.class.getResource(p).toURI()).getAbsolutePath();
    }

    @Test
    void writesJsonAndHtml() throws Exception {
        String spec = res("/imports/openapi/petstore-v3.yaml");
        String runDir = new File(res("/contract/drift/petstore-run/index.data.json")).getParent();
        assertThat(run(spec, runDir, "-o", "drift")).isEqualTo(0);
        JsonNode j = new ObjectMapper().readTree(tmp.resolve("drift/openapi-drift.json").toFile());
        assertThat(j.path("type").asText()).isEqualTo("openapi-drift");
        assertThat(j.path("summary").path("untested").asInt()).isEqualTo(4);
        assertThat(j.path("summary").path("undocumented").asInt()).isEqualTo(2);
        assertThat(Files.readString(tmp.resolve("drift/openapi-drift.html"))).contains("Untested operations").contains("updatePet (PUT /pet)");
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("10 operations, 6 tested, 4 untested, 2 undocumented endpoints");
    }

    @Test
    void failOnDriftExitsTwo() throws Exception {
        String spec = res("/imports/openapi/petstore-v3.yaml");
        String runDir = new File(res("/contract/drift/petstore-run/index.data.json")).getParent();
        assertThat(run(spec, runDir, "--fail-on-drift")).isEqualTo(2);
        assertThat(tmp.resolve("openapi-drift.json")).exists();
    }

    @Test
    void usageErrorsExitOne() throws Exception {
        assertThat(run()).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("usage: gatf drift");
        assertThat(run("missing.yaml", ".")).isEqualTo(1);
        assertThat(run(res("/imports/openapi/petstore-v3.yaml"), "nope")).isEqualTo(1);
        assertThat(run("--bogus")).isEqualTo(1);
        assertThat(run("-o")).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("unknown option --bogus").contains("-o needs a value");
        assertThat(run("--help")).isEqualTo(0);
    }
}

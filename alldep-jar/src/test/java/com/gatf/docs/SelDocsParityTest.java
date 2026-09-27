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
package com.gatf.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.selenium.PluginCatalog;

/**
 * Δ190 — every script the transpiler is pinned against (codegen corpus, export corpus, sample project, dogfood;
 * SelParser ↔ Command parity is ExportParserParityTest's) documents with zero unknown statements and no structure
 * problems, every catalog keyword has a doc template, and the sample API cases document.
 */
class SelDocsParityTest {

    private static final Path ROOT = Paths.get("").toAbsolutePath().getFileName().toString().equals("alldep-jar")
            ? Paths.get("..").toAbsolutePath().normalize() : Paths.get("").toAbsolutePath();

    private static final String[] DIRS = { "alldep-jar/src/test/resources/codegen-corpus", "alldep-jar/src/test/resources/export-corpus",
            "alldep-jar/src/test/resources/docs", "sample-project", "dogfood" };

    @TempDir
    Path dir;

    private static List<Path> scripts() throws Exception {
        List<Path> out = new ArrayList<Path>();
        for (String d : DIRS) {
            try (Stream<Path> w = Files.walk(ROOT.resolve(d))) {
                out.addAll(w.filter(p -> p.toString().endsWith(".sel")).sorted().collect(Collectors.toList()));
            }
        }
        return out;
    }

    @Test
    void everyCorpusScriptDocumentsWithZeroUnknownSteps() throws Exception {
        List<String> unknown = new ArrayList<String>(), problems = new ArrayList<String>(), empty = new ArrayList<String>();
        int files = 0, cases = 0, steps = 0;
        for (Path p : scripts()) {
            SelDocs.Report r = new SelDocs.Report();
            List<TestDoc> ds = SelDocs.fromScript(p, ROOT.relativize(p).toString(), "", new SelDocs.Options(), r);
            files++;
            cases += ds.size();
            for (TestDoc d : ds) steps += d.steps.size() + d.expected.size();
            unknown.addAll(r.unknown);
            problems.addAll(r.problems);
            if (ds.isEmpty()) empty.add(p.toString());
        }
        assertThat(files).as("scripts found").isGreaterThanOrEqualTo(55);
        assertThat(unknown).as("statements with no plain-words template").isEmpty();
        assertThat(problems).as("structure the transpiler rejects").isEmpty();
        assertThat(empty).isEmpty();
        assertThat(steps).isGreaterThan(400);
        assertThat(cases).isGreaterThanOrEqualTo(files);
    }

    @Test
    void anUnknownStatementIsReportedWithItsLine() throws Exception {
        Path f = dir.resolve("t.sel");
        Files.writeString(f, "open chrome\nfrobnicate id@'x'\nsubtest \"a\"\n{\n    click id@'y'\n}\n}\n");
        SelDocs.Report r = new SelDocs.Report();
        List<TestDoc> ds = SelDocs.fromScript(f, "ui/t.sel", "ui", new SelDocs.Options(), r);
        assertThat(r.unknown).containsExactly("ui/t.sel:2: frobnicate id@'x'");
        assertThat(r.problems).containsExactly("ui/t.sel:7: closing brace without an open block");
        assertThat(ds.get(0).steps).contains("frobnicate id@'x'");   // documented as written, never dropped
    }

    @Test
    void projectPluginsAndBareSubtestCallsAreKnown() throws Exception {
        Path f = dir.resolve("p.sel");
        Files.writeString(f, "open chrome\nmyplugin a b\napi \"users.xml\"\nfunc \"login\"\n{\n    click id@'go'\n}\nlogin\n");
        SelDocs.Options o = new SelDocs.Options();
        o.plugins.add("myplugin");
        SelDocs.Report r = new SelDocs.Report();
        TestDoc d = SelDocs.fromScript(f, "p.sel", "", o, r).get(0);
        assertThat(r.unknown).isEmpty();
        assertThat(d.steps).containsExactly("Open the chrome browser", "Run plugin myplugin a b", "Call API test users.xml", "[login] Click #go");
    }

    @Test
    void everyCatalogKeywordHasADocTemplateAndTheClasspathCopyMatches() throws Exception {
        byte[] docs = Files.readAllBytes(ROOT.resolve("docs/seleasy/commands.json"));
        byte[] cp = Files.readAllBytes(ROOT.resolve("alldep-jar/src/main/resources/seleasy/commands.json"));
        assertThat(new String(cp, StandardCharsets.UTF_8)).as("regenerate with tools/gen-commands").isEqualTo(new String(docs, StandardCharsets.UTF_8));
        JsonNode cat = new ObjectMapper().readTree(docs);
        List<String> missing = new ArrayList<String>();
        for (JsonNode c : cat.path("commands")) if (!c.has("doc")) missing.add(c.path("keyword").asText());
        assertThat(missing).isEmpty();
        assertThat(StepText.get().templates()).hasSize(cat.path("commands").size());
        // the catalog really is the generator's output: every doc equals tools/gen-commands/doc-templates.json
        JsonNode tpl = new ObjectMapper().readTree(ROOT.resolve("tools/gen-commands/doc-templates.json").toFile()).path("templates");
        List<String> drift = new ArrayList<String>();
        for (JsonNode c : cat.path("commands")) {
            if (!tpl.path(c.path("keyword").asText()).asText("\u0000").equals(c.path("doc").asText())) drift.add(c.path("keyword").asText());
        }
        assertThat(drift).as("commands.json is stale: run python3 tools/gen-commands/gen_commands.py").isEmpty();
        assertThat(tpl.size()).isEqualTo(cat.path("commands").size());
        ObjectMapper om = new ObjectMapper();
        for (String copy : new String[] { "frontend/src/config/seleasyCommands.json", "vscode-extension/src/commands.json" }) {
            assertThat(om.readTree(ROOT.resolve(copy).toFile()).path("commands")).as(copy).isEqualTo(cat.path("commands"));
        }
        for (String b : PluginCatalog.BUILTIN) assertThat(StepText.PLUGINS).containsKey(b.substring(0, b.indexOf('=')));
    }

    @Test
    void sampleApiCasesDocument() throws Exception {
        File cfgFile = ROOT.resolve("sample-project/gatf-config.xml").toFile();
        GatfExecutorConfig cfg = WorkflowContextHandler.XOM.readValue(cfgFile, GatfExecutorConfig.class);
        cfg.setSeleniumExecutor(false);   // the sample config runs the UI scripts; its tests/ folder holds the API cases too
        List<TestDoc> ds = TestDocsGenerator.collect(cfg, cfgFile.getParentFile(), TestDoc.DEFAULT_REQ, null, new int[1]);
        assertThat(ds).isNotEmpty();
        for (TestDoc d : ds) {
            assertThat(d.type).isEqualTo("API");
            assertThat(d.steps).as(d.source + " / " + d.name).isNotEmpty();
            assertThat(d.expected).as(d.source + " / " + d.name).isNotEmpty();
            assertThat(d.expectedStep).hasSameSizeAs(d.expected);
        }
    }
}

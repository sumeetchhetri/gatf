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
package com.gatf.selenium;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.export.ExportOptions;
import com.gatf.export.Exporters;
import com.gatf.imports.ImportResult;
import com.gatf.imports.PlaywrightImporter;

/**
 * Δ189: every seleasy file the Playwright importer writes for the corpus (and for the specs GATF's exporter writes back
 * from them) is read by the real transpiler ({@link Command}) and its generated Java compiles — the same check the
 * docs gate runs on documentation snippets.
 */
class ImportedSelTranspilesTest {

    private static String res(String path) throws Exception {
        try (InputStream in = ImportedSelTranspilesTest.class.getResourceAsStream("/imports/" + path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void corpusImportsTranspileAndCompile(@TempDir Path tmp) throws Exception {
        Map<String, String> sel = new LinkedHashMap<String, String>();
        for (String spec : List.of("corpus/playwright/checkout.spec.ts", "corpus/playwright/imported-pages.spec.ts", "login.spec.ts")) {
            String name = spec.replaceAll(".*/", "").replace(".spec.ts", "");
            ImportResult r = new PlaywrightImporter().importSource(res(spec), name);
            sel.put(name + ".sel", r.content);
            String back = Exporters.export("playwright", name, r.content, new ExportOptions()).content;
            sel.put(name + "-reimported.sel", new PlaywrightImporter().importSource(back, name).content);
        }
        Path proj = tmp.resolve("p");
        Path tests = proj.resolve("tests");
        Files.createDirectories(tests);
        Files.copy(DocsDriftTest.REPO.resolve("alldep-jar/src/test/resources/codegen-corpus/gatf-config.xml"), proj.resolve("gatf-config.xml"));
        for (Map.Entry<String, String> e : sel.entrySet()) Files.write(tests.resolve(e.getKey()), e.getValue().getBytes(StandardCharsets.UTF_8));
        GatfExecutorConfig config = Command.getConfig(proj.resolve("gatf-config.xml").toString(), proj.toString());
        config.setTestCasesBasePath(proj.toString());
        config.setOutFilesBasePath(proj.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        List<String> problems = new ArrayList<String>();
        int n = 0;
        for (String name : sel.keySet()) {
            n++;
            try {
                Command cmd = Command.read(ctx.getResourceFile(name), new ArrayList<String>(), ctx);
                String java = cmd.javacode();
                if (java == null || java.isEmpty()) problems.add(name + ": transpiled to nothing");
                else {
                    String err = DocsDriftTest.compile(java, tmp.resolve("javac-" + n));
                    if (err != null) problems.add(name + ": generated Java does not compile: " + err);
                }
            } catch (Throwable t) {
                problems.add(name + ": " + DocsDriftTest.reason(t) + "\n" + sel.get(name));
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n\n", problems));
    }
}

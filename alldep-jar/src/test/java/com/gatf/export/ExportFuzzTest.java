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
package com.gatf.export;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.selenium.SelFuzz;

/**
 * Δ203: the exporters on the transpiler's escaping fuzz ({@link SelFuzz}), and the TypeScript check of the whole
 * exported corpus.
 * <ul>
 * <li>every fuzzed script exports to Selenium Java without throwing, and all of them compile in one javac run;</li>
 * <li>every .sel in the repo (export corpus, codegen corpus, sample-project, dogfood) and every fuzzed script exports
 * to Playwright, and {@code tsc --noEmit} (e2e's own TypeScript, strict) accepts all of them. That needs
 * {@code npm ci} in e2e/: without it the check is skipped, unless CI=true or {@code -Dgatf.export.tsc.require=true}.</li>
 * </ul>
 */
class ExportFuzzTest {

    static final int SCRIPTS = Integer.getInteger("gatf.fuzz.scripts", 240);

    @TempDir
    Path tmp;

    static List<String> fuzz() {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < SCRIPTS; i++) out.add(SelFuzz.script(203_000L + i, i % 2 == 1).text);
        return out;
    }

    @Test
    void fuzzedScriptsExportAndCompileAsSeleniumJava() throws Exception {
        Path src = Files.createDirectories(tmp.resolve("src"));
        List<Path> sources = new ArrayList<Path>();
        List<String> fuzz = fuzz();
        for (int i = 0; i < fuzz.size(); i++) {
            ExportResult r;
            try {
                r = Exporters.export(SeleniumJavaExporter.ID, "fuzz-" + i, fuzz.get(i), new ExportOptions());
            } catch (RuntimeException e) {
                fail("fuzz script " + i + " does not export: " + e + "\n" + fuzz.get(i));
                return;
            }
            Path f = src.resolve(r.fileName);
            Files.write(f, r.content.getBytes(StandardCharsets.UTF_8));
            sources.add(f);
        }
        ExportSeleniumCompileTest.compile(sources, Files.createDirectories(tmp.resolve("classes")));
    }

    @Test
    void corpusAndFuzzedPlaywrightExportsTypecheck() throws Exception {
        Path e2e = Repo.path("e2e");
        Path tsc = e2e.resolve("node_modules/typescript/bin/tsc");
        boolean require = Boolean.getBoolean("gatf.export.tsc.require") || "true".equalsIgnoreCase(System.getenv("CI"));
        if (!Files.isRegularFile(tsc)) {
            assertTrue(!require, "no " + tsc + ": run npm ci in e2e/ (the TypeScript check of the exported corpus is required here)");
            assumeTrue(false, "no e2e/node_modules: run npm ci in e2e/ for the TypeScript check of the exported corpus");
        }
        Path out = e2e.resolve("export/.generated-corpus");
        if (Files.exists(out)) {
            try (Stream<Path> w = Files.walk(out)) {
                for (Path p : w.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(p);
            }
        }
        Files.createDirectories(out);
        int n = 0;
        List<Path> all = new ArrayList<Path>();
        all.addAll(ExportGoldenTest.sels(ExportGoldenTest.DIR));
        all.addAll(ExportGoldenTest.sels(SeleniumJavaGoldenTest.DIR));
        all.addAll(ExportGoldenTest.sels(Repo.path("alldep-jar/src/test/resources/codegen-corpus")));
        all.addAll(ExportGoldenTest.sels(Repo.path("sample-project")));
        all.addAll(ExportGoldenTest.sels(Repo.path("dogfood")));
        for (Path sel : all) {
            ExportResult r;
            try {
                r = Exporters.export("playwright", "repo-" + n, ExportGoldenTest.read(sel), new ExportOptions());
            } catch (ExportException e) {
                continue;   // a script that cannot be exported at all says so; ExportGoldenTest checks nothing is lost otherwise
            }
            Files.write(out.resolve(String.format("r%03d-", n++) + r.fileName), ("// " + sel.getFileName() + "\n" + r.content).getBytes(StandardCharsets.UTF_8));
        }
        int corpus = n;
        for (String s : fuzz()) {
            ExportResult r = Exporters.export("playwright", "fuzz-" + n, s, new ExportOptions());
            Files.write(out.resolve(String.format("f%03d-", n++) + r.fileName), r.content.getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(corpus > 60, "corpus exports: " + corpus);
        ProcessBuilder pb = new ProcessBuilder("node", tsc.toString(), "-p", e2e.resolve("export/tsconfig.corpus.json").toString(), "--noEmit")
                .directory(e2e.toFile()).redirectErrorStream(true);
        Path logFile = out.resolve("tsc.log");
        pb.redirectOutput(logFile.toFile());   // to a file, so the timeout below can fire on a hung tsc
        Process p = pb.start();
        boolean done = p.waitFor(5, TimeUnit.MINUTES);
        if (!done) p.destroyForcibly();
        assertTrue(done, "tsc timed out");
        String log = new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8);
        assertTrue(p.exitValue() == 0, "tsc --noEmit fails on the exported Playwright specs (" + out + File.separator + "):\n"
                + (log.length() > 20000 ? log.substring(0, 20000) : log));
        System.out.println("[Δ203 tsc] " + corpus + " repo scripts + " + (n - corpus) + " fuzzed scripts exported to Playwright typecheck");
    }
}

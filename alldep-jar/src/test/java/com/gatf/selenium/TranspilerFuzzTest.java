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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;

/**
 * Δ203: an escaping fuzz for the seleasy → Java transpiler, and its line map. Seeded scripts put quotes, backslashes,
 * unicode (and unicode escapes), {@code $} / Velocity references, comment openers and closers into values, names,
 * locators and comments, in .sel files whose own names are awkward. Each script either is a parse error on one of its
 * lines, or its generated Java compiles (all of them in one javac run), and every {@code GATF_LINE} marker names the
 * script and a statement line of it ({@link SelCompileErrors#selLineFor} reads it back).
 */
class TranspilerFuzzTest {

    /** File names for the generated scripts: a space, a quote, $ and backslashes (unicode names depend on the JVM's file encoding). */
    static final String[] FILES = { "plain.sel", "with space.sel", "it's.sel", "dollar$x.sel", "back\\slash.sel", "u\\u000a.sel" };

    static AcceptanceTestContext context(Path tmp) throws Exception {
        Path proj = tmp.resolve("p");
        Files.createDirectories(proj.resolve("tests"));
        Files.copy(DocsDriftTest.REPO.resolve("alldep-jar/src/test/resources/codegen-corpus/gatf-config.xml"), proj.resolve("gatf-config.xml"));
        GatfExecutorConfig config = Command.getConfig(proj.resolve("gatf-config.xml").toString(), proj.toString());
        config.setTestCasesBasePath(proj.toString());
        config.setOutFilesBasePath(proj.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        return ctx;
    }

    /** Transpiles {@code sel} as tests/{@code rel}; returns null when the generated Java compiles, else javac's first error. */
    static String compileError(Path tmp, AcceptanceTestContext ctx, String rel, String sel) throws Exception {
        Path f = tmp.resolve("p").resolve("tests").resolve(rel);
        Files.createDirectories(f.getParent());
        Files.write(f, sel.getBytes(StandardCharsets.UTF_8));
        String gen = Command.read(ctx.getResourceFile(rel), new ArrayList<String>(), ctx).javacode();
        return DocsDriftTest.compile(gen, Files.createTempDirectory(tmp, "javac"));
    }

    @Test
    void goToQuotesAndBackslashesReachTheUrlAsWritten(@TempDir Path tmp) throws Exception {
        AcceptanceTestContext ctx = context(tmp);
        String gen = Command.read(fileWith(tmp, ctx, "goto.sel", "open chrome\ngoto 'http://x/?q=\"a\"&r=\\d'\ngoto 'http://x/?q=\"b'\n"), new ArrayList<String>(), ctx).javacode();
        assertTrue(gen.contains("navigateTo(___cw___, evaluate(\"http://x/?q=\\\"a\\\"&r=\\\\d\"));"), gen);   // was a ######uuid###### placeholder
        assertTrue(gen.contains("navigateTo(___cw___, evaluate(\"http://x/?q=\\\"b\"));"), gen);                     // was uncompilable
        assertTrue(DocsDriftTest.compile(gen, tmp.resolve("javac")) == null);
    }

    static java.io.File fileWith(Path tmp, AcceptanceTestContext ctx, String rel, String sel) throws Exception {
        Files.write(tmp.resolve("p").resolve("tests").resolve(rel), sel.getBytes(StandardCharsets.UTF_8));
        return ctx.getResourceFile(rel);
    }

    @Test
    void referenceVarExamplesCompile(@TempDir Path tmp) throws Exception {
        AcceptanceTestContext ctx = context(tmp);
        // docs/seleasy/REFERENCE.md var examples, plus single-quoted text: String x = 123455; / 'Ada' did not compile
        String sel = "open chrome\nvar var0 \"Some text\"\nvar var1 @var0\nvar var2 123455\nvar var3 123.455\nvar var4 true\n"
                + "var var5 new java.util.Date()\nvar who 'Ada Lovelace'\nvar q 'it\"s \\\\ $v{who}'\nvar e ''\n"
                // expressions that compiled before Δ203 keep their value: a quoted concatenation, a trailing semicolon
                + "var cat 'a' + \"b\" + 'c'\nvar semi String.valueOf(1);\n";
        String err = compileError(tmp, ctx, "vars.sel", sel);
        assertTrue(err == null, err);
        String gen = Command.read(ctx.getResourceFile("vars.sel"), new ArrayList<String>(), ctx).javacode();
        assertTrue(gen.contains("String var0 = \"Some text\";"), gen);
        assertTrue(gen.contains("String var2 = java.util.Objects.toString(123455, null);"), gen);
        assertTrue(gen.contains("String who = \"Ada Lovelace\";"), gen);
        assertTrue(gen.contains("String cat = java.util.Objects.toString('a' + \"b\" + 'c', null);"), gen);
        assertTrue(gen.contains("String semi = java.util.Objects.toString(String.valueOf(1), null);"), gen);
    }

    @Test
    void subtestNamesAreEscaped(@TempDir Path tmp) throws Exception {
        AcceptanceTestContext ctx = context(tmp);
        String sel = "open chrome\nsubtest 'a\\@b \\u000d c\"d'\n{\nclick id@x\n}\n";
        assertTrue(compileError(tmp, ctx, "st.sel", sel) == null);
    }

    /**
     * The codegen corpus is transpiled by CodegenGoldenTest only (its goldens are text); here its generated Java also
     * compiles (05-variables-code did not: String var2 = 123455;).
     */
    @Test
    void everyCodegenCorpusScriptCompiles(@TempDir Path tmp) throws Exception {
        AcceptanceTestContext ctx = context(tmp);
        List<String> problems = new ArrayList<String>();
        int n = 0;
        try (java.util.stream.Stream<Path> w = Files.list(DocsDriftTest.REPO.resolve("alldep-jar/src/test/resources/codegen-corpus/tests"))) {
            for (Path p : w.filter(x -> x.toString().endsWith(".sel")).sorted().collect(java.util.stream.Collectors.toList())) {
                n++;
                String rel = p.getFileName().toString();
                try {
                    String err = compileError(tmp, ctx, rel, new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                    if (err != null) problems.add(rel + ": " + err);
                } catch (Throwable t) {
                    problems.add(rel + ": " + DocsDriftTest.reason(t));
                }
            }
        }
        assertTrue(n >= 32, "corpus scripts: " + n);
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** Δ207 merge: genDebugInfo_ (Command.java) writes the .sel path into a Java block comment unescaped. */
    @Test
    @org.junit.jupiter.api.Disabled("Δ207 merge: a .sel path holding '*/' (a directory whose name ends in '*') ends the GATF_LINE comment; fix in Command.genDebugInfo_")
    void aPathWithAStarSlashStillCompiles(@TempDir Path tmp) throws Exception {
        AcceptanceTestContext ctx = context(tmp);
        assertTrue(compileError(tmp, ctx, "star*/inner.sel", "open chrome\ngoto http://127.0.0.1/\nclick id@x\n") == null);
    }

    /** Δ207 merge: after a var, Command.get reads a block comment as the var's raw value and emits it as Java, unescaped. */
    @Test
    @org.junit.jupiter.api.Disabled("Δ207 merge: a /* */ block right after a var is emitted as raw Java; a backslash-u002A/ in it ends the comment and the rest is compiled as code")
    void aBlockCommentAfterAVarStaysAComment(@TempDir Path tmp) throws Exception {
        AcceptanceTestContext ctx = context(tmp);
        String sel = "open chrome\nvar v 'a'\n/* \\u002A/ x\nc */\n";
        assertTrue(compileError(tmp, ctx, "vc.sel", sel) == null);
    }

    static final Pattern MARKER = Pattern.compile("/\\*GATF_(?:ST_|OP_)?LINE@(.*?):(\\d+)\\*/");

    @Test
    void fuzzedScriptsAreParseErrorsOrCompile(@TempDir Path tmp) throws Exception {
        Path tests = tmp.resolve("p").resolve("tests");
        AcceptanceTestContext ctx = context(tmp);

        List<String> problems = new ArrayList<String>();
        Map<Path, String> javaSources = new LinkedHashMap<Path, String>();
        Map<Path, String> origin = new LinkedHashMap<Path, String>();
        Map<Path, java.util.Set<Integer>> invalid = new LinkedHashMap<Path, java.util.Set<Integer>>();
        int scripts = Integer.getInteger("gatf.fuzz.scripts", 240), parseErrors = 0, markers = 0;
        Path src = Files.createDirectories(tmp.resolve("src"));
        for (int i = 0; i < scripts; i++) {
            SelFuzz.Script sc = SelFuzz.script(203_000L + i, i % 2 == 1);   // even seeds: valid values only
            String sel = sc.text;
            String fname = (i < FILES.length ? FILES[i] : "f" + i + "/" + FILES[i % FILES.length]);
            Path f = tests.resolve(fname);
            Files.createDirectories(f.getParent());
            Files.write(f, sel.getBytes(StandardCharsets.UTF_8));
            String rel = tests.relativize(f).toString();
            String gen;
            try {
                gen = Command.read(ctx.getResourceFile(rel), new ArrayList<String>(), ctx).javacode();
            } catch (Command.GatfSelCodeParseError e) {
                parseErrors++;
                if (sc.invalidLines.isEmpty()) problems.add(rel + ": a script with valid values only is a parse error (" + DocsDriftTest.reason(e) + ")\n" + sel);
                List<Command.GatfSelCodeParseError> all = e.getAllErrors() != null && !e.getAllErrors().isEmpty() ? e.getAllErrors() : List.of(e);
                for (Command.GatfSelCodeParseError pe : all) {
                    Object[] d = pe.getDetails();
                    int ln = d != null && d[1] instanceof Integer ? (Integer) d[1] : -1;
                    if (ln < 1 || ln > sel.split("\n", -1).length) problems.add(rel + ": parse error without a line of the script (" + DocsDriftTest.reason(pe) + ")\n" + sel);
                }
                continue;
            } catch (Throwable t) {
                problems.add(rel + ": " + t + "\n" + sel);
                continue;
            }
            // line map: every marker names this script and one of its non-blank lines
            String[] selLines = sel.split("\n", -1);
            List<String> jl = gen.lines().collect(java.util.stream.Collectors.toList());
            for (int j = 0; j < jl.size(); j++) {
                Matcher m = MARKER.matcher(jl.get(j));
                while (m.find()) {
                    markers++;
                    int ln = Integer.parseInt(m.group(2));
                    if (!m.group(1).endsWith(Command.esc(f.getFileName().toString()))) problems.add(rel + ": GATF_LINE names file '" + m.group(1) + "'");
                    if (ln < 1 || ln > selLines.length || selLines[ln - 1].isBlank()) problems.add(rel + ": GATF_LINE " + ln + " is not a statement line");
                    Object[] back = SelCompileErrors.selLineFor(jl, j + 1);
                    if (back == null || !Integer.valueOf(ln).equals(back[1])) problems.add(rel + ": selLineFor(" + (j + 1) + ") = " + (back == null ? null : back[1]) + ", marker says " + ln);
                }
            }
            Matcher cl = Pattern.compile("\\bpublic\\s+(?:final\\s+)?class\\s+(\\w+)").matcher(gen);
            if (!cl.find()) {
                problems.add(rel + ": no public class in the generated code");
                continue;
            }
            Path out = src.resolve("s" + i).resolve(cl.group(1) + ".java");
            javaSources.put(out, gen);
            origin.put(out, rel + "\n" + sel);
            invalid.put(out, sc.invalidLines);
        }
        assertTrue(javaSources.size() > scripts / 3, "only " + javaSources.size() + " of " + scripts + " fuzzed scripts transpiled (" + parseErrors + " parse errors)");
        assertTrue(markers > javaSources.size(), "GATF_LINE markers: " + markers);
        for (Map.Entry<Path, String> e : javaSources.entrySet()) {
            Files.createDirectories(e.getKey().getParent());
            Files.write(e.getKey(), e.getValue().getBytes(StandardCharsets.UTF_8));
        }
        List<String> args = new ArrayList<String>(List.of("-nowarn", "-Xmaxerrs", "100000", "-proc:none", "-encoding", "UTF-8", "-cp",
                System.getProperty("java.class.path"), "-d", Files.createDirectories(tmp.resolve("classes")).toString()));
        for (Path p : javaSources.keySet()) args.add(p.toString());
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int rc = ToolProvider.getSystemJavaCompiler().run(null, null, err, args.toArray(new String[0]));
        // per generated file, its first compile error (later ones may be cascades)
        Map<Path, Integer> firstError = new LinkedHashMap<Path, Integer>();
        Map<Path, String> firstText = new LinkedHashMap<Path, String>();
        for (String l : err.toString(StandardCharsets.UTF_8).split("\n")) {
            if (!l.contains(": error:")) continue;
            for (Path p : javaSources.keySet()) {
                String pre = p.toString() + ":";
                if (!l.startsWith(pre)) continue;
                int at = Integer.parseInt(l.substring(pre.length(), l.indexOf(':', pre.length())));
                if (!firstError.containsKey(p) || at < firstError.get(p)) {
                    firstError.put(p, at);
                    firstText.put(p, l.substring(l.indexOf("error:")));
                }
            }
        }
        int ownErrors = 0;
        for (Map.Entry<Path, Integer> e : firstError.entrySet()) {
            List<String> jl = javaSources.get(e.getKey()).lines().collect(java.util.stream.Collectors.toList());
            Object[] back = SelCompileErrors.selLineFor(jl, e.getValue());
            Integer selLine = back == null ? null : (Integer) back[1];
            if (selLine != null && invalid.get(e.getKey()).contains(selLine)) {
                ownErrors++;   // the script broke the string rule on that line, and the error is reported there
                continue;
            }
            String code = e.getValue() <= jl.size() ? jl.get(e.getValue() - 1).trim() : "";
            problems.add("does not compile: " + firstText.get(e.getKey()) + " (reported on .sel line " + selLine + ", invalid lines "
                    + invalid.get(e.getKey()) + ")\n  java: " + code + "\n  sel:  " + origin.get(e.getKey()).replace("\n", "\n        "));
        }
        if (rc != 0 && firstError.isEmpty()) problems.add("javac exit " + rc + "\n" + err);
        System.out.println("[Δ203 fuzz] " + scripts + " scripts: " + javaSources.size() + " compiled, " + parseErrors + " parse errors, " + markers + " GATF_LINE markers, " + ownErrors
                + " compile errors on a line that broke the string rule");
        assertTrue(problems.isEmpty(), problems.size() + " problem(s):\n" + String.join("\n\n", problems.subList(0, Math.min(Integer.getInteger("gatf.fuzz.show", 15), problems.size()))));
    }
}

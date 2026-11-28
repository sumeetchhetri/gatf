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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.SearchContext;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

import com.gatf.executor.core.AcceptanceTestContext;

/**
 * Δ240d: seleasy codegen and runtime bugs. Every test failed on the wave-2 base (gatf-wave6-1 + fix1..fix5) except four
 * regression guards that passed there and must keep passing: a {@code ??} miss in a body (a RuntimeException, which the
 * old code already re-threw), negated bodies, {@code ??~} in a body and {@code if a & b}.
 *
 * The if tests transpile with the real code generator, swap only the browser calls for stubs (a condition lookup
 * answers from a set of present ids, a hard lookup ({@code ??}, a click's own lookup) throws as the runtime's
 * {@code handleWaitFuncWL} does when the element is missing, a click records its id) and run the result.
 */
class Delta240dSeleasyFixesTest {

    // ------------------------------------------------------------------ the stubbed runner

    static final Pattern LOOKUP = Pattern.compile("___ce___ = handleWaitFuncWL\\(.*?new String\\[\\] \\{evaluate\\(\"([^\"]*)\"\\).*\\);");
    static final Pattern MARKER = Pattern.compile("/\\*GATF_(?:ST_|OP_)?LINE@[^*]*\\*/__set__cln__\\(\"[^\"]*\"\\);");

    /** The generated statements from the first if flag to the end of the test body, with the browser calls stubbed. */
    static String stubbed(String gen) {
        int s = gen.indexOf("boolean ___ifcnt___");
        int e = gen.indexOf("pushResult(new SeleniumTestResult", s);
        assertTrue(s > 0 && e > s, "no if chain in the generated Java");
        // one lookup per line: the conditions of `if a & b` are emitted on one line
        String body = MARKER.matcher(gen.substring(s, e)).replaceAll("").replace("___ce___ = handleWaitFuncWL", "\n___ce___ = handleWaitFuncWL");
        StringBuilder out = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            Matcher m = LOOKUP.matcher(line);
            if (m.find()) {
                String stub;
                if (line.contains("\"click\"")) stub = "__ran(\"" + m.group(1) + "\"); ___ce___ = null;";
                else if (line.contains("\"Element not found by selector")) stub = "___ce___ = __get(\"" + m.group(1) + "\");";   // ?? / ??~: throws when missing
                else stub = "___ce___ = __find(\"" + m.group(1) + "\");";                                                  // an if condition: noExcep
                line = line.substring(0, m.start()) + stub + line.substring(m.end());
            }
            assertTrue(!line.contains("handleWaitFuncWL") && !line.contains("___cw___"), "unstubbed browser call: " + line);
            out.append(line).append('\n');
        }
        return out.toString();
    }

    static final String CHAIN_CLASS = "import java.util.*;\nimport com.gatf.GatfAssert;\npublic class %s {\n"
            + "  public static Set<String> present; public static List<String> ran = new ArrayList<String>(); public static List<String> soft = new ArrayList<String>();\n"
            + "  static List<Object> __find(String id) { return present.contains(id) ? new ArrayList<Object>(List.of(id)) : new ArrayList<Object>(); }\n"
            + "  static List<Object> __get(String id) { if (!present.contains(id)) throw new RuntimeException(\"Element not found by selector id@'\" + id + \"'\"); return __find(id); }\n"
            + "  static void __ran(String id) { ran.add(id); }\n"
            + "  static void __soft_fail__(RuntimeException e) { soft.add(e.getMessage()); }\n"
            + "  public static List<String> run(Set<String> p) throws Exception {\n"
            + "    present = p; ran = new ArrayList<String>(); soft = new ArrayList<String>(); List<Object> ___ce___ = null;\n"
            + "%s\n    return ran;\n  }\n}\n";

    /** Compiles the sources (class name → source) with ECJ, the compiler the shaded jar bundles (a JDK's javac is found first by the ServiceLoader, so ECJ is named). */
    static String compileAll(Map<String, String> sources, Path dir) throws Exception {
        JavaCompiler jc = (JavaCompiler) Class.forName("org.eclipse.jdt.internal.compiler.tool.EclipseCompiler").getDeclaredConstructor().newInstance();
        List<Path> files = new ArrayList<Path>();
        Path src = Files.createDirectories(dir.resolve("src")), out = Files.createDirectories(dir.resolve("classes"));
        for (Map.Entry<String, String> e : sources.entrySet()) {
            Matcher pk = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;").matcher(e.getValue());
            Path d = pk.find() ? Files.createDirectories(src.resolve(pk.group(1).replace('.', '/'))) : src;
            Path f = d.resolve(e.getKey() + ".java");
            Files.write(f, e.getValue().getBytes(StandardCharsets.UTF_8));
            files.add(f);
        }
        DiagnosticCollector<JavaFileObject> diag = new DiagnosticCollector<JavaFileObject>();
        try (StandardJavaFileManager fm = jc.getStandardFileManager(diag, null, StandardCharsets.UTF_8)) {
            List<String> opts = Arrays.asList("-g", "-proc:none", "-nowarn", "-source", "21", "-target", "21", "-encoding", "UTF-8", "-classpath", System.getProperty("java.class.path"), "-d", out.toString());
            boolean ok = jc.getTask(null, fm, diag, opts, null, fm.getJavaFileObjectsFromPaths(files)).call();
            if (ok) return null;
        }
        StringBuilder b = new StringBuilder(jc.getClass().getName()).append(':');
        diag.getDiagnostics().stream().filter(d -> d.getKind() == javax.tools.Diagnostic.Kind.ERROR).limit(5)
                .forEach(d -> b.append("\n  ").append(d.getSource() == null ? "" : d.getSource().getName()).append(':').append(d.getLineNumber()).append(' ').append(d.getMessage(Locale.ROOT)));
        return b.toString();
    }

    static String gen(Path tmp, String name, String sel) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve(name));
        AcceptanceTestContext ctx = TranspilerFuzzTest.context(dir);
        return Command.read(TranspilerFuzzTest.fileWith(dir, ctx, name + ".sel", sel), new ArrayList<String>(), ctx).javacode();
    }

    /** Outcome of a stubbed run: the clicks that ran, the soft failures and the error that ended it (or null). */
    record Outcome(List<String> ran, List<String> soft, Throwable error) {}

    static final class Runner implements AutoCloseable {
        final URLClassLoader cl;
        final Class<?> k;

        Runner(Path dir, String cls, String body) throws Exception {
            Map<String, String> m = new LinkedHashMap<String, String>();
            m.put(cls, String.format(CHAIN_CLASS, cls, body));
            String err = compileAll(m, dir);
            assertNull(err, err + "\n" + m.get(cls));
            cl = new URLClassLoader(new URL[] { dir.resolve("classes").toUri().toURL() }, Delta240dSeleasyFixesTest.class.getClassLoader());
            k = cl.loadClass(cls);
        }

        @SuppressWarnings("unchecked")
        Outcome run(Set<String> present) throws Exception {
            Throwable err = null;
            try {
                k.getMethod("run", Set.class).invoke(null, present);
            } catch (InvocationTargetException e) {
                err = e.getCause();
            }
            return new Outcome(new ArrayList<String>((List<String>) k.getField("ran").get(null)), new ArrayList<String>((List<String>) k.getField("soft").get(null)), err);
        }

        public void close() throws Exception {
            cl.close();
        }
    }

    static Runner runner(Path tmp, String name, String sel) throws Exception {
        return new Runner(Files.createDirectories(tmp.resolve("run-" + name)), "Chain_" + name.replaceAll("\\W", "_"), stubbed(gen(tmp, name, sel)));
    }

    static Set<String> set(String... ids) {
        return new LinkedHashSet<String>(Arrays.asList(ids));
    }

    static final String BOOM = "#jif(true) throw new AssertionError(\"boom\");";

    // ------------------------------------------------------------------ 1. a positive if's body fails the script

    @Test
    void anAssertionErrorInAPositiveIfBodyFailsTheScriptAndStopsTheBody(@TempDir Path tmp) throws Exception {
        String sel = "open chrome\ngoto http://127.0.0.1/\nif id@'a'\n{\n\tclick id@'x'\n\t" + BOOM + "\n\tclick id@'y'\n}\nelse\n{\n\tclick id@'z'\n}\nclick id@'after'\n";
        try (Runner r = runner(tmp, "body", sel)) {
            Outcome o = r.run(set("a", "x", "y", "z", "after"));
            assertNotNull(o.error(), "the failure in the body must fail the script, ran " + o.ran());
            assertTrue(o.error() instanceof AssertionError, String.valueOf(o.error()));
            assertEquals(List.of("x"), o.ran(), "the rest of the body, the else and the next line must not run");
            Outcome none = r.run(set("x", "y", "z", "after"));
            assertNull(none.error());
            assertEquals(List.of("z", "after"), none.ran());
        }
    }

    @Test
    void aFailingHardAssertionInAPositiveIfBodyFailsTheScript(@TempDir Path tmp) throws Exception {
        // ?? throws a RuntimeException from handleWaitFuncWL when the element is missing; it must fail the script too
        String sel = "open chrome\ngoto http://127.0.0.1/\n? id@'a'\n{\n\tclick id@'x'\n\t?? id@'missing'\n\tclick id@'y'\n}\nclick id@'after'\n";
        try (Runner r = runner(tmp, "hard", sel)) {
            Outcome o = r.run(set("a", "x", "y", "after"));
            assertNotNull(o.error());
            assertEquals(List.of("x"), o.ran());
        }
    }

    @Test
    void elseIfBodiesAndNestedChainsPropagateTheirFailures(@TempDir Path tmp) throws Exception {
        String sel = "open chrome\ngoto http://127.0.0.1/\nif id@'a'\n{\n\tclick id@'x'\n}\nelse if id@'b'\n{\n\tclick id@'y'\n\t" + BOOM
                + "\n\tclick id@'y2'\n}\n:? id@'c'\n{\n\tclick id@'w'\n}\nelse\n{\n\tif id@'d'\n\t{\n\t\tclick id@'n'\n\t\t" + BOOM
                + "\n\t\tclick id@'n2'\n\t}\n\tclick id@'z'\n}\nclick id@'after'\n";
        try (Runner r = runner(tmp, "elseif", sel)) {
            Set<String> clicks = set("x", "y", "y2", "w", "n", "n2", "z", "after");
            Outcome b = r.run(with(clicks, "b"));
            assertNotNull(b.error(), "else-if body failure");
            assertEquals(List.of("y"), b.ran());
            Outcome d = r.run(with(clicks, "d"));
            assertNotNull(d.error(), "nested if inside else failure");
            assertEquals(List.of("n"), d.ran());
            Outcome c = r.run(with(clicks, "c", "d"));
            assertNull(c.error());
            assertEquals(List.of("w", "after"), c.ran());
            Outcome none = r.run(clicks);
            assertNull(none.error());
            assertEquals(List.of("z", "after"), none.ran());
        }
    }

    @Test
    void negatedBodiesStillPropagate(@TempDir Path tmp) throws Exception {
        String sel = "open chrome\ngoto http://127.0.0.1/\nifnot id@'a'\n{\n\tclick id@'x'\n\t" + BOOM + "\n\tclick id@'y'\n}\n:?! id@'b'\n{\n\tclick id@'w'\n}\nclick id@'after'\n";
        try (Runner r = runner(tmp, "neg", sel)) {
            Outcome o = r.run(set("x", "y", "w", "after"));
            assertNotNull(o.error());
            assertEquals(List.of("x"), o.ran());
            Outcome a = r.run(set("a", "x", "y", "w", "after"));
            assertNull(a.error());
            assertEquals(List.of("w", "after"), a.ran());
        }
    }

    @Test
    void softAssertionsInABodyStaySoft(@TempDir Path tmp) throws Exception {
        String sel = "open chrome\ngoto http://127.0.0.1/\nif id@'a'\n{\n\tclick id@'x'\n\t??~ id@'missing'\n\tclick id@'y'\n}\nclick id@'after'\n";
        try (Runner r = runner(tmp, "soft", sel)) {
            Outcome o = r.run(set("a", "x", "y", "after"));
            assertNull(o.error());
            assertEquals(List.of("x", "y", "after"), o.ran());
            assertEquals(1, o.soft().size(), "the soft failure is recorded: " + o.soft());
        }
    }

    @Test
    void aMultiConditionIfIsTakenOnlyWhenEveryConditionHolds(@TempDir Path tmp) throws Exception {
        String sel = "open chrome\ngoto http://127.0.0.1/\nif id@'a' & id@'b'\n{\n\tclick id@'x'\n}\nelse\n{\n\tclick id@'z'\n}\nclick id@'after'\n";
        try (Runner r = runner(tmp, "and", sel)) {
            Set<String> clicks = set("x", "z", "after");
            assertEquals(List.of("x", "after"), r.run(with(clicks, "a", "b")).ran());
            assertEquals(List.of("z", "after"), r.run(with(clicks, "a")).ran());
            assertEquals(List.of("z", "after"), r.run(with(clicks, "b")).ran());
            assertEquals(List.of("z", "after"), r.run(clicks).ran());
        }
    }

    static Set<String> with(Set<String> base, String... more) {
        Set<String> s = new LinkedHashSet<String>(base);
        s.addAll(Arrays.asList(more));
        return s;
    }

    // ------------------------------------------------------------------ 2. deep nesting compiles (and runs right)

    /** The Δ240 O2 shape: `if a { ifnot b { ifnot c { if d {} else {} } else {} } else ifnot e {} else {} } else {}`. */
    static final String FOUR_DEEP = "if id@'a'\n{\n\tifnot id@'b'\n\t{\n\t\tifnot id@'c'\n\t\t{\n\t\t\tif id@'d'\n\t\t\t{\n\t\t\t\tclick id@'d1'\n\t\t\t}\n"
            + "\t\t\telse\n\t\t\t{\n\t\t\t\tclick id@'d2'\n\t\t\t}\n\t\t}\n\t\telse\n\t\t{\n\t\t\tclick id@'c2'\n\t\t}\n\t}\n\telse ifnot id@'e'\n\t{\n\t\tclick id@'e1'\n\t}\n"
            + "\telse\n\t{\n\t\tclick id@'e2'\n\t}\n}\nelse\n{\n\tclick id@'a2'\n}\n";

    @Test
    void theFourDeepShapeCompilesAndRunsOneBranchPerLevel(@TempDir Path tmp) throws Exception {
        String sel = "open chrome\ngoto http://127.0.0.1/\n" + FOUR_DEEP + "click id@'after'\n";
        String java = gen(tmp, "fourdeep", sel);
        Map<String, String> m = new LinkedHashMap<String, String>();
        m.put(className(java), java);
        assertNull(compileAll(m, Files.createDirectories(tmp.resolve("ecj-fourdeep"))));
        Tree t = new Tree(List.of(chain(br("if", "a", false, chain(br("ifnot", "b", true, chain(br("ifnot", "c", true, chain(br("if", "d", false, click("d1")), br("else", null, false, click("d2")))),
                br("else", null, false, click("c2")))), br("else ifnot", "e", true, click("e1")), br("else", null, false, click("e2")))), br("else", null, false, click("a2")))));
        try (Runner r = runner(tmp, "fourdeep-run", sel)) {
            for (int mask = 0; mask < 32; mask++) {
                Set<String> present = set("d1", "d2", "c2", "e1", "e2", "a2", "after");
                String[] ids = { "a", "b", "c", "d", "e" };
                for (int i = 0; i < 5; i++) if ((mask & (1 << i)) != 0) present.add(ids[i]);
                Outcome o = r.run(present);
                assertNull(o.error(), "present=" + present);
                assertEquals(t.expected(present).ran(), o.ran(), "present=" + present);
            }
        }
    }

    /** A random if / ifnot / ? / ?! / else if / else ifnot / :? / :?! / else / : nesting (depth ≤ 6) must compile and run one branch per chain. */
    @Test
    void randomIfNestingCompilesAndRunsAsWritten(@TempDir Path tmp) throws Exception {
        Random rnd = new Random(240L);
        int scripts = 60;
        Map<String, String> full = new LinkedHashMap<String, String>();
        List<Tree> trees = new ArrayList<Tree>();
        List<String> sels = new ArrayList<String>();
        for (int i = 0; i < scripts; i++) {
            int[] ids = { 0 };
            int depth = 1 + rnd.nextInt(6);
            List<St> top = new ArrayList<St>(block(rnd, depth, ids));
            top.add(0, randomChain(rnd, depth - 1, ids));   // the stubbed runner starts at the first chain
            Tree t = new Tree(top);
            String sel = "open chrome\ngoto http://127.0.0.1/\n" + t.sel() + "click id@'after'\n";
            String java = gen(tmp, "fz" + i, sel);
            full.put(className(java), java);
            trees.add(t);
            sels.add(sel);
        }
        String err = compileAll(full, Files.createDirectories(tmp.resolve("ecj-fuzz")));
        assertNull(err, err);
        int runs = 0;
        for (int i = 0; i < scripts; i++) {
            Tree t = trees.get(i);
            try (Runner r = runner(tmp, "fzr" + i, sels.get(i))) {
                for (int k = 0; k < 12; k++) {
                    Set<String> present = new LinkedHashSet<String>(t.clicks());
                    present.add("after");
                    for (int c = 0; c < CONDS; c++) if (rnd.nextBoolean()) present.add("c" + c);
                    Outcome o = r.run(present);
                    Outcome want = t.expected(present);
                    assertEquals(want.ran(), o.ran(), "script " + i + " present=" + present + "\n" + sels.get(i));
                    assertEquals(want.error() != null, o.error() != null, "script " + i + " error " + o.error() + " present=" + present + "\n" + sels.get(i));
                    runs++;
                }
            }
        }
        System.out.println("[Δ240d fuzz] " + scripts + " scripts compiled together, " + runs + " stubbed runs matched");
    }

    static String className(String java) {
        Matcher cl = Pattern.compile("\\bpublic\\s+(?:final\\s+)?class\\s+(\\w+)").matcher(java);
        assertTrue(cl.find(), "no public class");
        return cl.group(1);
    }

    // a tiny model of an if tree, its seleasy text and what it must run
    static final int CONDS = 5;

    sealed interface St permits Click, Boom, Chain {}
    record Click(String id) implements St {}
    record Boom() implements St {}
    record Chain(List<Br> brs) implements St {}
    record Br(String kw, String cond, boolean neg, List<St> body) {}

    static St click(String id) { return new Click(id); }
    static St chain(Br... b) { return new Chain(List.of(b)); }
    static Br br(String kw, String cond, boolean neg, St... body) { return new Br(kw, cond, neg, List.of(body)); }

    static final String[][] FIRST = { { "if", "0" }, { "ifnot", "1" }, { "?", "0" }, { "?!", "1" } };
    static final String[][] MIDDLE = { { "else if", "0" }, { "else ifnot", "1" }, { ":?", "0" }, { ":?!", "1" } };

    static List<St> block(Random rnd, int depth, int[] ids) {
        List<St> out = new ArrayList<St>();
        int n = rnd.nextInt(4);   // 0..3 statements: an empty block is legal
        for (int i = 0; i < n; i++) {
            int k = rnd.nextInt(10);
            if (depth > 0 && k < 4) out.add(randomChain(rnd, depth - 1, ids));
            else if (k == 9) out.add(new Boom());
            else out.add(new Click("k" + ids[0]++));
        }
        return out;
    }

    static Chain randomChain(Random rnd, int depth, int[] ids) {
        List<Br> brs = new ArrayList<Br>();
        String[] f = FIRST[rnd.nextInt(FIRST.length)];
        brs.add(new Br(f[0], "c" + rnd.nextInt(CONDS), f[1].equals("1"), block(rnd, depth, ids)));
        int mids = rnd.nextInt(3);
        for (int i = 0; i < mids; i++) {
            String[] m = MIDDLE[rnd.nextInt(MIDDLE.length)];
            brs.add(new Br(m[0], "c" + rnd.nextInt(CONDS), m[1].equals("1"), block(rnd, depth, ids)));
        }
        if (rnd.nextBoolean()) brs.add(new Br(rnd.nextBoolean() ? "else" : ":", null, false, block(rnd, depth, ids)));
        return new Chain(brs);
    }

    record Tree(List<St> top) {
        String sel() {
            StringBuilder b = new StringBuilder();
            write(top, "", b);
            return b.toString();
        }

        static void write(List<St> block, String ind, StringBuilder b) {
            for (St s : block) {
                if (s instanceof Click c) b.append(ind).append("click id@'").append(c.id()).append("'\n");
                else if (s instanceof Boom) b.append(ind).append(BOOM).append('\n');
                else for (Br br : ((Chain) s).brs()) {
                    b.append(ind).append(br.kw()).append(br.cond() == null ? "" : " id@'" + br.cond() + "'").append('\n').append(ind).append("{\n");
                    write(br.body(), ind + "\t", b);
                    b.append(ind).append("}\n");
                }
            }
        }

        Set<String> clicks() {
            Set<String> s = new LinkedHashSet<String>();
            collect(top, s);
            return s;
        }

        static void collect(List<St> block, Set<String> s) {
            for (St x : block) {
                if (x instanceof Click c) s.add(c.id());
                else if (x instanceof Chain ch) for (Br br : ch.brs()) collect(br.body(), s);
            }
        }

        Outcome expected(Set<String> present) {
            List<String> ran = new ArrayList<String>();
            boolean boom = !exec(top, present, ran);
            if (!boom) ran.add("after");
            return new Outcome(ran, List.of(), boom ? new AssertionError("boom") : null);
        }

        /** Runs the block; false when a Boom ended the script. */
        static boolean exec(List<St> block, Set<String> present, List<String> ran) {
            for (St s : block) {
                if (s instanceof Click c) ran.add(c.id());
                else if (s instanceof Boom) return false;
                else for (Br br : ((Chain) s).brs()) {
                    if (br.cond() == null || present.contains(br.cond()) != br.neg()) {
                        if (!exec(br.body(), present, ran)) return false;
                        break;
                    }
                }
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ 3. scroll keys are released

    @Test
    void scrollKeysPressAndReleaseTheirKey(@TempDir Path tmp) throws Exception {
        Map<String, Integer> keys = new LinkedHashMap<String, Integer>();
        keys.put("scrollup", java.awt.event.KeyEvent.VK_UP);
        keys.put("scrolldown", java.awt.event.KeyEvent.VK_DOWN);
        keys.put("scrollpageup", java.awt.event.KeyEvent.VK_PAGE_UP);
        keys.put("scrollpagedown", java.awt.event.KeyEvent.VK_PAGE_DOWN);
        for (Map.Entry<String, Integer> k : keys.entrySet()) {
            String java = gen(tmp, k.getKey(), "open chrome\ngoto http://127.0.0.1/\n" + k.getKey() + "\n");
            Matcher m = Pattern.compile("\\.(keyPress|keyRelease)\\((\\d+)\\);").matcher(java);
            List<String> calls = new ArrayList<String>();
            while (m.find()) calls.add(m.group(1) + "(" + m.group(2) + ")");
            assertEquals(List.of("keyPress(" + k.getValue() + ")", "keyRelease(" + k.getValue() + ")"), calls, k.getKey());
        }
        // robot keypress stays press-only (it is the documented keydown)
        String robot = gen(tmp, "robot", "open chrome\ngoto http://127.0.0.1/\nrobot keypress 65\n");
        assertTrue(robot.contains(".keyPress(65);") && !robot.contains(".keyRelease(65);"), robot);
    }

    /** 6.0 (merge): a robot/scroll-key line first in an if body no longer replaces the condition's lookup. */
    @Test
    void aRobotLineFirstInAnIfBodyKeepsTheLookup(@TempDir Path tmp) throws Exception {
        String code = gen(tmp, "ifrobot", "open chrome\ngoto http://127.0.0.1/\nif id@'menu'\n{\n    scrolldown\n}\n");
        assertTrue(code.contains("evaluate(\"menu\")"), "the if still looks up id@menu");
        Matcher m = Pattern.compile("\\.keyPress\\(" + java.awt.event.KeyEvent.VK_DOWN + "\\);").matcher(code);
        int n = 0;
        while (m.find()) n++;
        assertEquals(1, n, "the key is pressed once, in the body");
    }

    // ------------------------------------------------------------------ 4. relative directions in any case

    static final String[] DIRECTIONS = { "Above", "BELOW", "LeftOf", "RIGHTOF", "nEaR" };

    @Test
    void relativeDirectionsAreLowerCasedAtParseTime(@TempDir Path tmp) throws Exception {
        for (String d : DIRECTIONS) {
            String java = gen(tmp, "rel" + d, "open chrome\ngoto http://127.0.0.1/\n?? relative tag@'input' " + d + " id@'anchor'\n");
            String low = d.toLowerCase(Locale.ROOT);
            assertTrue(java.contains(", \"" + low + "\", "), d + " must reach the runtime as " + low);
            assertFalse(java.contains("\"" + d + "\"") && !d.equals(low), d + " leaked in its written case");
        }
    }

    @Test
    void theRuntimeAppliesEveryDirectionInAnyCase() {
        WebElement anchor = element("anchor"), target = element("target");
        List<Object> seen = new ArrayList<Object>();
        InvocationHandler h = (p, m, a) -> {
            switch (m.getName()) {
                case "findElements": return new ArrayList<WebElement>(List.of(anchor));
                case "executeScript": seen.add(a[1]); return new ArrayList<WebElement>(List.of(target));
                case "hashCode": return 1;
                case "equals": return p == a[0];
                case "toString": return "fake-driver";
                default: return m.getReturnType() == boolean.class ? Boolean.FALSE : null;
            }
        };
        Object d = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebDriver.class, JavascriptExecutor.class }, h);
        for (String dir : DIRECTIONS) {
            List<WebElement> el = SeleniumTest.getElements((WebDriver) d, (SearchContext) d, "id@anchor", "tag@input", dir, null);
            assertEquals(List.of(target), el, dir + " must apply the relative locator, not return the anchor");
        }
        assertEquals(DIRECTIONS.length, seen.size());
    }

    /** A remote element (Selenium serialises it as an element reference when it builds the relative-locator script call). */
    static WebElement element(String name) {
        org.openqa.selenium.remote.RemoteWebElement e = new org.openqa.selenium.remote.RemoteWebElement();
        e.setId(name);
        return e;
    }

    // ------------------------------------------------------------------ 5. throwParseError without a location

    @Test
    void throwParseErrorWithoutALocationIsAParseError() {
        Command c = new Command(null, new CommandState());
        assertNull(c.fileLineDetails);
        GatfSelCodeParseError e = assertThrows(GatfSelCodeParseError.class, () -> c.throwParseError(null, new RuntimeException("why")));
        assertTrue(e.getMessage().contains("Error parsing command"), e.getMessage());
        assertEquals("why", e.getDetails()[3]);
        GatfSelCodeParseError e2 = assertThrows(GatfSelCodeParseError.class, () -> c.throwParseError(null));
        assertNotNull(e2.getDetails());
        assertEquals("Error parsing command: why", Command.parseErrorText(e));
    }
}

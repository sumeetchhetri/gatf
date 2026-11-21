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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;

/**
 * Δ240: an if chain runs exactly one branch: the first whose condition holds, else the {@code else} block. The chain is
 * transpiled by the real code generator; only the browser calls are swapped for stubs (an element lookup answers from a
 * set of present ids, a click records its id), and the result is compiled and run for every combination of present
 * elements. Covers {@code ifnot}, {@code ?!}, {@code else ifnot}, {@code :?!}, {@code else if}, {@code :?} and {@code else}.
 *
 * Finding (fixed here): a negated block ran in the {@code catch(AssertionError)} of its lookup but left the chain's flag
 * at "element found", so after {@code ifnot b {p} else {q}} both blocks ran when b was absent and neither ran when b was
 * present; a negated {@code else if} let later branches run too.
 */
class Delta240IfChainBehaviourTest {

    /** One branch of a chain: the keyword line ({@code null} cond for {@code else}), whether it is negated, its click id. */
    record Branch(String line, String cond, boolean negated, String click) {}

    static Branch b(String keyword, String cond, boolean negated, String click) {
        return new Branch(keyword + (cond == null ? "" : " id@'" + cond + "'"), cond, negated, click);
    }

    static String script(List<Branch> chain) {
        StringBuilder s = new StringBuilder("open chrome\ngoto http://127.0.0.1/\n");
        for (Branch br : chain) s.append(br.line).append("\n{\n\tclick id@'").append(br.click).append("'\n}\n");
        return s.append("click id@'after'\n").toString();
    }

    /** What the chain must run: the first branch whose condition holds (or the else), then the line after it. */
    static List<String> expected(List<Branch> chain, Set<String> present) {
        List<String> r = new ArrayList<String>();
        for (Branch br : chain) {
            boolean holds = br.cond == null || present.contains(br.cond) != br.negated;
            if (holds) { r.add(br.click); break; }
        }
        r.add("after");
        return r;
    }

    static final Pattern LOOKUP = Pattern.compile("___ce___ = handleWaitFuncWL\\(.*?new String\\[\\] \\{evaluate\\(\"([^\"]*)\"\\).*\\);");
    static final Pattern MARKER = Pattern.compile("/\\*GATF_(?:ST_|OP_)?LINE@[^*]*\\*/__set__cln__\\(\"[^\"]*\"\\);");

    /** The generated statements from the first if flag to the end of the test body, with the browser calls stubbed. */
    static String stubbed(String gen) {
        int s = gen.indexOf("boolean ___ifcnt___");
        int e = gen.indexOf("pushResult(new SeleniumTestResult", s);
        assertTrue(s > 0 && e > s, "no if chain in the generated Java");
        String body = MARKER.matcher(gen.substring(s, e)).replaceAll("");
        StringBuilder out = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            Matcher m = LOOKUP.matcher(line);
            if (m.find()) {
                String stub = line.contains("\"click\"") ? "__ran(\"" + m.group(1) + "\"); ___ce___ = null;" : "___ce___ = __find(\"" + m.group(1) + "\");";
                line = line.substring(0, m.start()) + stub + line.substring(m.end());
            }
            assertTrue(!line.contains("handleWaitFuncWL") && !line.contains("___cw___"), "unstubbed browser call: " + line);
            out.append(line).append('\n');
        }
        return out.toString();
    }

    static URLClassLoader compile(Path dir, String body) throws Exception {
        String src = "import java.util.*;\nimport com.gatf.GatfAssert;\npublic class Chain {\n"
                + "  static Set<String> present; static List<String> ran = new ArrayList<String>();\n"
                + "  static List<Object> __find(String id) { return present.contains(id) ? new ArrayList<Object>(List.of(id)) : new ArrayList<Object>(); }\n"
                + "  static void __ran(String id) { ran.add(id); }\n"
                + "  public static List<String> run(Set<String> p) throws Exception {\n"
                + "    present = p; ran = new ArrayList<String>(); List<Object> ___ce___ = null;\n"
                + body + "\n    return ran;\n  }\n}\n";
        Path java = dir.resolve("Chain.java");
        Files.write(java, src.getBytes(StandardCharsets.UTF_8));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        java.io.ByteArrayOutputStream diag = new java.io.ByteArrayOutputStream();
        int rc = javac.run(null, null, diag, "-proc:none", "-classpath", System.getProperty("java.class.path"), "-d", dir.toString(), java.toString());
        assertEquals(0, rc, diag.toString(StandardCharsets.UTF_8) + "\n" + src);
        return new URLClassLoader(new URL[] { dir.toUri().toURL() }, Delta240IfChainBehaviourTest.class.getClassLoader());
    }

    static void check(Path root, String name, List<Branch> chain) throws Exception {
        Path tmp = Files.createDirectories(root.resolve(name));
        AcceptanceTestContext ctx = TranspilerFuzzTest.context(tmp);
        File f = TranspilerFuzzTest.fileWith(tmp, ctx, name + ".sel", script(chain));
        String gen = Command.read(f, new ArrayList<String>(), ctx).javacode();
        Path out = Files.createDirectories(tmp.resolve("chain-" + name));
        try (URLClassLoader cl = compile(out, stubbed(gen))) {
            Method run = cl.loadClass("Chain").getMethod("run", Set.class);
            List<String> conds = new ArrayList<String>();
            for (Branch br : chain) if (br.cond != null) conds.add(br.cond);
            for (int mask = 0; mask < (1 << conds.size()); mask++) {
                Set<String> present = new LinkedHashSet<String>();
                for (int i = 0; i < conds.size(); i++) if ((mask & (1 << i)) != 0) present.add(conds.get(i));
                @SuppressWarnings("unchecked") List<String> ran = (List<String>) run.invoke(null, present);
                assertEquals(expected(chain, present), ran, name + " with present=" + present);
            }
        }
    }

    @Test
    void ifnotThenElseRunsExactlyOneBlock(@TempDir Path tmp) throws Exception {
        check(tmp, "ifnot-else", List.of(b("ifnot", "b", true, "p"), b("else", null, false, "q")));
    }

    @Test
    void shortNegatedFormsRunExactlyOneBlock(@TempDir Path tmp) throws Exception {
        check(tmp, "short", List.of(b("?!", "a", true, "x"), b(":?!", "b", true, "y"), b(":", null, false, "z")));
    }

    @Test
    void theCorpus22ChainRunsExactlyOneBlock(@TempDir Path tmp) throws Exception {
        // codegen-corpus/tests/22-transpiler-fixes.sel: ? first / else ifnot second / else ifnot third / :
        check(tmp, "corpus22", List.of(b("?", "first", false, "first"), b("else ifnot", "second", true, "not-second"),
                b("else ifnot", "third", true, "not-third"), b(":", null, false, "otherwise")));
    }

    @Test
    void positiveChainsStillRunExactlyOneBlock(@TempDir Path tmp) throws Exception {
        check(tmp, "positive", List.of(b("if", "a", false, "x"), b("else if", "b", false, "y"), b(":?", "c", false, "w"), b("else", null, false, "z")));
    }

    @Test
    void mixedChainsRunExactlyOneBlock(@TempDir Path tmp) throws Exception {
        check(tmp, "mixed", List.of(b("ifnot", "a", true, "x"), b("else if", "b", false, "y"), b("else ifnot", "c", true, "w"), b("else", null, false, "z")));
        check(tmp, "lone", List.of(b("ifnot", "a", true, "x")));
    }
}

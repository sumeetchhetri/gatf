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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.ai.heal.HealApply;
import com.gatf.ai.heal.HealRun;
import com.gatf.ai.heal.Healer;
import com.gatf.ai.heal.TraceFailure;
import com.gatf.export.Exporters;

/** Δ244b (E1, E2): `|` between XPaths passes the save check; `or` / `and` between XPath locators. */
class Delta244bXpathTest {

    static final XPathFactory F = XPathFactory.newInstance();
    static final String A = "(//div[@data-vitaltype='Spo2']/.//input)[2]";
    static final String B = "(//div[@data-vitaltype='SPO2']/.//input)[2]";

    private static Command parseLine(String line) {
        CommandState st = new CommandState();
        return Command.parse(new Object[] { line, 7, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
    }

    /** The FindCommand a step parses to (the ?? wait wraps it). */
    static FindCommand find(String line) {
        Command c = parseLine(line);
        List<Command> todo = new ArrayList<Command>(List.of(c));
        while (!todo.isEmpty()) {
            Command x = todo.remove(0);
            if (x instanceof FindCommand) return (FindCommand) x;
            if (x.children != null) todo.addAll(x.children);
            try {
                for (Class<?> k = x.getClass(); k != null; k = k.getSuperclass()) {
                    for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || !Command.class.isAssignableFrom(f.getType())) continue;
                        f.setAccessible(true);
                        Object v = f.get(x);
                        if (v != null) todo.add((Command) v);
                    }
                }
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            }
        }
        throw new AssertionError("no find in " + line);
    }

    static String gen(String line) {
        try {
            java.lang.reflect.Method m = Command.class.getDeclaredMethod("javacode");
            m.setAccessible(true);
            return String.valueOf(m.invoke(parseLine(line)));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------ E2: the save check

    @Test
    void jdkRefusedUnionsOfFilterExpressionsAreValid() {
        // base: the first two were "Invalid xpath expression …: Operands for a union must be node-sets"
        for (String x : new String[] { "(//a)[2] | (//b)[2]", "//b | (//a)[2]", "(//a)[2] | //b", "//a | //b", A + " | " + B, A + "|" + B,
                "//a | (//b)[2] | (//c)[last()]", "(//a | //b)[1]" }) {
            assertThat(XpathCheck.syntaxError(F, x)).as(x).isNull();
        }
        assertThat(XpathCheck.syntaxError(F, "(//a)[2] | (//b[2]")).contains("Invalid xpath expression");
        assertThat(XpathCheck.syntaxError(F, "(//a)[2] | ")).contains("Invalid xpath expression");
        assertThat(XpathCheck.syntaxError(F, "(//a)[2] | (//b)[")).contains("Invalid xpath expression");
    }

    @Test
    void theTestersUnionLocatorParsesInEverySpelling() {
        // base: every quoted / unspaced spelling was a parse error; the unquoted spaced one lost the second operand
        for (String pre : new String[] { "??- ", "??+ ", "??5 " }) {
            for (String act : new String[] { "click", "type \"9\"", "clear" }) {
                for (String loc : new String[] { "xpath@\"" + A + " | " + B + "\"", "xpath@'" + A.replace('\'', '"') + " | " + B.replace('\'', '"') + "'",
                        "xpath@\"" + A + "|" + B + "\"", "xpath@" + A + "|" + B, "xpath@" + A + " | " + B }) {
                    String line = pre + loc + " " + act;
                    FindCommand f = find(line);
                    assertThat(f.classifier().replace('"', '\'')).as(line).isEqualTo((A + (loc.contains(" | ") ? " | " : "|") + B));
                    assertThat(gen(line)).as(line).contains("new String[]{}, \"" + act.split(" ")[0] + "\"");   // the step's action, not a property
                }
            }
        }
    }

    @Test
    void anUnquotedXpathWithSpacesKeepsItsActionAndValue() {
        // the first 244b drop joined the locator back but left the action behind: `??- xpath@//input[@a and @b] type "x"`
        // found the field and typed nothing (the action was read as a property)
        for (String pre : new String[] { "??- ", "??+ ", "??5 ", "?? " }) {
            for (String loc : new String[] { "xpath@//input[@type='password' and @name='pass']", "xpath@(//a)[2] | (//b)[2]",
                    "xpath@(//a)[1] or (//b)[1]", "xpath@//a[text()='Save changes']" }) {
                String line = pre + loc + " type \"p1\"";
                String g = gen(line);
                assertThat(g).as(line).contains("new String[]{}, \"type\", null, evaluate(\"p1\")").doesNotContain("evaluate(\"type\")");
                assertThat(find(line).classifier()).as(line).isEqualTo(loc.substring(6));
            }
        }
        for (String line : new String[] { "click xpath@//a[@x and @y]", "type \"9\" xpath@//a[@x and @y]", "type \"9\" xpath@(//a)[2] | (//b)[2]" }) {
            assertThat(gen(line)).as(line).containsAnyOf("new String[]{}, \"click\"", "new String[]{}, \"type\", null, evaluate(\"9\")");
        }
    }

    @Test
    void anUnquotedOrBeforeASlashSlashPathIsAParseErrorNotAComment() {
        // ` //b click` after an unquoted locator is a comment: the step silently became `xpath@//a` with an `or` property
        for (String line : new String[] { "??- xpath@//a or //b click", "click xpath@//a and //b", "??+ xpath@//a | //b type \"x\"" }) {
            assertThatThrownBy(() -> parseLine(line)).as(line).isInstanceOf(GatfSelCodeParseError.class)
                    .satisfies(e -> assertThat(String.valueOf(((GatfSelCodeParseError) e).getDetails()[3])).contains("Quote an xpath@ locator"));
        }
    }

    // ------------------------------------------------------------------ E1: or / and

    @Test
    void orIsAFallbackAndAndIsAnIntersection() {
        assertThat(XpathLocator.forBrowser("//a or //b")).isEqualTo("//a | (//b)[not(//a)]");
        assertThat(XpathLocator.forBrowser("//a OR //b")).isEqualTo("//a | (//b)[not(//a)]");
        assertThat(XpathLocator.forBrowser("//a and //b")).isEqualTo("(//a)[count(. | (//b)) = count(//b)]");
        assertThat(XpathLocator.forBrowser(A + " or " + B)).isEqualTo(A + " | (" + B + ")[not(" + A + ")]");
        assertThat(XpathLocator.forBrowser("//a or //b or //c")).isEqualTo("//a | (//b)[not(//a)] | (//c)[not(//a | //b)]");
        // groups and union sides are rewritten too (verifier round 1)
        assertThat(XpathLocator.forBrowser("(//a or //b)[2]")).isEqualTo("(//a | (//b)[not(//a)])[2]");
        assertThat(XpathLocator.forBrowser("(//a or //b)")).isEqualTo("(//a | (//b)[not(//a)])");
        assertThat(XpathLocator.forBrowser("(//a or //b) | //c")).isEqualTo("(//a | (//b)[not(//a)]) | //c");
        assertThat(XpathLocator.forBrowser("//x | (//a and //b)")).isEqualTo("//x | ((//a)[count(. | (//b)) = count(//b)])");
        assertThat(XpathLocator.forBrowser("(//a[@x='1' or @y='2'])[2]")).isEqualTo("(//a[@x='1' or @y='2'])[2]");
        // and binds tighter than or; parentheses group
        assertThat(XpathLocator.forBrowser("//a and //b or //c")).isEqualTo("(//a)[count(. | (//b)) = count(//b)] | (//c)[not((//a)[count(. | (//b)) = count(//b)])]");
        assertThat(XpathLocator.forBrowser("(//a or //b) and //c")).isEqualTo("((//a | (//b)[not(//a)]))[count(. | (//c)) = count(//c)]");
        // left alone: predicates, quotes, unions, plain paths, words that merely contain or / and
        for (String x : new String[] { "//a[@x='1' or @y='2']", "//a[text()=' or ']", "//a | //b", "//order", "//band/android", "//a[contains(.,\"x and y\")]" }) {
            assertThat(XpathLocator.forBrowser(x)).as(x).isEqualTo(x);
        }
        // idempotent: a rewritten locator has no top-level or / and
        String once = XpathLocator.forBrowser("//a and //b or //c");
        assertThat(XpathLocator.forBrowser(once)).isEqualTo(once);
        // the rewritten expressions pass the (E2-fixed) save check
        for (String x : new String[] { "//a or //b", A + " or " + B, "//a and //b", "//a and //b or //c", "(//a or //b) and //c", "//a or //b or //c",
                "(//a)[1] or (//b)[1] or (//c)[1] or (//d)[1]", "//a or //b or //c or //d or //e or //f", A + " and " + B + " or " + A.replace("Spo2", "spo2"),
                "(//a or //b)[2]", "(//a or //b) | //c" }) {
            assertThat(XpathCheck.syntaxError(F, XpathLocator.forBrowser(x))).as(x).isNull();
        }
        assertThat(XpathLocator.FALLBACK).as("`A or B` = fallback (the orchestrator's reading)").isTrue();
    }

    @Test
    void aRelativeSideIsAParseErrorWithAClearMessage() {
        for (String x : new String[] { "//a or .//b", "./a and //b", "//a or b", "//a or ", " or //b", "(//a or .//b)[2]", "//a or count(//b)" }) {
            assertThatThrownBy(() -> XpathLocator.rewrite(x)).as(x).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> parseLine("??- xpath@\"//a or .//b\" click")).isInstanceOf(GatfSelCodeParseError.class)
                .satisfies(e -> assertThat(String.valueOf(((GatfSelCodeParseError) e).getDetails()[3])).contains("`.//b` is not an absolute location path"));
    }

    @Test
    void theStepTranspilesToPlainXpathAndKeepsTheWrittenLocatorInMessages() {
        String g = gen("??- xpath@\"" + A + " or " + B + "\" click");
        assertThat(g).contains("evaluate(\"" + (A + " | (" + B + ")[not(" + A + ")]").replace("\"", "\\\"") + "\")");
        assertThat(g).contains("Element not found by selector xpath@'" + A + " or " + B + "'");
        assertThat(gen("??- xpath@(//a)[2] or (//b)[2] click")).contains("evaluate(\"(//a)[2] | ((//b)[2])[not((//a)[2])]\")");
        assertThat(gen("??- xpath@\"//a and //b\" type \"9\"")).contains("evaluate(\"(//a)[count(. | (//b)) = count(//b)]\")");
        // no warning-only fallback: the rewritten expression is valid, so it is not queued for a browser re-check
        assertThat(find("??- xpath@\"" + A + " or " + B + "\" click").classifierPinvXp).isFalse();
        assertThat(find("??- xpath@\"" + A + " | " + B + "\" click").classifierPinvXp).isFalse();
    }

    @Test
    void templatedLocatorsAreRewrittenAtRunTimeAfterSubstitution() {
        // codegen keeps the template; the runtime helper rewrites what evaluate() produced
        assertThat(gen("??- xpath@\"${a} or ${b}\" click")).contains("evaluate(\"${a} or ${b}\")");
        assertThat(SeleniumTest.browserXpath("//a[@id='x'] or //b")).isEqualTo("//a[@id='x'] | (//b)[not(//a[@id='x'])]");
        assertThat(SeleniumTest.browserXpath("//a")).isEqualTo("//a");
        assertThatThrownBy(() -> SeleniumTest.browserXpath("//a or ./b")).isInstanceOf(XpathLocator.InvalidXpath.class)
                .hasMessageContaining("not an absolute location path");
    }

    @Test
    void longRewrittenChainsPassTheSaveCheckInTheParser() {
        // verifier round 1: the JDK's 10-group guard (JAXP0801001) refused these when the script was saved
        for (String l : new String[] { "??- xpath@\"(//a)[1] or (//b)[1] or (//c)[1] or (//d)[1]\" click",
                "??- xpath@\"" + A + " and " + B + " or " + A.replace("Spo2", "spo2") + "\" click", "??- xpath@\"//a or //b or //c or //d or //e\" click" }) {
            assertThat(find(l).bclassifier()).as(l).contains(" | (");
        }
    }

    @Test
    void anInvalidXpathResultIsOneLineOnTheConsoleAndInTheReport() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.PrintStream o = System.out;
        System.setOut(new java.io.PrintStream(out, true, "UTF-8"));
        SeleniumTest.SeleniumTestResult r;
        Delta244bErrorTypeTest.Toy toy = new Delta244bErrorTypeTest.Toy().prime();
        try {
            r = new SeleniumTest.SeleniumTestResult(null, toy, new XpathLocator.InvalidXpath("count(//a)", XpathLocator.NOT_A_NODE_SET,
                    new org.openqa.selenium.InvalidSelectorException("The result is not a node set")), null, null, null);
        } finally {
            System.setOut(o);
        }
        String console = out.toString("UTF-8");
        // the toy never ran a line (line 0), so the one line has no "at line N"; a real step says it (see at(7) below)
        assertThat(console.trim()).isEqualTo("Invalid XPath: count(//a): the expression is not a node set");
        assertThat(console).doesNotContain("InvalidSelectorException").doesNotContain("\tat ");
        assertThat(r.getLogs().get("gatf").getAll()).hasSize(1);
        assertThat(r.getLogs().get("gatf").getAll().get(0).getMessage()).isEqualTo(console.trim());
        assertThat(new XpathLocator.InvalidXpath("count(//a)", XpathLocator.NOT_A_NODE_SET, null).at(7))
                .isEqualTo("Invalid XPath at line 7: count(//a): the expression is not a node set");
    }

    @Test
    void notANodeSetIsOneLineWithTheLine() {
        XpathLocator.InvalidXpath ix = new XpathLocator.InvalidXpath("count(//a)", XpathLocator.NOT_A_NODE_SET, new RuntimeException("stack"));
        assertThat(ix.at(12)).isEqualTo("Invalid XPath at line 12: count(//a): the expression is not a node set");
        assertThat(ix.at(0)).isEqualTo("Invalid XPath: count(//a): the expression is not a node set");
        assertThat(XpathLocator.isNotNodeSet("invalid selector: ... TypeError: Failed to execute 'evaluate' on 'Document': The result is not a node set, and therefore cannot be converted to the desired type.")).isTrue();
        assertThat(XpathLocator.isNotNodeSet("TypeError: Document.evaluate: Result type mismatch")).isTrue();
        assertThat(XpathLocator.isNotNodeSet("invalid selector: SyntaxError: The string '//a[' is not a valid XPath expression.")).isFalse();
        assertThat(XpathLocator.isNotNodeSet(null)).isFalse();
        assertThat(XpathLocator.isNotNodeSet("SyntaxError: Failed to execute 'evaluate' on 'Document': Type conversion failed while evaluating the expression.")).isTrue();
    }

    // ------------------------------------------------------------------ server-side paths: export, heal

    @Test
    void exportsGetThePlainXpath() {
        String sj = Exporters.export("selenium-java", "t", "open chrome\nclick xpath@\"//a or //b\"\n", null).content;
        assertThat(sj).contains("By.xpath(\"//a | (//b)[not(//a)]\")");
        String pw = Exporters.export("playwright", "t", "open chrome\nclick xpath@\"//a and //b\"\n", null).content;
        assertThat(pw).contains("xpath=(//a)[count(. | (//b)) = count(//b)]");
    }

    @Test
    void healReadsOrLocatorsWithoutTheJdkEngine() {
        String html = "<html><body><button id=saveConfiguration>Save</button></body></html>";
        Map<String, Object> r = new Healer(new ObjectMapper()).heal("??- xpath@\"//button[@id='saveConfig'] or //button[@id='save']\" click", null, 0, null,
                TraceFailure.of("Element not found", html, null), null, null);
        assertThat(r.get("status")).as(String.valueOf(r)).isEqualTo("proposed");
        assertThat(String.valueOf(((List<?>) r.get("proposals")).get(0))).contains("??- ").containsAnyOf("id@saveConfiguration", "role@button[name=Save]");
    }

    @Test
    void noServerSideHealTraceOrExportCodeEvaluatesXpathWithTheJdk() throws Exception {
        // the snapshot resolver answers id / name / class / tag / CSS / semantic locators only (xpath → "unknown"); the
        // exporters emit the browser's XPath; the trace recorders run in the browser. None may use javax.xml.xpath.
        Path main = Paths.get("src/main/java/com/gatf");
        List<String> hits = new ArrayList<String>();
        for (String dir : new String[] { "ai/heal", "export", "selenium/trace", "record" }) {
            try (Stream<Path> s = Files.walk(main.resolve(dir))) {
                for (Path p : (Iterable<Path>) s.filter(x -> x.toString().endsWith(".java"))::iterator) {
                    if (new String(Files.readAllBytes(p), StandardCharsets.UTF_8).contains("javax.xml.xpath")) hits.add(p.toString());
                }
            }
        }
        assertThat(hits).isEmpty();
    }

    @Test
    void anAppliedHealReParses(@TempDir Path dir) throws Exception {
        String src = "open chrome\r\n\t\t??+ xpath@\"//*[@id='addServiceFilter']\" type \"!Service9!\"\r\nclick id@done\r\n";
        Path sel = dir.resolve("svc.sel");
        Files.write(sel, src.getBytes(StandardCharsets.UTF_8));
        HealRun.Script script = HealRun.readScript(sel, "svc.sel");
        String html = "<html><body><input id=addServiceFilterBox placeholder='Filter services'><button id=done>Done</button></body></html>";
        Map<String, Object> r = new java.util.LinkedHashMap<String, Object>(new Healer(new ObjectMapper()).heal(script.lines.get(1), script.lines, 2, "svc.sel",
                TraceFailure.of("Element not found", html, null), null, null));
        r.put("line", 2);
        HealApply.Ticket t = HealApply.Ticket.of(script, r);
        assertThat(t).as(String.valueOf(r)).isNotNull();
        Map<String, Object> a = HealApply.apply(t, 1, cand -> {
            for (String l : Files.readAllLines(cand)) if (!l.isBlank()) parseLine(l);   // throws on a line that no longer parses
            return "{\"status\":\"SUCCESS\"}";
        }, new ObjectMapper());
        assertThat(a.get("status")).as(String.valueOf(a)).isEqualTo("applied");
        String after = new String(Files.readAllBytes(sel), StandardCharsets.UTF_8);
        String healed = after.split("\r\n")[1];
        assertThat(after).startsWith("open chrome\r\n").endsWith("\r\nclick id@done\r\n");
        assertThat(healed).startsWith("\t\t??+ ").endsWith(" type \"!Service9!\"").doesNotContain("addServiceFilter'");
        assertThat(find(healed.trim()).classifier()).isIn("addServiceFilterBox", "textbox[name='Filter services']");
    }
}

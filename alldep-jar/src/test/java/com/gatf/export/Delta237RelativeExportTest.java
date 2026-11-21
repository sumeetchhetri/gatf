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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.export.SelScript.Kind;
import com.gatf.export.SelScript.Locator;
import com.gatf.export.SelScript.Step;

/**
 * Δ237: relative locators ({@code relative tag@<t> above|below|leftof|rightof|near <anchor>}) in the exporters. The
 * parser joins the four words wherever seleasy does (every verb, ??, if); Selenium Java maps them to RelativeLocator
 * from the anchor's first match, as seleasy runs them; Playwright keeps a TODO that names the reason.
 */
class Delta237RelativeExportTest {

    @TempDir
    Path tmp;

    static Step one(String line) {
        return SelParserTest.one(line);
    }

    static ExportResult export(String backend, String body, ExportOptions o) {
        return Exporters.export(backend, "t", "open chrome\ngoto http://127.0.0.1/\n" + body + "\n", o);
    }

    static String java(String body) {
        return export(SeleniumJavaExporter.ID, body, new ExportOptions()).content;
    }

    @Test
    void theParserJoinsARelativeLocatorForEveryVerbAndCheck() {
        String[][] cases = {
            { "click relative tag@input rightof label@Email", "ACTION", "click", "input", "rightof", "label@Email" },
            { "dblclick relative tag@td near testid@total", "ACTION", "dblclick", "td", "near", "testid@total" },
            { "hover relative tag@button above css@.footer", "ACTION", "hover", "button", "above", "css@.footer" },
            { "clear relative tag@input leftof role@button[name='Go']", "ACTION", "clear", "input", "leftof", "role@button[name='Go']" },
            { "submit relative tag@form below id@cart", "ACTION", "submit", "form", "below", "id@cart" },
            { "type 'abc' relative tag@input below label@'Email address'", "ACTION", "type", "input", "below", "label@'Email address'" },
            { "select text@IN relative tag@select rightof label@Country", "ACTION", "select", "select", "rightof", "label@Country" },
            { "upload 'a.txt' relative tag@input below name@up", "ACTION", "upload", "input", "below", "name@up" },
            { "??10 relative tag@input rightof label@Email click", "ACTION", "click", "input", "rightof", "label@Email" },
            { "?? relative tag@span near testid@total", "WAIT", "present", "span", "near", "testid@total" },
            { "??+ relative tag@div below id@spinner", "WAIT", "gone", "div", "below", "id@spinner" },
            { "?? relative tag@span near testid@total text ='42'", "ASSERT", null, "span", "near", "testid@total" },
            { "if relative tag@a above xpath@//h2", "IF", null, "a", "above", "xpath@//h2" },
            { "RELATIVE TAGNAME@em ABOVE id@x", "WAIT", null, "em", "above", "id@x" },   // `?? ` added below
        };
        for (String[] c : cases) {
            String line = c[0].startsWith("RELATIVE") ? "?? " + c[0] : c[0];
            Step s = line.startsWith("if ") ? SelParserTest.parse(line + "\n{\n    click id@x\n}\n").get(0) : one(line);
            assertNull(s.reason, line + ": " + s.reason);
            assertEquals(Kind.valueOf(c[1]), s.kind, line);
            if (c[2] != null) assertEquals(c[2], s.verb, line);
            Locator l = s.target;
            assertTrue(l.isRelative(), line);
            assertEquals("relative", l.by, line);
            assertEquals(c[3], l.value, line);
            assertEquals(c[4], l.relation, line);
            assertEquals(c[5], l.anchor.raw, line);
            assertNull(l.unsupported, line);
        }
        Step a = one("?? relative tag@span near testid@total text ='42'");
        assertEquals("text", a.assertion.property);
        assertEquals("42", a.assertion.value);
        Step t = one("type 'abc' relative tag@input below label@'Email address'");
        assertEquals("abc", t.text);
        assertEquals("Email address", t.target.anchor.value);
        assertNotNull(t.target.anchor.semantic, "label@ anchor is semantic");
        assertEquals("relative tag@input below label@'Email address'", t.target.raw);
        // test documents (SelDocs) describe it in plain words, not as the current element
        assertEquals("the input right of \"Email\" (label)", com.gatf.docs.StepText.locator(one("click relative tag@input rightof label@Email").target));
        assertEquals("the span near #total", com.gatf.docs.StepText.locator(one("?? relative tag@span near id@total").target));
    }

    @Test
    void invalidOrUnmappableRelativeLocatorsStayTodo() {
        String[][] cases = {
            { "click relative id@x above id@y", "relative target must be tag@" },
            { "click relative tag@a beside id@y", "relative direction 'beside'" },
            { "click relative tag@a above active", "relative anchor must be <by>@<value>" },
            { "click relative tag@a above jq@'.x'", "relative anchor jq@'.x': jQuery selector" },
            { "click relative tag@a above image@cart.png", "relative anchor image@cart.png" },
            { "click relative tag@a above", "relative find expression (eval / scope / relative)" },   // three words: seleasy rejects it too
            { "#tv n relative tag@span near id@x text", "#tv needs a name, a locator" },               // seleasy's #tv reads one word
            { "hoverclick relative tag@a above id@x id@y", "hoverclick needs two locators" },
        };
        for (String[] c : cases) {
            Step s = one(c[0]);
            assertEquals(Kind.UNSUPPORTED, s.kind, c[0]);
            assertTrue(s.reason.contains(c[1]), c[0] + ": " + s.reason);
            for (String backend : Exporters.ids()) {
                ExportResult r = export(backend, c[0], new ExportOptions());
                assertTrue(r.content.contains("TODO(gatf-export): " + c[0]), backend + ": " + c[0] + "\n" + r.content);
            }
        }
    }

    @Test
    void seleniumJavaMapsEveryDirectionToRelativeLocator() {
        String[][] dirs = { { "above", "above" }, { "below", "below" }, { "leftof", "toLeftOf" }, { "rightof", "toRightOf" }, { "near", "near" } };
        for (String[] d : dirs) {
            String j = java("click relative tag@button " + d[0] + " id@anchor");
            assertTrue(j.contains("relative(\"relative tag@button " + d[0] + " id@anchor\", by(\"id@anchor\", By.id(\"anchor\")), "
                    + "anchorElement -> RelativeLocator.with(By.tagName(\"button\"))." + d[1] + "(anchorElement))"), d[0] + "\n" + j);
            assertTrue(j.contains("import org.openqa.selenium.support.locators.RelativeLocator;"), j);
            assertTrue(j.contains("private Loc relative(String what, Loc anchor, Function<WebElement, By> from)"), j);
            assertFalse(j.contains("TODO(gatf-export): click"), j);
        }
        // a semantic anchor is the exporter's semantic() locator; templates resolve as everywhere else
        String s = java("type '$v{who}' relative tag@${field} rightof label@'${label}'");
        assertTrue(s.contains("relative(\"relative tag@${field} rightof label@'${label}'\", semantic(\"label@'${label}'\", spec("), s);
        assertTrue(s.contains("RelativeLocator.with(By.tagName(env(\"GATF_FIELD\"))).toRightOf(anchorElement)"), s);
        // the reasons never point at Playwright
        for (ExportResult.Item i : export(SeleniumJavaExporter.ID, "click relative tag@a near text@=Pay", new ExportOptions()).items) {
            assertFalse(i.reason.contains("Playwright"), i.reason);
        }
    }

    @Test
    void playwrightKeepsATodoNamingTheReason() {
        for (String line : new String[] { "click relative tag@input rightof label@Email", "?? relative tag@span near id@total text ='4'",
                "??+ relative tag@div below id@spinner", "type 'x' relative tag@input below id@a" }) {
            ExportResult r = export("playwright", line, new ExportOptions());
            assertTrue(r.content.contains("// TODO(gatf-export): " + line + "\n"), r.content);
            List<ExportResult.Item> u = r.items(ExportResult.Level.UNSUPPORTED);
            assertEquals(1, u.size(), r.report());
            assertTrue(u.get(0).reason.contains("relative locator: no Playwright equivalent"), u.get(0).reason);
        }
    }

    /**
     * The exported helper, compiled and run against a fake driver: the anchor's first match is the reference element,
     * a missing anchor means no match (so ?? keeps waiting and ??+ passes at once), and a strict semantic anchor that
     * matches two elements fails.
     */
    @Test
    void theExportedHelperBehavesAsSeleasy() throws Exception {
        ExportResult r = Exporters.export(SeleniumJavaExporter.ID, "rel-run",
                "open chrome\n??5 relative tag@button below id@anchor\n??+ relative tag@button below id@missing\n", new ExportOptions());
        Path src = Files.createDirectories(tmp.resolve("src")), out = Files.createDirectories(tmp.resolve("classes"));
        Path f = src.resolve(r.fileName);
        Files.write(f, r.content.getBytes(StandardCharsets.UTF_8));
        ExportSeleniumCompileTest.compile(Collections.singletonList(f), out);

        AtomicInteger anchorLookups = new AtomicInteger();
        List<String> relativeQueries = new ArrayList<String>();
        Object anchor = element("ANCHOR"), button = element("BUTTON");
        Object driver = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { org.openqa.selenium.WebDriver.class },
                (p, m, a) -> {
                    if (m.getName().equals("findElements")) {
                        Object by = a[0];
                        if (by instanceof org.openqa.selenium.support.locators.RelativeLocator.RelativeBy) {
                            relativeQueries.add(String.valueOf(((org.openqa.selenium.support.locators.RelativeLocator.RelativeBy) by).getRemoteParameters()));
                            return Arrays.asList(button);
                        }
                        if (String.valueOf(by).equals("By.id: anchor")) return anchorLookups.incrementAndGet() < 3 ? new ArrayList<Object>() : Arrays.asList(anchor);
                        return new ArrayList<Object>();   // id@missing: never there
                    }
                    if (m.getName().equals("toString")) return "fake-driver";
                    return null;
                });
        try (URLClassLoader cl = new URLClassLoader(new URL[] { out.toUri().toURL() }, getClass().getClassLoader())) {
            Class<?> c = cl.loadClass(r.fileName.replaceAll("\\.java$", ""));
            java.lang.reflect.Constructor<?> k = c.getDeclaredConstructor();
            k.setAccessible(true);
            Object t = k.newInstance();
            Field d = c.getDeclaredField("driver");
            d.setAccessible(true);
            d.set(t, driver);
            Method test = c.getDeclaredMethod("test");
            test.setAccessible(true);
            test.invoke(t);
        }
        assertEquals(3, anchorLookups.get(), "?? polled until the anchor appeared");
        assertEquals(1, relativeQueries.size(), "RelativeLocator ran once, with the anchor found; never for the missing one: " + relativeQueries);
        assertTrue(relativeQueries.get(0).contains("root={tag name=button}") && relativeQueries.get(0).contains("kind=below")
                && relativeQueries.get(0).contains("args=[ANCHOR]"), relativeQueries.get(0));
    }

    @Test
    void aStrictSemanticAnchorMustMatchOneElement() throws Exception {
        ExportResult r = Exporters.export(SeleniumJavaExporter.ID, "rel-strict",
                "open chrome\n??+ relative tag@button below label@Email\n", new ExportOptions().strictLocators(true));
        assertTrue(r.content.contains("STRICT_LOCATORS = true"), r.content);
        Path src = Files.createDirectories(tmp.resolve("s-src")), out = Files.createDirectories(tmp.resolve("s-classes"));
        Path f = src.resolve(r.fileName);
        Files.write(f, r.content.getBytes(StandardCharsets.UTF_8));
        ExportSeleniumCompileTest.compile(Collections.singletonList(f), out);
        Object e1 = element("E1"), e2 = element("E2");
        Object driver = Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { org.openqa.selenium.WebDriver.class, org.openqa.selenium.JavascriptExecutor.class }, (p, m, a) -> {
                    if (m.getName().equals("executeScript")) return Collections.singletonMap("els", Arrays.asList(e1, e2));
                    if (m.getName().equals("findElements")) throw new AssertionError("RelativeLocator must not run for an ambiguous strict anchor");
                    return m.getName().equals("toString") ? "fake-driver" : null;
                });
        Throwable thrown = null;
        try (URLClassLoader cl = new URLClassLoader(new URL[] { out.toUri().toURL() }, getClass().getClassLoader())) {
            Class<?> c = cl.loadClass(r.fileName.replaceAll("\\.java$", ""));
            java.lang.reflect.Constructor<?> k = c.getDeclaredConstructor();
            k.setAccessible(true);
            Object t = k.newInstance();
            Field d = c.getDeclaredField("driver");
            d.setAccessible(true);
            d.set(t, driver);
            Method test = c.getDeclaredMethod("test");
            test.setAccessible(true);
            test.invoke(t);
        } catch (InvocationTargetException e) {
            thrown = e.getCause();
        }
        assertNotNull(thrown, "an ambiguous strict anchor fails");
        assertTrue(thrown instanceof AssertionError && thrown.getMessage().contains("Strict locator label@Email matched 2 elements"), String.valueOf(thrown));
    }

    private static Object element(String name) {
        return Proxy.newProxyInstance(Delta237RelativeExportTest.class.getClassLoader(), new Class<?>[] { org.openqa.selenium.WebElement.class },
                (p, m, a) -> m.getName().equals("toString") ? name : m.getName().equals("hashCode") ? name.hashCode()
                        : m.getName().equals("equals") ? p == a[0] : null);
    }
}

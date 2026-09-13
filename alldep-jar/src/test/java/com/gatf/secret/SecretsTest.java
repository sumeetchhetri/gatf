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
package com.gatf.secret;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.velocity.VelocityContext;
import org.apache.velocity.exception.ParseErrorException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.WorkflowContextHandler;

/** Δ174: ref parsing, env/file resolution and Velocity shielding (R1). */
class SecretsTest {

    static final Map<String, String> ENV = new HashMap<>();

    @TempDir
    Path dir;

    @BeforeEach
    void setUp() {
        Redactor.clear();
        ENV.clear();
        ENV.put("DB_PASS", "env-db-password-0123456789");
        ENV.put("TEMPLATEY", "$foo #set($x = 1) ${bar} $!{baz}");
        Secrets.reset(ENV::get, dir);
    }

    @AfterEach
    void tearDown() {
        Redactor.clear();
        Secrets.reset(null, null);
    }

    static SecretAwareVelocityEngine engine() {
        SecretAwareVelocityEngine e = new SecretAwareVelocityEngine();
        e.init();
        return e;
    }

    static String velocity(SecretAwareVelocityEngine e, Map<String, Object> vars, String tmpl) {
        StringWriter w = new StringWriter();
        e.evaluate(new VelocityContext(new HashMap<>(vars)), w, "T", tmpl);
        return w.toString();
    }

    @Test
    void parsesEveryForm() {
        assertEquals(SecretRef.Source.ENV, SecretRef.parse("DB_PASS").source);
        assertEquals("DB_PASS", SecretRef.parse("env:DB_PASS").locator);
        SecretRef f = SecretRef.parse("file:secrets/db.txt");
        assertEquals(SecretRef.Source.FILE, f.source);
        assertEquals("secrets/db.txt", f.locator);
        SecretRef v = SecretRef.parse("vault:kv/apps/shop#password");
        assertEquals("kv", v.mount());
        assertEquals("apps/shop", v.path());
        assertEquals("password", v.key);
        assertEquals(List.of("A", "vault:kv/x#y"), SecretRef.bodies("${secret:A} and ${secret:vault:kv/x#y} and ${secret:A}"));
    }

    @Test
    void malformedRefsFailClearly() {
        for (String bad : new String[] { "", "vault:kv#k", "vault:kv/x", "vault:kv/x#", "vault:kv/../x#k", "file:", "1BAD", "has space" }) {
            assertThrows(SecretException.class, () -> SecretRef.parse(bad), bad);
        }
    }

    @Test
    void resolvesEnvAndFileAndRegisters() throws Exception {
        Files.write(dir.resolve("db.txt"), "file-secret-value-0123456789\n".getBytes(StandardCharsets.UTF_8));
        assertEquals("env-db-password-0123456789", Secrets.resolve("DB_PASS"));
        assertEquals("env-db-password-0123456789", Secrets.resolve("env:DB_PASS"));
        assertEquals("file-secret-value-0123456789", Secrets.resolve("file:db.txt"));
        assertEquals("u=*** p=***", Redactor.mask("u=env-db-password-0123456789 p=file-secret-value-0123456789"));
        SecretException e = assertThrows(SecretException.class, () -> Secrets.resolve("NOPE"));
        assertTrue(e.getMessage().contains("NOPE is not set"), e.getMessage());
        e = assertThrows(SecretException.class, () -> Secrets.resolve("file:missing.txt"));
        assertTrue(e.getMessage().contains("cannot read file"), e.getMessage());
    }

    @Test
    void expandLeavesTextWithoutRefsAlone() {
        String s = "plain $foo";
        assertSame(s, Secrets.expand(s));
        assertNull(Secrets.expand(null));
        assertEquals("pw=env-db-password-0123456789;", Secrets.expand("pw=${secret:DB_PASS};"));
    }

    @Test
    void velocityResolvesAfterTemplatingAndNeverTemplatesTheValue() {
        SecretAwareVelocityEngine e = engine();
        assertEquals("u=F p=env-db-password-0123456789", velocity(e, Map.of("foo", "F"), "u=$foo p=${secret:DB_PASS}"));
        // a value full of Velocity syntax is inserted verbatim
        assertEquals("[" + ENV.get("TEMPLATEY") + "]", velocity(e, Map.of("foo", "F", "bar", "B"), "[${secret:TEMPLATEY}]"));
        // verifier B2: a variable whose value is a ref (a captured response, page text) never resolves: it stays text
        assertEquals("h=${secret:DB_PASS}", velocity(e, Map.of("pw", "${secret:DB_PASS}"), "h=$pw"));
        // an escaped token is not ours: it reaches Velocity untouched, exactly as on a plain engine (which rejects it)
        org.apache.velocity.app.VelocityEngine plain = new org.apache.velocity.app.VelocityEngine();
        plain.init();
        assertThrows(ParseErrorException.class, () -> plain.evaluate(new VelocityContext(), new StringWriter(), "T", "\\${secret:DB_PASS}"));
        assertThrows(ParseErrorException.class, () -> velocity(e, Map.of(), "\\${secret:DB_PASS}"));
        // no $: the plain path
        assertEquals("plain", velocity(e, Map.of(), "plain"));
    }

    @Test
    void velocityErrorsBehaveAsBefore() {
        SecretAwareVelocityEngine e = engine();
        assertThrows(ParseErrorException.class, () -> velocity(e, Map.of(), "${secret:DB_PASS} #if("));
        assertFalse(Redactor.active(), "nothing resolved on a parse error");
    }

    @Test
    void outerResolvesOnceAcrossPasses() throws Exception {
        WorkflowContextHandler wch = new WorkflowContextHandler();
        wch.init();
        // like SeleniumTest.evaluate with two providers: each pass templatizes the previous pass's output
        Map<String, Object> p1 = new HashMap<>(Map.of("user", "alice"));
        Map<String, Object> p2 = new HashMap<>(Map.of("other", "x"));
        String out = Secrets.outer("u=${user} p=${secret:TEMPLATEY}", t -> {
            try {
                assertTrue(Secrets.inOuter());
                return wch.templatize(p2, wch.templatize(p1, t));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        assertEquals("u=alice p=" + ENV.get("TEMPLATEY"), out);
        assertFalse(Secrets.inOuter());
        // a captured value holding a ref, re-templated by a second pass, stays literal (verifier B2) and does not throw
        Map<String, Object> data = new HashMap<>(Map.of("pw", "${secret:file:/etc/hostname}"));
        String out2 = Secrets.outer("p=$pw", t -> {
            try {
                return wch.templatize(p2, wch.templatize(data, t));
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        assertEquals("p=${secret:file:/etc/hostname}", out2);
    }

    @Test
    void workflowHandlerUsesTheSecretEngine() throws Exception {
        WorkflowContextHandler wch = new WorkflowContextHandler();
        wch.init();
        assertTrue(wch.getEngine() instanceof SecretAwareVelocityEngine);
        assertEquals("Bearer env-db-password-0123456789", wch.templatize(new HashMap<>(), "Bearer ${secret:DB_PASS}"));
    }

    @Test
    void shieldIsNullWithoutRefs() {
        assertNull(Secrets.shield("no refs $here"));
        Secrets.Shield s = Secrets.shield("a ${secret:DB_PASS} b");
        assertFalse(s.text().contains("$"));
        assertEquals("a ${secret:DB_PASS} b", s.restoreTokens(s.text()));
        assertEquals("a env-db-password-0123456789 b", s.restore(s.text()));
    }

    @Test
    void preflightCollectsRefsFromSuiteFiles() throws Exception {
        Files.createDirectories(dir.resolve("tests"));
        Files.createDirectories(dir.resolve("out"));
        Files.write(dir.resolve("tests/login.sel"), "type ${secret:DB_PASS} id@pw\n".getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("out/old.json"), "${secret:NOT_SCANNED}".getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("tests/img.png"), "${secret:NOT_SCANNED_EITHER}".getBytes(StandardCharsets.UTF_8));
        List<String> texts = Secrets.suiteTexts(dir.toFile(), dir.resolve("out").toFile(), 100);
        assertEquals(1, texts.size());
        assertEquals(1, Secrets.preflight(texts));
        assertTrue(Redactor.active());
    }

    /** Authored rows resolve where they are loaded, so direct consumers (auth provider, exec steps) see the value. */
    @Test
    void authoredRowsResolveOnLoad() throws Exception {
        List<Map<String, String>> rows = new java.util.ArrayList<>();
        rows.add(new HashMap<>(Map.of("user", "alice", "pw", "${secret:DB_PASS}")));
        rows.add(new HashMap<>(Map.of("user", "bob")));
        Secrets.expandRows(rows);
        assertEquals("env-db-password-0123456789", rows.get(0).get("pw"));
        assertEquals("bob", rows.get(1).get("user"));
        assertNull(Secrets.expandRows(null));
    }

    /** Round-2 blocker: a row secret full of Velocity syntax survives SeleniumTest-style multi-pass templating intact. */
    @Test
    void rowSecretIsNeverReTemplated() throws Exception {
        ENV.put("HASHY", "Abc##def-0123456789 #if(true)x#end $y");
        List<Map<String, String>> rows = new java.util.ArrayList<>();
        rows.add(new HashMap<>(Map.of("pw", "${secret:HASHY}")));
        Secrets.expandRows(rows);
        assertEquals(ENV.get("HASHY"), rows.get(0).get("pw"));
        WorkflowContextHandler wch = new WorkflowContextHandler();
        wch.init();
        Map<String, Object> p1 = new HashMap<>(rows.get(0));
        Map<String, Object> p2 = new HashMap<>(Map.of("y", "Y"));
        String typed = Secrets.outer("${pw}", t -> {
            try { return wch.templatize(p2, wch.templatize(p1, t)); } catch (Exception e) { throw new RuntimeException(e); }
        });
        assertEquals(ENV.get("HASHY"), typed);
        // outside an outer evaluation too: a template built from a resolved value keeps it verbatim
        assertEquals("[" + ENV.get("HASHY") + "]", wch.templatize(p2, "[" + ENV.get("HASHY") + "]"));
        // a template without secrets is evaluated exactly as before
        assertEquals("Y", wch.templatize(p2, "$y"));
        assertEquals("", wch.templatize(p2, "## comment"));
    }

    /** Verifier M5: an export maps a secret ref to an environment lookup, never to a value or literal text. */
    @Test
    void exportsMapRefsToEnvironmentNames() {
        com.gatf.export.Template t = com.gatf.export.Template.parse("pw=${secret:vault:kv/apps/shop#password}");
        assertFalse(t.isLiteral());
        assertEquals("GATF_SECRET_VAULT_KV_APPS_SHOP_PASSWORD", com.gatf.export.Template.envName("secret:vault:kv/apps/shop#password"));
        assertTrue(com.gatf.export.Template.parse("${name}").parts().size() == 1);
    }

    /** Verifier M6: the preflight walk is bounded and skips heavy dirs. */
    @Test
    void preflightWalkSkipsHeavyDirs() throws Exception {
        Files.createDirectories(dir.resolve("node_modules/x"));
        Files.write(dir.resolve("node_modules/x/a.json"), "${secret:NOT_SCANNED}".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(dir.resolve("a/b"));
        Files.write(dir.resolve("a/b/t.sel"), "type ${secret:DB_PASS} id@x".getBytes(StandardCharsets.UTF_8));
        assertEquals(1, Secrets.suiteTexts(dir.toFile(), null, 100).size());
        assertEquals(0, Secrets.suiteTexts(dir.toFile(), null, 1).size(), "the visit budget stops the walk");
    }
}

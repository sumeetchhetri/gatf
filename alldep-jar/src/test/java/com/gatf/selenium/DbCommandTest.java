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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.export.ExportCatalog;
import com.gatf.export.SelParser;

/** Δ185: the seleasy {@code db} steps: parsing, the generated Java (and that it compiles), export decisions. */
class DbCommandTest {

    @TempDir
    Path tmp;

    private String gen(String sel) throws Exception {
        Files.createDirectories(tmp.resolve("tests"));
        Path cfg = Paths.get("src/test/resources/codegen-corpus/gatf-config.xml");
        if (!Files.exists(cfg)) cfg = Paths.get("alldep-jar/src/test/resources/codegen-corpus/gatf-config.xml");
        Files.copy(cfg, tmp.resolve("gatf-config.xml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.write(tmp.resolve("tests/t.sel"), sel.getBytes(StandardCharsets.UTF_8));
        GatfExecutorConfig config = Command.getConfig(tmp.resolve("gatf-config.xml").toString(), tmp.toString());
        config.setTestCasesBasePath(tmp.toString());
        config.setOutFilesBasePath(tmp.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        File f = ctx.getResourceFile("t.sel");
        return Command.read(f, new ArrayList<String>(), ctx).javacode();
    }

    private static String parseError(Throwable e) {
        StringBuilder b = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            b.append(t.getMessage()).append(" | ");
            if (t instanceof Command.GatfSelCodeParseError && ((Command.GatfSelCodeParseError) t).getAllErrors() != null) {
                for (Throwable x : ((Command.GatfSelCodeParseError) t).getAllErrors()) b.append(parseError(x));
            }
        }
        return b.toString();
    }

    /** dsn|collection|query of the nth db call. */
    static String call(String java, int nth) {
        Matcher m = Pattern.compile("DbStep\\.(?:query|check)\\(get___cxt___\\(\\), \"([^\"]*)\", \"([^\"]*)\", \"([^\"]*)\", __db_binds__\\(\\)").matcher(java);
        for (int i = 0; i <= nth; i++) assertTrue(m.find(), java);
        return m.group(1) + "|" + m.group(2) + "|" + new String(Base64.getDecoder().decode(m.group(3)), StandardCharsets.UTF_8);
    }

    @Test
    void theCorpusScriptTranspilesAndCompiles() throws Exception {
        Path corpus = Paths.get("src/test/resources/codegen-corpus/tests/29-db.sel");
        if (!Files.exists(corpus)) corpus = Paths.get("alldep-jar/src/test/resources/codegen-corpus/tests/29-db.sel");
        String java = gen(new String(Files.readAllBytes(corpus), StandardCharsets.UTF_8));
        assertEquals("shopdb||select id, status from orders where email = :email order by id desc", call(java, 0));
        assertEquals("shopdb||select count(*) as n from orders where status = 'it''s'", call(java, 5));
        assertEquals("events|audit|{\"orderId\": \":orderId\", \"type\": \"PLACED\"}", call(java, 6));
        assertEquals("events|audit|[{\"$match\": {\"orderId\": \":orderId\"}}, {\"$sort\": {\"at\": -1}}]", call(java, 7));
        assertTrue(Pattern.compile("___add_var__\\(\"orders\", ___vd___\\d+\\.rows\\);").matcher(java).find(), java);
        assertTrue(java.contains("\"== 1\", new String[] {\"status == 'PAID'\", \"total >= 10\"}, 0L, 0L).summary());"), java);
        assertTrue(java.contains("\">= 1\", new String[] {}, 10000L, 500L).summary());"), java);
        assertTrue(java.contains("\"\", new String[] {\"shipped_at == null\", \"note == 'null'\"}, 0L, 0L)"), java);
        assertTrue(java.contains("new String[] {\"email ~ '.*@example\\\\\\\\.com'\", \"email != '${blocked}'\"}"), java);
        assertTrue(java.contains("\"1\", new String[] {}, 2000L, 0L)"), java);
        assertTrue(java.contains("\"== 1\", new String[] {\"$.actor.name ~ 'adm.*'\"}, 0L, 0L)"), java);
        assertNull(DocsDriftTest.compile(java, tmp.resolve("javac")));
    }

    @Test
    void badStepsFailAtCompileTime() {
        String[][] cases = {
            { "db query shopdb", "needs a sub-command, a data source and a query" },
            { "db select shopdb \"select 1\"", "unknown sub-command 'select'" },
            { "db query shopdb \"select 1\"", "expected 'into {var}'" },
            { "db query shopdb \"select 1\" into 1x", "into needs a variable name" },
            { "db query shopdb \"select 1\" into a b", "expected 'into {var}'" },
            { "db query shopdb \"delete from orders\" into x", "only a single read-only query" },
            { "db assert shopdb \"select 1; select 2\" rows 1", "only a single read-only query" },
            { "db assert shopdb \"update t set a = 1\" rows 1", "only a single read-only query" },
            { "db assert shopdb \"select 1\"", "needs rows {op} {n} or column" },
            { "db assert shopdb \"select 1\" rows == x", "row count must be [==|!=|>=|<=|>|<] <number>, got '=='" },
            { "db assert shopdb \"select 1\" rows 1 x", "unexpected 'x'" },
            { "db assert shopdb \"select 1\" rows", "row count must be" },
            { "db assert shopdb \"select 1\" rows 1 rows 2", "rows given twice" },
            { "db assert shopdb \"select 1\" column a ==", "column needs {col} {op} {value}" },
            { "db assert shopdb \"select 1\" column a === b", "op one of" },
            { "db assert shopdb \"select 1\" column a > null", "null only works with == and !=" },
            { "db assert shopdb \"select 1\" rows 1 within 5", "within must be a duration" },
            { "db assert shopdb \"select 1\" rows 1 within 1h", "within must be a duration" },
            { "db assert shopdb \"select 1\" rows 1 within 5s poll", "poll needs a duration" },
            { "db assert shopdb \"select 1\" rows 1 frobnicate", "unexpected 'frobnicate'" },
            { "db assert events audit '{bad' rows 1", "the Mongo query must be a JSON" },
            { "db assert events '{\"a\": 1}' rows 1", "needs the collection before it" },
            { "db assert shopdb \"select 1\" rows 1 within 1s within 2s", "within given twice" },
            { "db query shopdb \"select nextval('s')\" into x", "side-effecting functions (nextval)" },
            { "db assert shopdb \"select file_write('a', '/tmp/x')\" rows 1", "side-effecting functions (file_write)" },
        };
        for (String[] c : cases) {
            Throwable e = assertThrows(Throwable.class, () -> gen("open chrome\n" + c[0] + "\n"), c[0]);
            assertTrue(parseError(e).contains(c[1]), c[0] + " -> " + parseError(e));
        }
    }

    @Test
    void escapedQuotesInsideQuotesAreUnescaped() throws Exception {
        String java = gen("open chrome\n"
                + "db assert shopdb \"select * from t where a = \\\"b\\\"\" rows 1 column n == 'it\\'s' column m == \"x\\\"y\"\n");
        assertEquals("shopdb||select * from t where a = \"b\"", call(java, 0));
        assertTrue(java.contains("new String[] {\"n == 'it\\\\'s'\", \"m == 'x\\\"y'\"}"), java);
        assertNull(DocsDriftTest.compile(java, tmp.resolve("javac")));
        assertEquals("[it's]", com.gatf.db.check.DbExpect.column("n == 'it\\'s'").toString().replaceAll(".*== '(.*)'", "[$1]"));
    }

    @Test
    void exportsAreUnsupportedWithAReason() {
        assertEquals(ExportCatalog.Decision.UNSUPPORTED, ExportCatalog.get("db").decision);
        assertEquals("DbCommand", ExportCatalog.get("db").commandClass);
        for (String backend : List.of("playwright-ts", "selenium-java")) {
            assertEquals(ExportCatalog.Decision.UNSUPPORTED, ExportCatalog.get(backend, "db").decision, backend);
        }
        com.gatf.export.SelScript.Step s = new SelParser().parse("t", "open chrome\ndb assert shopdb \"select 1\" rows 1\n").steps.get(1);
        assertEquals("db", s.keyword);
        assertEquals(com.gatf.export.SelScript.Kind.UNSUPPORTED, s.kind);
        assertFalse(s.reason == null || s.reason.isEmpty());
        // dblclick still parses as itself
        assertEquals("dblclick", new SelParser().parse("t", "open chrome\ndblclick id@x\n").steps.get(1).keyword);
    }
}

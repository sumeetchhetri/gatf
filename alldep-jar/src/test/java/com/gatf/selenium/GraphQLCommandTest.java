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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.export.ExportCatalog;
import com.gatf.export.SelParser;

/** Δ164: the seleasy {@code graphql} step: parsing, the generated Java (and that it compiles), export parity. */
class GraphQLCommandTest {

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

    static String decode(String java, int nth) {
        Matcher m = Pattern.compile("GraphQLStep\\.run\\(get___cxt___\\(\\), (\\w+) -> evaluate\\(\\1\\), \"([^\"]*)\", \"([^\"]*)\", \"([^\"]*)\"").matcher(java);
        for (int i = 0; i <= nth; i++) assertTrue(m.find(), java);
        return m.group(2) + "|" + new String(Base64.getDecoder().decode(m.group(3)), StandardCharsets.UTF_8) + "|"
                + new String(Base64.getDecoder().decode(m.group(4)), StandardCharsets.UTF_8);
    }

    @Test
    void theQueryAndVariablesReachTheRuntimeUnchanged() throws Exception {
        String java = gen("open chrome\n"
                + "graphql 'https://api.test/graphql' 'query U($id: ID!) { user(id: $id, s: \"a\\\"b\\\\c\") { name } }' vars='{\"id\": \"${uid}\", \"n\": \"x\\\\y\"}' op=U header='Authorization: Bearer ${t}' data='user.name == A' errors-contain='e' save=user\n"
                + "graphql \"https://api.test/graphql\" '{ me { id } }' expect-errors persisted schema-check\n");
        assertEquals("https://api.test/graphql|query U($id: ID!) { user(id: $id, s: \"a\\\"b\\\\c\") { name } }|{\"id\": \"${uid}\", \"n\": \"x\\\\y\"}", decode(java, 0));
        assertEquals("https://api.test/graphql|{ me { id } }|", decode(java, 1));
        assertTrue(java.contains("\"U\", new String[] {\"Authorization: Bearer ${t}\"}, new String[] {\"user.name == A\"}, new String[] {\"e\"}, \"\", 0);"), java);
        assertTrue(java.contains("new String[] {}, new String[] {}, new String[] {}, \"\", 7);"), java);
        assertTrue(Pattern.compile("___add_var__\\(\"user\", ___vd___\\d+\\);").matcher(java).find(), java);
        assertNull(DocsDriftTest.compile(java, tmp.resolve("javac")));
    }

    @Test
    void badStepsFailAtCompileTime() {
        String[][] cases = {
            { "graphql 'https://x/graphql'", "needs a URL and a query" },
            { "graphql 'https://x/graphql' '{ a '", "the query does not parse" },
            { "graphql 'https://x/graphql' 'query A { a } query B { b }'", "set operationName" },
            { "graphql 'https://x/graphql' '{ a }' vars='[1]'", "vars must be a JSON object" },
            { "graphql 'https://x/graphql' '{ a }' vars='{bad'", "vars must be a JSON object" },
            { "graphql 'https://x/graphql' '{ a }' frobnicate", "unknown option" },
            { "graphql 'https://x/graphql' '{ a }' expect-errors=yes", "takes no value" },
            { "graphql 'https://x/graphql' '{ a }' save=", "needs a value" },
            { "graphql 'https://x/graphql' '{ a }' save='1x'", "needs a variable name" },
            { "graphql 'https://x/graphql' '{ a }' header='NoColon'", "Name: value" },
            { "graphql 'https://x/graphql' '{ a }' hash=abc", "64 hex digits" },
        };
        for (String[] c : cases) {
            Throwable e = assertThrows(Throwable.class, () -> gen("open chrome\n" + c[0] + "\n"), c[0]);
            assertTrue(parseError(e).contains(c[1]), c[0] + " -> " + parseError(e));
        }
    }

    @Test
    void aQueryFileIsNotParsedAtCompileTimeAndExportsAreUnsupported() throws Exception {
        String java = gen("open chrome\ngraphql 'https://x/graphql' '@q/broken.graphql'\n");
        assertTrue(decode(java, 0).endsWith("|@q/broken.graphql|"), java);
        assertEquals(ExportCatalog.Decision.UNSUPPORTED, ExportCatalog.get("graphql").decision);
        assertEquals("GraphQLCommand", ExportCatalog.get("graphql").commandClass);
        com.gatf.export.SelScript.Step s = new SelParser().parse("t", "open chrome\ngraphql 'https://x/graphql' '{ a }'\n").steps.get(1);
        assertEquals("graphql", s.keyword);
        assertEquals(com.gatf.export.SelScript.Kind.UNSUPPORTED, s.kind);
        assertFalse(s.reason == null || s.reason.isEmpty());
    }
}

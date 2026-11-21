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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;

/**
 * Δ240: seleasy verbs that had no test: each script is transpiled by the real code generator, the generated Java is
 * checked for what the verb must emit, and it must compile. Loops ({@code loop over}, {@code break}, {@code continue}),
 * the long-form if keywords, embedded code ({@code begin code in} / {@code end code}, {@code <<<}), {@code #j},
 * {@code #transient-variable} and the Robot scroll keys.
 */
class Delta240SeleasyVerbsTest {

    static final Pattern MARKER = Pattern.compile("/\\*GATF_(?:ST_|OP_)?LINE@[^*]*\\*/__set__cln__\\(\"[^\"]*\"\\);");

    /** Transpiles {@code sel}, asserts the generated Java compiles, returns it without the line markers. */
    static String gen(Path tmp, String name, String sel) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve(name));
        AcceptanceTestContext ctx = TranspilerFuzzTest.context(dir);
        String java = Command.read(TranspilerFuzzTest.fileWith(dir, ctx, name + ".sel", sel), new ArrayList<String>(), ctx).javacode();
        assertNull(DocsDriftTest.compile(java, Files.createTempDirectory(dir, "javac")), name + " does not compile");
        return MARKER.matcher(java).replaceAll("");
    }

    static Command one(String line) throws Exception {
        CommandState st = new CommandState();
        return Command.parse(new Object[] { line, 3, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
    }

    static String between(String s, String from, String to) {
        int a = s.indexOf(from);
        assertTrue(a >= 0, "missing " + from);
        int b = s.indexOf(to, a + from.length());
        assertTrue(b > a, "missing " + to + " after " + from);
        return s.substring(a, b);
    }

    @Test
    void loopOverEmitsAForOverTheMatchesWithBreakAndContinueInside(@TempDir Path tmp) throws Exception {
        String j = gen(tmp, "loop", "open chrome\ngoto http://127.0.0.1/\nloop over css@'li.item'\n{\n"
                + "\tif id@'skip'\n\t{\n\t\tcontinue\n\t}\n\tif id@'done'\n\t{\n\t\tbreak\n\t}\n\tclick id@'x'\n}\nclick id@'after'\n");
        assertTrue(j.contains("new String[] {evaluate(\"li.item\"), evaluate(\"\")}, new String[]{\"css\", \"\"}"), j);
        String loop = between(j, "for(final WebElement ", "evaluate(\"after\")");
        assertTrue(loop.contains("continue;") && loop.contains("break;"), loop);
        assertTrue(loop.indexOf("continue;") < loop.indexOf("break;") && loop.indexOf("break;") < loop.indexOf("evaluate(\"x\")"), loop);
        // the long form is the ## loop
        assertEquals("ScopedLoopCommand", one("loop over id@'li'").getClass().getSimpleName());
        assertEquals(one("## id@'li'").toCmd(), one("loop over id@'li'").toCmd());
    }

    @Test
    void breakAndContinueOutsideALoopAreParseErrorsNamingTheirOwnKeyword(@TempDir Path tmp) throws Exception {
        for (String w : new String[] { "break", "continue" }) {
            Path dir = Files.createDirectories(tmp.resolve(w));
            AcceptanceTestContext ctx = TranspilerFuzzTest.context(dir);
            java.io.File f = TranspilerFuzzTest.fileWith(dir, ctx, w + ".sel", "open chrome\ngoto http://127.0.0.1/\n" + w + "\n");
            GatfSelCodeParseError e = org.junit.jupiter.api.Assertions.assertThrows(GatfSelCodeParseError.class,
                    () -> Command.read(f, new ArrayList<String>(), ctx).javacode());
            assertTrue(e.getMessage().contains("line 3") && e.getMessage().contains("(" + w + ")"), e.getMessage());
            String why = String.valueOf(e.getCause() == null ? null : e.getCause().getMessage());
            // Δ240 finding: continue said "Break is allowed only within a loop block"
            assertEquals(Character.toUpperCase(w.charAt(0)) + w.substring(1) + " is allowed only within a loop block", why);
        }
    }

    @Test
    void longFormIfKeywordsAreTheirShortForms() throws Exception {
        assertEquals("IfCommand", one("ifnot id@'a'").getClass().getSimpleName());
        assertTrue(one("ifnot id@'a'").toCmd().startsWith("?!"), one("ifnot id@'a'").toCmd());
        assertTrue(one("if id@'a'").toCmd().startsWith("?") && !one("if id@'a'").toCmd().startsWith("?!"));
        assertEquals("ElseIfCommand", one("else if id@'a'").getClass().getSimpleName());
        assertTrue(one("else if id@'a'").toCmd().startsWith(":?") && !one("else if id@'a'").toCmd().startsWith(":?!"));
        assertTrue(one("else  ifnot id@'a'").toCmd().startsWith(":?!"));
        assertTrue(one(":?! id@'a'").toCmd().startsWith(":?!"));
        assertEquals("ElseCommand", one("else").getClass().getSimpleName());
        assertEquals("ElseCommand", one(":").getClass().getSimpleName());
    }

    @Test
    void ifnotAndElseIfChainsCompile(@TempDir Path tmp) throws Exception {
        String j = gen(tmp, "chain", "open chrome\ngoto http://127.0.0.1/\nifnot id@'a'\n{\n\tclick id@'p'\n}\nelse if id@'b'\n{\n\tclick id@'q'\n}\n"
                + ":?! id@'c'\n{\n\tclick id@'r'\n}\nelse\n{\n\tclick id@'s'\n}\n");
        // one flag for the chain; every later branch is guarded by it (Delta240IfChainBehaviourTest runs it)
        assertEquals(1, count(j, "boolean ___ifcnt___1 = false;"), j);
        assertEquals(3, count(j, "if(!___ifcnt___1){"), j);
        for (String id : new String[] { "a", "b", "c", "p", "q", "r", "s" }) assertTrue(j.contains("evaluate(\"" + id + "\")"), id);
    }

    @Test
    void embeddedJavaBlocksInBothFormsAreEmittedVerbatim(@TempDir Path tmp) throws Exception {
        String j = gen(tmp, "code", "open chrome\ngoto http://127.0.0.1/\nbegin code in java\nSystem.out.println(\"GATF240-begin\");\nend code\n"
                + "<<<(java)\nSystem.out.println(\"GATF240-angle\");\n>>>\nclick id@'after'\n");
        assertTrue(j.indexOf("System.out.println(\"GATF240-begin\");") > 0, j);
        assertTrue(j.indexOf("System.out.println(\"GATF240-angle\");") > j.indexOf("GATF240-begin"), j);
        assertTrue(j.indexOf("evaluate(\"after\")") > j.indexOf("GATF240-angle"), "the script goes on after end code / >>>");
        assertEquals("CodeCommand", one("begin code in java").getClass().getSimpleName());
        assertEquals("EndCodeCommand", one("end code").getClass().getSimpleName());
        assertTrue(one("begin code in java").toCmd().startsWith("<<<"), "the long form is the <<< block");
    }

    @Test
    void anUnknownCodeLanguageIsAParseError() {
        assertThrowsParse("<<< java");   // the language goes in parentheses: <<<(java)
    }

    @Test
    void javaControlStatementsPassThrough(@TempDir Path tmp) throws Exception {
        String j = gen(tmp, "j", "open chrome\ngoto http://127.0.0.1/\n#jfor(int i240=0;i240<2;i240++){}\n#jif(1==1) {} else {}\nclick id@'after'\n");
        assertTrue(j.contains("for(int i240=0;i240<2;i240++){}"), j);
        assertTrue(j.contains("if(1==1) {} else {}"), j);
        assertThrowsParse("#j");   // a statement is required
    }

    @Test
    void transientVariableTakesTheFirstMatchsSubSelector(@TempDir Path tmp) throws Exception {
        String j = gen(tmp, "tv", "open chrome\ngoto http://127.0.0.1/\n#transient-variable tv240 id@'abc' text\n"
                + "#transient-variable tv241 id@'abc' attr@data-prop\nclick id@'after'\n");
        String a = between(j, "transientProviderDataWL(", "evaluate(\"after\")");
        assertTrue(a.contains("new String[] {evaluate(\"abc\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, evaluate(\"text\")"), a);
        assertTrue(a.contains("addToTopLevelProviderTestDataMap(\"tv240\""), a);
        assertTrue(a.contains("addToTopLevelProviderTestDataMap(\"tv241\""), a);
        assertTrue(a.contains("data-prop"), a);
        // only the first match is kept: the copy loop breaks after one row
        String first = between(a, "addToTopLevelProviderTestDataMap(\"tv240\"", "}");
        assertTrue(first.contains("break;"), first);
    }

    @Test
    void scrollKeysPressTheirArrowAndPageKeys(@TempDir Path tmp) throws Exception {
        String j = gen(tmp, "scroll", "open chrome\ngoto http://127.0.0.1/\nscrollup\nscrolldown\nscrollpageup\nscrollpagedown\n");
        int[] keys = { KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN };
        Matcher m = Pattern.compile("java\\.awt\\.Robot (\\w+) = new java\\.awt\\.Robot\\(\\);\\s*\\1\\.keyPress\\((\\d+)\\);").matcher(j);
        int n = 0;
        while (m.find()) {
            assertTrue(n < keys.length, "more Robot blocks than scroll lines");
            assertEquals(keys[n], Integer.parseInt(m.group(2)), "scroll line " + (n + 1));
            n++;
        }
        assertEquals(4, n, j);
        for (String w : new String[] { "scrollup", "scrolldown", "scrollpageup", "scrollpagedown" }) {
            assertEquals("RobotCommand", one(w).getClass().getSimpleName(), w);
        }
    }

    static void assertThrowsParse(String line) {
        org.junit.jupiter.api.Assertions.assertThrows(GatfSelCodeParseError.class, () -> one(line), line);
    }

    static int count(String s, String sub) {
        int n = 0;
        for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + 1)) n++;
        return n;
    }
}

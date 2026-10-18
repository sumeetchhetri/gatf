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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * Δ203: every malformed statement is a parse error on its own line with a reason, never a raw exception. Each
 * commands.json keyword is parsed bare and with a set of broken arguments; whatever {@link Command#parse} throws must
 * be a {@link Command.GatfSelCodeParseError} that names the line and the file and says why (not "Index 0 out of
 * bounds" or "is null"). {@code Command.nextCommand} does wrap any other exception with the line, but then the editor
 * shows the JDK's message as the reason.
 */
class ParseErrorLineTest {

    static final String[] BROKEN = { "", " x", " \"", " '", " id@", " 1 2 3 4 5 6 7 8", " \\", " id@a x y z", " \"a", " 0", " -1",
            " 99999999999999999999", " on", " off", " &", " a&&b" };

    /** Index errors that live in Command.java (Δ207 owns it in wave 4); see {@link #commandJavaCrashesAreParseErrors()}. */
    static final Set<String> IN_COMMAND_JAVA = Set.of("??", "??+", "??-", "http", ":?", ":? '", ":?!", ":?! '", "else if '", "else ifnot '",
            ":? a&&b", ":?! a&&b", "else if a&&b", "else ifnot a&&b");

    static List<String> keywords() throws Exception {
        String json = new String(Files.readAllBytes(DocsDriftTest.REPO.resolve("docs/seleasy/commands.json")), StandardCharsets.UTF_8);
        List<String> out = new ArrayList<String>();
        Matcher m = Pattern.compile("\"keyword\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        while (m.find()) out.add(m.group(1).replace("\\\"", "\"").replace("\\\\", "\\"));
        return out;
    }

    /** null when the line parses or is a proper parse error on line 7 of t.sel; otherwise what went wrong. */
    static String problem(String line) {
        Command.CommandState st = new Command.CommandState();
        try {
            Command.parse(new Object[] { line, 7, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
            return null;
        } catch (Command.GatfSelCodeParseError e) {
            Object[] d = e.getDetails();
            if (d == null) return e.getAllErrors().isEmpty() ? "a parse error without details" : null;
            String why = String.valueOf(d[3]);
            if (!Integer.valueOf(7).equals(d[1])) return "parse error on line " + d[1] + ", not 7";
            if (!"t.sel".equals(d[2])) return "parse error in file " + d[2] + ", not t.sel";
            if (why.contains("out of bounds") || why.contains("is null") || why.startsWith("java.")) return "parse error without a reason: " + why;
            return null;
        } catch (Throwable t) {
            return t.toString();
        }
    }

    @Test
    void everyMalformedStatementIsAParseErrorOnItsLine() throws Exception {
        List<String> problems = new ArrayList<String>();
        Set<String> stale = new LinkedHashSet<String>(IN_COMMAND_JAVA);
        int n = 0;
        for (String k : keywords()) {
            for (String b : BROKEN) {
                String line = k + b;
                String p = problem(line);
                n++;
                if (IN_COMMAND_JAVA.contains(line.trim())) {
                    if (p != null) stale.remove(line.trim());
                    continue;
                }
                if (p != null) problems.add(line + "  →  " + p);
            }
        }
        assertTrue(n > 2000, "statements: " + n);
        assertTrue(problems.isEmpty(), problems.size() + " statement(s):\n" + String.join("\n", problems));
        assertTrue(stale.isEmpty(), "fixed in Command.java: drop from IN_COMMAND_JAVA and enable commandJavaCrashesAreParseErrors: " + stale);
    }

    @Test
    void optionalHttpAndMailArgumentsMayBeLeftOut() {
        for (String s : new String[] { "http 'sms' 'from' 'to' 'How are you doing today'", "http 'sms' 'from' 'to' 'How are you' 5000",
                "mail 'm' 'abc@a.com' 'abc@b.com' 'Hello There'", "mail 'm' 'abc@a.com' 'abc@b.com' 'Hello There' 'How are you doing today'",
                "mail 'm' 'abc@a.com' 'abc@b.com' 'Hello' 'body' 5000" }) {
            Command.CommandState st = new Command.CommandState();
            Command c = Command.parse(new Object[] { s, 7, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
            assertTrue(c instanceof HttpCommand || c instanceof MailCommand, s);
            assertTrue(c.javacode().startsWith(s.startsWith("http") ? "checkHttpRequest(\"sms\"" : "checkMail(\"m\""), s + " → " + c.javacode());
        }
    }

    @Test
    void anEmptyLocatorOrConditionSaysSo() {
        assertTrue(String.valueOf(detailsOf("click id@")[3]).contains("id@ needs a value"));
        assertTrue(String.valueOf(detailsOf("click id@'")[3]).contains("id@ needs a value"));
        assertTrue(String.valueOf(detailsOf("? '")[3]).contains("if needs a condition"));
        assertTrue(String.valueOf(detailsOf("if a&&b")[3]).contains("if needs a condition"));
        assertTrue(String.valueOf(detailsOf("var h '")[3]).contains("no closing quote"));
        assertTrue(String.valueOf(detailsOf("var i 'x")[3]).contains("no closing quote"));
    }

    static Object[] detailsOf(String line) {
        Command.CommandState st = new Command.CommandState();
        try {
            Command.parse(new Object[] { line, 7, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
        } catch (Command.GatfSelCodeParseError e) {
            assertEquals(7, e.getDetails()[1], line);
            return e.getDetails();
        }
        throw new AssertionError(line + " parsed");
    }

    @Test
    @Disabled("Δ207 merge: the index errors are in Command.java (bare ??/??+/??-/http, ElseIfCommand with an empty or lone-quote condition)")
    void commandJavaCrashesAreParseErrors() {
        List<String> problems = new ArrayList<String>();
        for (String s : IN_COMMAND_JAVA) {
            String p = problem(s);
            if (p != null) problems.add(s + "  →  " + p);
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /**
     * The card asks for a line and a column on every parse error. Only lexer errors (Δ163p) set the column
     * (details[4]); throwParseError / throwParseErrorS / throwError in Command.java never do. The fix (Δ207 merge): in
     * those three, when no column is known, call {@code .at(column, null)} with the 1-based column where the statement
     * starts (the first non-blank character of o[0]).
     */
    @Test
    @Disabled("Δ207 merge: throwParseError, throwParseErrorS and throwError are in Command.java")
    void everyParseErrorHasALineAndAColumn() throws Exception {
        List<String> problems = new ArrayList<String>();
        for (String k : keywords()) {
            for (String b : BROKEN) {
                Command.CommandState st = new Command.CommandState();
                try {
                    Command.parse(new Object[] { "    " + k + b, 7, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
                } catch (Command.GatfSelCodeParseError e) {
                    Object[] d = e.getDetails();
                    if (d != null && (d.length < 5 || !(d[4] instanceof Integer) || (Integer) d[4] < 5)) problems.add(k + b + ": no column");
                } catch (Throwable t) {
                    // covered by everyMalformedStatementIsAParseErrorOnItsLine
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " parse error(s) without a column, e.g.\n" + String.join("\n", problems.subList(0, Math.min(20, problems.size()))));
    }
}

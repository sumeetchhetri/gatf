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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * Δ207: Command.parse dispatches through the KEYWORDS table to a parse factory on each command's class, and Command
 * has no nested class left. Δ215 (folded in): `sleep` takes a ${variable} (evaluated at run time) or a whole number
 * of milliseconds; anything else is a parse error with line and column, where it used to become sleep(0).
 */
class Delta207DispatchTest {

    static Command parseLine(String line) {
        CommandState st = new CommandState();
        return Command.parse(new Object[] { line, 7, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
    }

    /** docs/seleasy/commands.json, from the module or the repo root. */
    static java.nio.file.Path catalog() {
        java.nio.file.Path p = java.nio.file.Paths.get("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve("docs/seleasy/commands.json"))) p = p.getParent();
        assertThat(p).as("repo root").isNotNull();
        return p.resolve("docs/seleasy/commands.json");
    }

    static final String[] PROMOTED = { "CommandState", "GatfSelCodeParseError", "FindCommandImpl", "ValueCommand", "ProviderLoopCommand",
            "CommentCommand", "MultiCommentCommand", "EndMultiCommentCommand", "ElseIfCommand", "ElseCommand", "FrameCommand",
            "DoubleClickCommand", "HoverAndClickCommand" };

    @Test
    void theLastNestedClassesAreTopLevel() throws Exception {
        assertThat(Command.class.getDeclaredClasses()).isEmpty();
        for (String n : PROMOTED) {
            Class<?> c = Class.forName("com.gatf.selenium." + n);
            assertThat(c.getEnclosingClass()).as(n).isNull();
        }
        // the enum the 26 provider-aware commands import keeps its place inside ProviderLoopCommand
        assertThat(Class.forName("com.gatf.selenium.ProviderLoopCommand$ProviderType").isEnum()).isTrue();
        assertThat(Modifier.isPublic(GatfSelCodeParseError.class.getModifiers())).isTrue();
    }

    @Test
    void everyRowHasAFactoryAndLiteralRowsAreCatalogued() throws Exception {
        assertThat(Command.KEYWORDS).hasSizeGreaterThan(150);
        String json = new String(Files.readAllBytes(catalog()), StandardCharsets.UTF_8);
        Set<String> catalog = new HashSet<String>();
        Matcher m = Pattern.compile("\"keyword\": \"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        while (m.find()) catalog.add(m.group(1).toLowerCase());
        List<String> missing = new ArrayList<String>();
        for (CommandKeyword k : Command.KEYWORDS) {
            assertThat(k.factory).as(k.toString()).isNotNull();
            if (k.match != CommandKeyword.Match.TEST && !catalog.contains(k.literal.trim().toLowerCase())) missing.add(k.literal);
        }
        assertThat(missing).as("KEYWORDS literals missing from commands.json: run tools/gen-commands/gen_commands.py").isEmpty();
    }

    @Test
    void noLiteralRowIsShadowedByAnEarlierOne() {
        // a row can never fire if an earlier literal row matches everything it matches (first match wins)
        List<CommandKeyword> rows = Command.KEYWORDS;
        List<String> shadowed = new ArrayList<String>();
        for (int i = 0; i < rows.size(); i++) {
            CommandKeyword late = rows.get(i);
            if (late.match == CommandKeyword.Match.TEST) continue;
            String probe = late.literal + (late.match == CommandKeyword.Match.STARTS || late.match == CommandKeyword.Match.STARTS_LC ? "x" : "");
            for (int j = 0; j < i; j++) {
                CommandKeyword early = rows.get(j);
                if (early.match == CommandKeyword.Match.TEST) continue;
                if (early.matches(probe, probe.toLowerCase())) shadowed.add(early.literal + " before " + late.literal);
            }
        }
        // the two overlaps the old chain had too: `?` already takes `?!` lines and `:?` takes `:?!` lines (their factories
        // handle both); the longer rows stay for the catalog. Any other entry is a new keyword placed after a shorter one.
        assertThat(shadowed).containsExactly("? before ?!", ":? before :?!");
    }

    @Test
    void literalRowsMatchAsTheChainDid() {
        CommandKeyword goTo = CommandKeyword.find(Command.KEYWORDS, "GOTO http://a");
        assertThat(goTo.literal).isEqualTo("goto ");
        assertThat(CommandKeyword.find(Command.KEYWORDS, "Pass").literal).isEqualTo("pass");
        assertThat(CommandKeyword.find(Command.KEYWORDS, "PASS x")).isNull();   // `pass ` is case-sensitive, as before
        assertThat(CommandKeyword.find(Command.KEYWORDS, "??+5 id@a").literal).isEqualTo("??+");
        assertThat(CommandKeyword.find(Command.KEYWORDS, "screenshot\tcompare a").match).isEqualTo(CommandKeyword.Match.TEST);
        assertThat(CommandKeyword.find(Command.KEYWORDS, "no such keyword")).isNull();
        assertThat(parseLine("timeout 30").getClass()).isEqualTo(TimeoutCommand.class);
        assertThat(parseLine("zoom 1 2").getClass()).isEqualTo(MZoomCommand.class);
        assertThat(parseLine("else ifnot id@a").getClass()).isEqualTo(ElseIfCommand.class);
    }

    @Test
    void theFactoriesUpdateTheParserStateAsBefore() {
        CommandState st = new CommandState();
        Command.parse(new Object[] { "timeout 45", 1, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
        assertThat(st.timeoutNum).isEqualTo(45);
        Command.parse(new Object[] { "<<<", 2, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
        assertThat(st.codeStart).isTrue();
        Command.parse(new Object[] { ">>>", 3, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
        assertThat(st.codeStart).isFalse();
        Command.parse(new Object[] { "route **/api/users fulfill 200 users.json", 4, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
        assertThat(st.hasRouteCommand).isTrue();
    }

    // ---------------------------------------------------------------------------------------------- Δ215: sleep

    @Test
    void sleepLiteralsAreUnchanged() {
        assertThat(parseLine("sleep 250").javacode()).isEqualTo("sleep(250);\n");
        assertThat(parseLine("sleep   007  ").toCmd()).isEqualTo("sleep 7");
        assertThat(parseLine("sleep 0").javacode()).isEqualTo("sleep(0);\n");
        assertThat(parseLine("sleep 9223372036854775807").javacode()).isEqualTo("sleep(9223372036854775807);\n");
        assertThat(parseLine("SLEEP \"100\"").javacode()).isEqualTo("sleep(100);\n");
    }

    @Test
    void aSleepVariableIsEvaluatedAtRunTime() {
        Command c = parseLine("sleep ${t}");
        assertThat(c).isInstanceOf(SleepCommand.class);
        assertThat(c.toCmd()).isEqualTo("sleep ${t}");
        assertThat(c.javacode()).isEqualTo("sleep(com.gatf.selenium.SleepCommand.millis(evaluate(\"${t}\"), \"${t}\"));\n");
        assertThat(parseLine("sleep \"${a}0\"").javacode()).contains("evaluate(\"${a}0\")");
        assertThat(SleepCommand.millis(" 1500 ", "${t}")).isEqualTo(1500L);
        assertThat(SleepCommand.millis("0", "${t}")).isEqualTo(0L);
    }

    @Test
    void aBadRunTimeValueFailsTheStepWithoutEchoingIt() {
        for (String v : new String[] { "1e3", "-5", "", "abc", "99999999999999999999", null }) {
            assertThatThrownBy(() -> SleepCommand.millis(v, "${secret:db}"))
                    .hasMessage("sleep ${secret:db}: the value is not a whole number of milliseconds (0 to 9223372036854775807)");
        }
        assertThatThrownBy(() -> SleepCommand.millis("hunter2", "${pw}")).satisfies(t -> assertThat(t.getMessage()).doesNotContain("hunter2"));
    }

    @Test
    void aBadSleepLiteralIsAParseErrorWithLineAndColumn() {
        Object[][] bad = { { "sleep 1e3", 7 }, { "sleep 99999999999999999999", 7 }, { "sleep -5", 7 }, { "sleep +5", 7 },
                { "sleep soon", 7 }, { "  sleep   12x", 11 }, { "\tsleep 0x10", 8 }, { "sleep 1.5", 7 }, { "sleep $5", 7 }, { "sleep 5$", 7 } };
        for (Object[] b : bad) {
            String line = (String) b[0];
            assertThatThrownBy(() -> parseLine(line)).as(line).isInstanceOf(GatfSelCodeParseError.class)
                    .hasMessageStartingWith("Error parsing command at line 7 in file t.sel")
                    .satisfies(t -> {
                        Object[] d = ((GatfSelCodeParseError) t).getDetails();
                        assertThat(d[1]).isEqualTo(7);
                        assertThat(d[3].toString()).startsWith("sleep needs a whole number of milliseconds");
                        assertThat(d[4]).as(line + " column").isEqualTo(b[1]);
                    });
        }
    }

    @Test
    void theFactoriesAreStaticMethodsOnTheCommandClasses() throws Exception {
        Method m = SleepCommand.class.getDeclaredMethod("parse", String.class, Object[].class, CommandState.class);
        assertThat(Modifier.isStatic(m.getModifiers())).isTrue();
        assertThat(m.getReturnType()).isEqualTo(Command.class);
    }
}

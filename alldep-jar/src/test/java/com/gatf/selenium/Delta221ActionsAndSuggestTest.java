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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Δ221: handleActions dispatches through the ACTIONS table (element verb → parse factory on the command's class), and
 * an unknown statement word names the nearest keyword ("did you mean `click`?").
 */
class Delta221ActionsAndSuggestTest {

    static Object[] details(String line, CommandState st) {
        return new Object[] { line, 7, new File("t.sel"), "", st, "t.sel" };
    }

    static Command parseLine(String line) {
        CommandState st = new CommandState();
        return Command.parse(details(line, st), st, null);
    }

    static String reason(String line, CommandState st) {
        try {
            Command.parse(details(line, st), st, null);
        } catch (GatfSelCodeParseError e) {
            return String.valueOf(e.getDetails()[3]);
        }
        throw new AssertionError("no parse error for " + line);
    }

    @Test
    void everyVerbHasItsRowAndFactory() {
        Object[][] cases = {
            { "type 'abc' id@x", TypeCommand.class }, { "sendkeysbl 'abc' id@x", TypeCommand.class }, { "chord 'a'", TypeCommand.class },
            { "randomize id@x", TypeCommand.class }, { "upload '/a.txt' id@x", UploadCommand.class }, { "select first id@x", SelectCommand.class },
            { "click id@x", ClickCommand.class }, { "clicknf id@x", ClickCommand.class }, { "click", ClickCommand.class }, { "clickfo", ClickCommand.class },
            { "doubleclick id@x", DoubleClickCommand.class }, { "doubleclick", DoubleClickCommand.class }, { "dblclick id@x", DoubleClickCommand.class },
            { "DBLCLICK", DoubleClickCommand.class }, { "hover id@x", HoverCommand.class }, { "hover", HoverCommand.class },
            { "hoverclick id@a id@b", HoverAndClickCommand.class }, { "clear id@x", ClearCommand.class }, { "clear", ClearCommand.class },
            { "submit id@x", SubmitCommand.class }, { "submit", SubmitCommand.class }, { "actions moveto id@x click", ActionsCommand.class },
            { "robot keydown 65", RobotCommand.class }, { "scrollup", RobotCommand.class }, { "scrollpagedown", RobotCommand.class },
        };
        CommandState st = new CommandState();
        for (Object[] c : cases) {
            Command cmd = Command.handleActions((String) c[0], null, details((String) c[0], st), st);
            assertThat(cmd).as((String) c[0]).isInstanceOf((Class<?>) c[1]);
        }
        // as before the table: a bare type verb and other lines build nothing here
        for (String none : new String[] { "type", "sendkeys", "goto x", "clickx id@x", "hoverx", "", "select", "upload" }) {
            assertThat(Command.handleActions(none, null, details(none, st), st)).as(none).isNull();
        }
    }

    @Test
    void theElementFoundByAWaitReachesTheFactory() {
        CommandState st = new CommandState();
        FindCommand found = new FindCommand("id@x", details("id@x", st), st);
        Command a = Command.handleActions("actions click", found, details("actions click", st), st);
        assertThat(a).isInstanceOf(ActionsCommand.class);
        Command t = Command.handleActions("type 'abc'", found, details("type 'abc'", st), st);
        assertThat(t).isInstanceOf(TypeCommand.class);
        // and through a wait statement, as before
        Command w = parseLine("??3 id@x click");
        assertThat(w.children).hasSize(1);
        assertThat(w.children.get(0)).isInstanceOf(ClickCommand.class);
    }

    @Test
    void theTableKeepsTheOldOrderAndForm() throws Exception {
        assertThat(Command.ACTIONS).hasSize(22);
        List<String> rows = new ArrayList<>();
        for (ActionKeyword k : Command.ACTIONS) rows.add(k.toString());
        assertThat(rows.indexOf("STARTS_LC \"hover \"")).isLessThan(rows.indexOf("STARTS_LC \"hoverclick \""));
        // gen_commands reads the literal rows from the source: they stay act(MATCH, "literal", Class::factory)
        String src = new String(Files.readAllBytes(Delta207DispatchTest.catalog().getParent().getParent().getParent()
                .resolve("alldep-jar/src/main/java/com/gatf/selenium/Command.java")), StandardCharsets.UTF_8);
        int i = src.indexOf("static final List<ActionKeyword> ACTIONS");
        String table = src.substring(i, src.indexOf(");", i));
        assertThat(table.split("\\bact\\(").length - 1).isEqualTo(19);
        assertThat(table.split("\\bactWhen\\(").length - 1).isEqualTo(3);
    }

    @Test
    void anUnknownWordNamesTheNearestKeyword() {
        assertThat(reason("clik id@x", new CommandState())).isEqualTo("No func/subtest with that name found - clik; did you mean `click`?");
        assertThat(reason("slep 100", new CommandState())).isEqualTo("No func/subtest with that name found - slep; did you mean `sleep`?");
        assertThat(reason("hovr id@x", new CommandState())).endsWith("did you mean `hover`?");
        assertThat(reason("CLCIK id@x", new CommandState())).endsWith("did you mean `click`?");   // a swap is one edit
        // a multi-word keyword is matched on its first word
        assertThat(reason("wait 5 id@x", new CommandState())).endsWith("did you mean `wait for` or `wait till visible`?");
        assertThat(reason("loop x", new CommandState())).endsWith("did you mean `loop over`?");
        // far from every keyword, or too short to guess: the message is as before
        assertThat(reason("frobnicate id@x", new CommandState())).isEqualTo("No func/subtest with that name found - frobnicate");
        assertThat(reason("x id@x", new CommandState())).isEqualTo("No func/subtest with that name found - x");
    }

    @Test
    void neverForADeclaredSubtestOrFunc() {
        CommandState st = new CommandState();
        Command.parse(details("subtest \"clik\"", st), st, null);
        // the declared name is called, never "corrected"
        assertThat(parseLine0("clik", st)).isInstanceOf(NlpExecSubTestCommand.class);
        assertThat(KeywordSuggest.nearest("clik", KeywordSuggest.catalogKeywords(), List.of("Clik"))).isEmpty();
        assertThat(KeywordSuggest.didYouMean("slep", List.of("slep"))).isEmpty();
    }

    static Command parseLine0(String line, CommandState st) {
        return Command.parse(details(line, st), st, null);
    }

    @Test
    void distanceAndTies() {
        assertThat(KeywordSuggest.distance("clik", "click", 2)).isEqualTo(1);
        assertThat(KeywordSuggest.distance("clcik", "click", 2)).isEqualTo(1);
        assertThat(KeywordSuggest.distance("abcdef", "click", 2)).isEqualTo(3);
        assertThat(KeywordSuggest.nearest("clse", List.of("click", "close", "else"), Set.of())).containsExactly("close", "else");
        assertThat(KeywordSuggest.nearest("wait", List.of("mail", "wait for", "wait till visible"), Set.of())).containsExactly("wait for", "wait till visible");
        assertThat(KeywordSuggest.didYouMean("clse", null)).contains("`close`").contains(" or ");
        assertThat(KeywordSuggest.nearest("click", List.of("click", "clock"), Set.of())).isEmpty();   // a keyword itself
        assertThat(KeywordSuggest.nearest("ab", List.of("db"), Set.of())).isEmpty();    // under 3 letters: no guess
        assertThat(KeywordSuggest.nearest("it", KeywordSuggest.catalogKeywords(), Set.of())).isEmpty();
        assertThat(KeywordSuggest.nearest("do", KeywordSuggest.catalogKeywords(), Set.of())).isEmpty();
        assertThat(KeywordSuggest.nearest("tpe", List.of("type"), Set.of())).containsExactly("type");    // 1 edit from 3 letters
        // a typo in a multi-word subtest call names that subtest's first word: not a keyword typo
        assertThat(KeywordSuggest.nearest("clik", KeywordSuggest.catalogKeywords(), List.of("clik twice"))).isEmpty();
        assertThat(KeywordSuggest.nearest("a", List.of("db", "ws"), Set.of())).isEmpty();
        // 2 edits only from 6 letters on: `para` is not "pass", `ele-screnshto` is "ele-screenshot"
        assertThat(KeywordSuggest.nearest("para", List.of("pass", "var"), Set.of())).isEmpty();
        assertThat(KeywordSuggest.nearest("ele-scrrenshto", List.of("ele-screenshot"), Set.of())).containsExactly("ele-screenshot");
        // symbols and built-in plugins are never "corrected"
        assertThat(KeywordSuggest.nearest("#sql", List.of("dsq"), Set.of())).isEmpty();
        assertThat(KeywordSuggest.nearest("api", List.of("tap"), Set.of())).isEmpty();
        assertThat(KeywordSuggest.catalogKeywords()).contains("click", "sleep", "ele-screenshot").contains("wait for").doesNotContain("??", "#p", "^", "curl:");
        assertThatThrownBy(() -> KeywordSuggest.catalogKeywords().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }
}

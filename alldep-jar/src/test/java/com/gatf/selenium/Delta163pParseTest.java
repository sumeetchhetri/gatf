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
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ163p bug 6: a broken quote is one seleasy error with a column; residual javac errors read as seleasy, one per line. */
class Delta163pParseTest {

    private static Command parseLine(String line, Command.CommandState st) {
        return Command.parse(new Object[] { line, 3, new File("t.sel"), "", st, "t.sel" }, st, null);
    }

    @Test
    void unclosedQuoteIsOneErrorWithItsColumn() {
        // Sumeet's case: the closing " removed. Base: 5-7 javac errors "unclosed string literal (generated line N)"
        String line = "?? id@passwordId type \"secret";
        SelLexer.LexError e = SelLexer.check(line);
        assertThat(e).isNotNull();
        assertThat(e.column).isEqualTo(23);
        assertThat(e.message).isEqualTo("Unclosed quote; started at column 23");
        // the column counts the raw line, indentation included (the editor's column)
        assertThat(SelLexer.check("    ?? id@x type \"s").column).isEqualTo(18);
    }

    @Test
    void otherQuoteErrors() {
        assertThat(SelLexer.check("?? id@x type ab\"c").message).startsWith("Stray quote at column 16");
        assertThat(SelLexer.check("?? id@x type \"ab\"c\"").message).startsWith("Stray quote at column 19");
        assertThat(SelLexer.check("click xpath@//a[@id=\"x]").message).isEqualTo("Unclosed quote; started at column 21");
    }

    @Test
    void validLinesHaveNoLexicalError() {
        for (String s : new String[] { "?? id@x type \"ok\"", "?? id@x type \"it's\"", "?? id@x type O'Brien", "?? id@x type 'abc",
                "?? id@x type abc'", "click xpath@\"//a[text()=\\\"Log in\\\"]\"", "?? id@x type \"a\\\\\"", "goto https://example.com/a?b=1",
                "click id@x // a \"q", "?? id@x type \"ok\" // don't \"", "click xpath@\"//*[contains(text(),'a')]\"", "", "open chrome",
                // verifier/R0 round: what sanitize reads as closed values. A " inside '…' is part of the value (export-corpus
                // 11-escaping.sel: `click id@'weird id"]'` compiles), and "a\" is closed by sanitize's own pattern
                // (`click id@"a\"` compiles); a value that then does not compile is javac's, reported per line in seleasy terms
                "click id@'weird id\"]'", "click css@'a[title=\"x\\\"y\"]'", "?? id@x type 'it\"s'", "click id@\"a\\\"",
                "type \"it's \\\"quoted\\\" with `back` ticks and ${ not a ref} and $v{who}\" id@q", "?? id@x text =\"x\\y z\"",
                // blind verifier: each saves with HTTP 200 on 5.0.1 (a " inside a '…' value)
                "?? css@'input[name=\"q]' click", "?? id@'a\"b' click", "click name@'x\"'", "hover css@'[data-x=\"1]'",
                "click id@'a\"b' // trailing", "jsvar v1 'return \"123'", "fail 'it said \"no'", "?? id@x text ='a\"b'" }) {
            assertThat(SelLexer.check(s)).as(s).isNull();
        }
    }

    @Test
    void commandRaisesTheLexicalErrorAsAParseErrorWithColumn() {
        Command.CommandState st = new Command.CommandState();
        assertThatThrownBy(() -> parseLine("?? id@passwordId type \"secret", st)).isInstanceOf(Command.GatfSelCodeParseError.class)
                .satisfies(e -> {
                    Object[] d = ((Command.GatfSelCodeParseError) e).getDetails();
                    assertThat(d[1]).isEqualTo(3);
                    assertThat(d[2]).isEqualTo("t.sel");
                    assertThat(d[3]).isEqualTo("Unclosed quote; started at column 23");
                    assertThat(d[4]).isEqualTo(23);
                    assertThat(d[5]).isNull();
                });
    }

    @Test
    void lexerSkipsJavaCommentsAndValueLists() {
        // exec / execjs carry Java / JS (javac checks them); comments are text
        assertThat(parseLine("exec char c = '\"';", new Command.CommandState())).isNotNull();
        assertThat(parseLine("// a \"comment", new Command.CommandState())).isNotNull();
        assertThat(parseLine("/* a \"comment */", new Command.CommandState())).isNotNull();
        Command.CommandState st = new Command.CommandState();
        st.commentStart = true;
        assertThat(parseLine("inside \"a block comment", st)).isNotNull();
    }

    @Test
    void wholeScriptGivesExactlyOneErrorForTheBrokenLine(@TempDir Path dir) throws Exception {
        File f = dir.resolve("b6.sel").toFile();
        Files.write(f.toPath(), Arrays.asList("open chrome", "goto https://example.com", "?? id@passwordId type \"secret", "click id@login"),
                StandardCharsets.UTF_8);
        Command.CommandState st = new Command.CommandState();
        assertThatThrownBy(() -> Command.getAll(Files.readAllLines(f.toPath()), f, st)).isInstanceOf(Command.GatfSelCodeParseError.class)
                .satisfies(e -> {
                    Command.GatfSelCodeParseError pe = (Command.GatfSelCodeParseError) e;
                    List<Command.GatfSelCodeParseError> all = pe.getAllErrors() != null && !pe.getAllErrors().isEmpty() ? pe.getAllErrors()
                            : Collections.singletonList(pe);
                    assertThat(all).hasSize(1);
                    assertThat(all.get(0).getDetails()[1]).isEqualTo(3);
                    assertThat(all.get(0).getDetails()[3]).isEqualTo("Unclosed quote; started at column 23");
                });
    }

    @Test
    void javacErrorsOfOneLineBecomeOnePlainMessage() {
        // the base's 5 javac errors for the unclosed quote: one seleasy message
        assertThat(SelCompileErrors.plain(Arrays.asList("')' or ',' expected", "';' expected", "unclosed character literal", "not a statement",
                "unclosed string literal"))).isEqualTo("Unclosed quote in this step");
        assertThat(SelCompileErrors.plain(Arrays.asList("incompatible types: String cannot be converted to int")))
                .isEqualTo("Type mismatch: String cannot be used as int");
        // ECJ names types in full: the message uses simple names (e2e: "java.lang.String cannot be used as int")
        assertThat(SelCompileErrors.plain(Arrays.asList("incompatible types: java.lang.String cannot be converted to int")))
                .isEqualTo("Type mismatch: String cannot be used as int");
        assertThat(SelCompileErrors.simple("java.util.List<java.lang.String>")).isEqualTo("List<String>");
        assertThat(SelCompileErrors.plain(Arrays.asList("cannot find symbol\n  symbol:   variable foo\n  location: class X")))
                .isEqualTo("Unknown name 'foo' (not a defined variable, function or class)");
        assertThat(SelCompileErrors.plain(Arrays.asList("';' expected", "illegal start of expression")))
                .isEqualTo("Syntax error in this step: check its quotes, brackets and operators");
        assertThat(SelCompileErrors.plain(Arrays.asList("variable x is already defined in method run()"))).isEqualTo("'x' is already defined");
        assertThat(SelCompileErrors.plain(Arrays.asList("something new"))).isEqualTo("This step does not compile");
        assertThat(SelCompileErrors.plain(null)).isEqualTo("This step does not compile");
        // no javac or "generated line" wording reaches the plain message
        for (String m : new String[] { "unclosed string literal", "cannot find symbol", "';' expected" })
            assertThat(SelCompileErrors.plain(Collections.singletonList(m))).doesNotContain("generated").doesNotContain("Java");
    }

    @Test
    void detailsCarryColumnAndCompilerText() {
        Command.GatfSelCodeParseError e = new Command.GatfSelCodeParseError("m", new Object[] { "x", 4, "/a.sel", null, null, "a.sel" },
                new RuntimeException("Type mismatch")).at(null, "Java compile error: incompatible types (generated line 9)");
        assertThat(e.getDetails()).containsExactly("x", 4, "a.sel", "Type mismatch", null, "Java compile error: incompatible types (generated line 9)");
    }
}

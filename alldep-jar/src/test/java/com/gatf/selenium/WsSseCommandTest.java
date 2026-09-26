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

import org.junit.jupiter.api.Test;

/** Δ166: the ws / sse seleasy steps parse, emit one StreamSteps call with every value evaluated, and report errors. */
class WsSseCommandTest {

    private static Command parse(String line) {
        Command.CommandState st = new Command.CommandState();
        return Command.parse(new Object[] { line, 1, new File("t.sel"), "", st, "t.sel" }, st, null);
    }

    @Test
    void wsStepsParseToWsCommand() {
        Command c = parse("ws connect chat \"ws://localhost:8080/chat\" protocol chat.v1 header \"Authorization: Bearer $token\"");
        assertThat(c).isInstanceOf(WsCommand.class);
        assertThat(c.javacode()).isEqualTo("__traceAction__(\"ws\", com.gatf.protocol.ws.StreamSteps.run(__streamOwner__(), \"ws\", \"connect\", new String[]{"
                + "\"name\", evaluate(\"chat\"), \"url\", evaluate(\"ws://localhost:8080/chat\"), \"header\", evaluate(\"Authorization: Bearer $token\"), "
                + "\"protocol\", evaluate(\"chat.v1\")}));\n");
        assertThat(c.toCmd()).isEqualTo("ws connect \"chat\" \"ws://localhost:8080/chat\" protocol \"chat.v1\" header \"Authorization: Bearer $token\"");
    }

    @Test
    void quotesAndBackslashesAreEscapedIntoJava() {
        String js = parse("ws send chat '{\"type\":\"join\",\"path\":\"C:\\\\x\"}'").javacode();
        assertThat(js).contains("\"text\", evaluate(\"{\\\"type\\\":\\\"join\\\",\\\"path\\\":\\\"C:\\\\\\\\x\\\"}\")");
        js = parse("ws expect chat regex \"echo: \\d+\" within 2000").javacode();
        assertThat(js).contains("\"mode\", evaluate(\"regex\"), \"pattern\", evaluate(\"echo: \\\\d+\"), \"within\", evaluate(\"2000\")");
        // a quoted value can never close the Java string literal or inject code
        js = parse("ws send chat \"a\\\"); System.exit(1); //\"").javacode();
        assertThat(js).contains("\"text\", evaluate(\"a\\\"); System.exit(1); //\")}));");
    }

    @Test
    void parseTimeChecksSeeTheRunTimeValue() {
        // verifier minor 2: the parser checked the raw text while the run time got esc()'s result
        assertThat(WsCommand.runTimeValue("C:\\\\temp")).isEqualTo("C:\\temp");   // \\t is kept as one backslash + t
        assertThat(WsCommand.runTimeValue("C:\\data")).isEqualTo("C:\\data");      // a single backslash is literal
        assertThat(WsCommand.runTimeValue("say \\\"hi\\\"")).isEqualTo("say \"hi\"");
        assertThat(parse("ws expect chat regex \"\\bword\\b\"")).isInstanceOf(WsCommand.class);
        assertThat(parse("ws expect chat regex \"^echo: \\d+$\"")).isInstanceOf(WsCommand.class);
        assertThatThrownBy(() -> parse("ws expect chat regex \"(x$\"")).hasStackTraceContaining("invalid regex");
    }

    @Test
    void sseStepsParseToSseCommand() {
        Command c = parse("sse subscribe feed \"http://localhost:8080/events\" event price event status");
        assertThat(c).isInstanceOf(SseCommand.class);
        assertThat(c.javacode()).contains("StreamSteps.run(__streamOwner__(), \"sse\", \"subscribe\"").contains("\"events\", evaluate(\"price\"), \"events\", evaluate(\"status\")");
        assertThat(parse("sse expect feed event price json '{\"symbol\":\"ACME\"}' within 5000")).isInstanceOf(SseCommand.class);
        assertThat(parse("sse close feed").javacode()).contains("\"close\", new String[]{\"name\", evaluate(\"feed\")}");
        assertThat(parse("WS close chat 1000")).isInstanceOf(WsCommand.class);   // keywords are case-insensitive like the rest
    }

    @Test
    void badStepsAreParseErrors() {
        assertThatThrownBy(() -> parse("ws shout chat")).hasStackTraceContaining("unknown verb");
        assertThatThrownBy(() -> parse("ws expect chat json '{bad'")).hasStackTraceContaining("invalid JSON");
        assertThatThrownBy(() -> parse("sse send feed x")).hasStackTraceContaining("unknown verb");
        assertThatThrownBy(() -> parse("ws close chat 1006")).hasStackTraceContaining("1000 or 3000-4999");
    }

    @Test
    void wordsStartingWithWsOrSseAreNotTheseSteps() {
        for (String line : new String[] {"wsx chat", "ssex feed"}) {
            Throwable t = org.assertj.core.api.Assertions.catchThrowable(() -> parse(line));
            assertThat(t).isNotNull();
            assertThat(org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace(t)).doesNotContain("unknown verb");
        }
    }
}

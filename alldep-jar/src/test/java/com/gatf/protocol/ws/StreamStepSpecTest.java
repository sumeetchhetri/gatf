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
package com.gatf.protocol.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Δ166: the ws / sse step grammar. */
class StreamStepSpecTest {

    @Test
    void tokenizerKeepsQuotesApart() {
        List<StreamStepSpec.Token> t = StreamStepSpec.tokenize("send chat '{\"a\":1}' \"say \\\"hi\\\"\" bare");
        assertThat(t).extracting(x -> x.text).containsExactly("send", "chat", "{\"a\":1}", "say \\\"hi\\\"", "bare");
        assertThat(t).extracting(x -> x.quoted).containsExactly(false, false, true, true, false);
        assertThatThrownBy(() -> StreamStepSpec.tokenize("send chat \"open")).hasMessageContaining("unbalanced");
    }

    @Test
    void wsConnectWithOptions() {
        StreamStepSpec s = StreamStepSpec.parse("ws", "connect chat \"ws://h/c\" protocol chat.v1 protocol chat.v2 header \"Authorization: Bearer $t\" timeout 3000 max 50");
        assertThat(s.verb).isEqualTo("connect");
        assertThat(s.url).isEqualTo("ws://h/c");
        assertThat(s.protocols).containsExactly("chat.v1", "chat.v2");
        assertThat(s.headers).containsExactly("Authorization: Bearer $t");
        assertThat(s.timeout).isEqualTo("3000");
        assertThat(s.max).isEqualTo("50");
        assertThat(s.toPairs()).containsExactly("name", "chat", "url", "ws://h/c", "header", "Authorization: Bearer $t",
                "protocol", "chat.v1", "protocol", "chat.v2", "timeout", "3000", "max", "50");
    }

    @Test
    void expectForms() {
        StreamStepSpec s = StreamStepSpec.parse("ws", "expect chat json '{\"type\":\"joined\"}' within 5000");
        assertThat(s.mode).isEqualTo("json");
        assertThat(s.pattern).isEqualTo("{\"type\":\"joined\"}");
        assertThat(s.within).isEqualTo("5000");
        s = StreamStepSpec.parse("ws", "expect chat \"json\"");           // quoted: the pattern, not the mode
        assertThat(s.mode).isNull();
        assertThat(s.pattern).isEqualTo("json");
        s = StreamStepSpec.parse("ws", "expect chat text");                // a lone word is the pattern
        assertThat(s.pattern).isEqualTo("text");
        s = StreamStepSpec.parse("sse", "expect feed event price regex \"ACME\"");
        assertThat(s.event).isEqualTo("price");
        assertThat(s.mode).isEqualTo("regex");
        s = StreamStepSpec.parse("ws", "expect chat \"within\" within 10");
        assertThat(s.pattern).isEqualTo("within");
        assertThat(s.within).isEqualTo("10");
    }

    @Test
    void closeAndExpectClose() {
        assertThat(StreamStepSpec.parse("ws", "close chat").code).isNull();
        StreamStepSpec s = StreamStepSpec.parse("ws", "close chat 4000 \"bye now\"");
        assertThat(s.code).isEqualTo("4000");
        assertThat(s.reason).isEqualTo("bye now");
        s = StreamStepSpec.parse("ws", "expectclose chat 4001 within 3000");
        assertThat(s.code).isEqualTo("4001");
        assertThat(s.within).isEqualTo("3000");
        assertThat(StreamStepSpec.parse("ws", "expectclose chat within 10").code).isNull();
        assertThat(StreamStepSpec.parse("sse", "close feed").verb).isEqualTo("close");
        assertThat(StreamStepSpec.parse("sse", "connect feed http://h/e").verb).isEqualTo("subscribe");   // alias
    }

    @Test
    void sseSubscribeEvents() {
        StreamStepSpec s = StreamStepSpec.parse("sse", "subscribe feed \"https://h/e\" event price event status header \"X-A: b\"");
        assertThat(s.events).containsExactly("price", "status");
        assertThat(s.headerPairs()).hasSize(1);
        assertThat(s.headerPairs().get(0)).containsExactly("X-A", "b");
    }

    @Test
    void parseErrorsAreSpecific() {
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "")).hasMessageContaining("missing verb");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "shout chat")).hasMessageContaining("unknown verb");
        assertThatThrownBy(() -> StreamStepSpec.parse("sse", "send feed x")).hasMessageContaining("unknown verb");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "connect")).hasMessageContaining("missing connection name");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "connect chat")).hasMessageContaining("missing URL");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "connect chat ftp://h")).hasMessageContaining("URL must start with ws://");
        assertThatThrownBy(() -> StreamStepSpec.parse("sse", "subscribe f ws://h")).hasMessageContaining("http:// or https://");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "connect chat ws://h colour red")).hasMessageContaining("unknown option 'colour'");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "connect chat ws://h timeout")).hasMessageContaining("needs a value");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "connect chat ws://h header nocolon")).hasMessageContaining("Name: value");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "send chat hello world")).hasMessageContaining("quote the message");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "expect chat json '{bad'")).hasMessageContaining("invalid JSON");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "expect chat regex '('")).hasMessageContaining("invalid regex");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "expect chat x within soon")).hasMessageContaining("within must be a number");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "expect chat x within 99999999")).hasMessageContaining("within must be");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "close chat 1006")).hasMessageContaining("1000 or 3000-4999");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "close chat 999")).hasMessageContaining("close code must be");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "connect \"bad name\" ws://h")).hasMessageContaining("connection name");
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "expect chat x within 5 extra")).hasMessageContaining("unexpected 'extra'");
    }

    @Test
    void aBareDollarIsTextAndStillChecked() {
        assertThat(StreamStepSpec.dyn("^echo: hel+o$")).isFalse();
        assertThat(StreamStepSpec.dyn("${token}")).isTrue();
        assertThat(StreamStepSpec.dyn("$!x")).isTrue();
        assertThat(StreamStepSpec.dyn("a $1 b")).isFalse();
        assertThatThrownBy(() -> StreamStepSpec.parse("ws", "expect chat regex \"(x$\"")).hasMessageContaining("invalid regex");
    }

    @Test
    void variablesDeferChecksToRunTimeAndStructureIsFixed() {
        StreamStepSpec s = StreamStepSpec.parse("ws", "expect $conn json \"$pattern\" within $ms");
        assertThat(s.pattern).isEqualTo("$pattern");
        // at run time the evaluated values are checked; a value can never add options
        assertThatThrownBy(() -> StreamStepSpec.fromPairs("ws", "expect", new String[] {"name", "chat", "mode", "json", "pattern", "{x", "within", "5"}))
                .hasMessageContaining("invalid JSON");
        StreamStepSpec r = StreamStepSpec.fromPairs("ws", "send", new String[] {"name", "chat", "text", "hi\" within 1 \""});
        assertThat(r.text).isEqualTo("hi\" within 1 \"");
        assertThat(r.within).isNull();
        assertThatThrownBy(() -> StreamStepSpec.fromPairs("ws", "send", new String[] {"name"})).hasMessageContaining("bad arguments");
        assertThatThrownBy(() -> StreamStepSpec.fromPairs("ws", "send", new String[] {"bogus", "x"})).hasMessageContaining("unknown argument");
    }

    @Test
    void toCmdRoundTrips() {
        for (String src : new String[] {
                "ws connect \"chat\" \"ws://h/c\" protocol \"p1\" header \"A: b\" timeout 10 max 5",
                "ws send \"chat\" '{\"a\":1}'",
                "ws expect \"chat\" json '{\"a\":1}' within 20",
                "ws close \"chat\" 4000 \"r\"",
                "sse subscribe \"feed\" \"http://h/e\" event \"price\"",
                "sse expect \"feed\" event \"price\" text \"x\""}) {
            String kind = src.substring(0, src.indexOf(' '));
            StreamStepSpec s = StreamStepSpec.parse(kind, src.substring(kind.length() + 1));
            assertThat(s.toCmd()).isEqualTo(src);
        }
    }
}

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

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Δ166: the text/event-stream parser (WHATWG rules, bounded). */
class SseParserTest {

    private static List<Inbox.Message> parse(String s, int maxLine) throws Exception {
        List<Inbox.Message> out = new ArrayList<Inbox.Message>();
        new SseParser().readAll(new StringReader(s), maxLine, out::add);
        return out;
    }

    @Test
    void eventsDataIdsCommentsAndLineEndings() throws Exception {
        List<Inbox.Message> ms = parse(": hi\n\nevent: price\r\ndata: {\"a\":1,\r\ndata:\"b\":2}\r\nid: 7\r\n\r\ndata: x\rdata: y\r\r", 1000);
        assertThat(ms).hasSize(2);
        assertThat(ms.get(0).event).isEqualTo("price");
        assertThat(ms.get(0).data).isEqualTo("{\"a\":1,\n\"b\":2}");
        assertThat(ms.get(0).id).isEqualTo("7");
        assertThat(ms.get(1).event).isEqualTo("message");
        assertThat(ms.get(1).data).isEqualTo("x\ny");
        assertThat(ms.get(1).id).isEqualTo("7");   // the last event id carries over
    }

    @Test
    void edgeFields() throws Exception {
        // no data → nothing dispatched; a bare "data" field is an empty line of data; one leading space only is dropped
        List<Inbox.Message> ms = parse("event: lonely\n\ndata\ndata:  two\n\nretry: 3000\nfoo: bar\ndata:z\n\ndata: tail-without-blank-line", 1000);
        assertThat(ms).hasSize(2);
        assertThat(ms.get(0).data).isEqualTo("\n two");
        assertThat(ms.get(0).event).isEqualTo("message");   // the type reset after the empty dispatch
        assertThat(ms.get(1).data).isEqualTo("z");
        SseParser p = new SseParser();
        p.line("retry: 3000");
        p.line("retry: x1");
        assertThat(p.retry()).isEqualTo(3000L);
    }

    @Test
    void aLeadingByteOrderMarkIsIgnored() throws Exception {
        List<Inbox.Message> ms = parse("\uFEFFevent: price\ndata: 1\n\n", 1000);
        assertThat(ms.get(0).event).isEqualTo("price");
    }

    @Test
    void linesAndDataAreBounded() throws Exception {
        StringBuilder big = new StringBuilder("data: ");
        for (int i = 0; i < 5000; i++) big.append('x');
        List<Inbox.Message> ms = parse(big + "\n\n", 100);
        assertThat(ms.get(0).data).hasSize(94);   // 100 chars of line minus "data: "
        SseParser p = new SseParser(10);
        p.line("data: 0123456789abc");
        p.line("data: more");
        assertThat(p.line("").data).isEqualTo("0123456789");
    }
}

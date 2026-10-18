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

import com.gatf.protocol.ws.StreamStepSpec;

/**
 * Δ166: {@code ws connect|send|expect|close|expectclose …}: WebSocket steps, see {@link StreamStepSpec} for the
 * grammar and {@link com.gatf.protocol.ws.StreamSteps} for the run time.
 */
public class WsCommand extends Command {

    final StreamStepSpec spec;

    WsCommand(String val, Object[] cmdDetails, CommandState state) {
        super(cmdDetails, state);
        StreamStepSpec s = null;
        try {
            s = StreamStepSpec.parse("ws", val, WsCommand::runTimeValue);
        } catch (IllegalArgumentException e) {
            throwParseError(cmdDetails, e);
        }
        spec = s;
    }

    String toCmd() {
        return spec.toCmd();
    }

    String javacode() {
        return javacode(spec);
    }

    /** {@code __traceAction__("ws", StreamSteps.run(__streamOwner__(), kind, verb, new String[]{key, evaluate(value), …}))}. */
    static String javacode(StreamStepSpec spec) {
        StringBuilder b = new StringBuilder("__traceAction__(\"").append(spec.kind).append("\", com.gatf.protocol.ws.StreamSteps.run(__streamOwner__(), \"")
                .append(spec.kind).append("\", \"").append(spec.verb).append("\", new String[]{");
        java.util.List<String> p = spec.toPairs();
        for (int i = 0; i < p.size(); i += 2) {
            if (i > 0) b.append(", ");
            b.append('"').append(p.get(i)).append("\", evaluate(\"").append(esc(p.get(i + 1))).append("\")");
        }
        return b.append("}));\n").toString();
    }

    /** The string a value becomes at run time: {@code esc()} into a Java literal, then read back as Java does. */
    static String runTimeValue(String raw) {
        String j = esc(raw);
        StringBuilder b = new StringBuilder(j.length());
        for (int i = 0; i < j.length(); i++) {
            char c = j.charAt(i);
            if (c != '\\' || i + 1 >= j.length()) {
                b.append(c);
                continue;
            }
            char d = j.charAt(++i);
            switch (d) {
            case 'n': b.append('\n'); break;
            case 't': b.append('\t'); break;
            case 'b': b.append('\b'); break;
            case 'r': b.append('\r'); break;
            case 'f': b.append('\f'); break;
            default: b.append(d); break;
            }
        }
        return b.toString();
    }

    public static String[] toSampleSelCmd() {
        return new String[] {
            "WebSocket steps: connect, send a message, expect a reply (json / regex / text) within a timeout, close",
            "\tws connect {name} {ws://, wss://, http:// or https:// url} [protocol {subprotocol}]... [header \"{Name}: {value}\"]... [timeout {ms}] [max {messages kept}]",
            "\tws send {name} {text}",
            "\tws expect {name} [json|regex|text] {pattern} [within {ms}]",
            "\tws close {name} [{code} [{reason}]]",
            "\tws expectclose {name} [{code}] [within {ms}]",
            "Examples :-",
            "\tws connect chat \"ws://localhost:8080/chat\" protocol chat.v1 header \"Authorization: Bearer ${token}\"",
            "\tws send chat '{\"type\":\"join\",\"room\":\"lobby\"}'",
            "\tws expect chat json '{\"type\":\"joined\"}' within 5000",
            "\tws send chat \"hello\"",
            "\tws expect chat regex \"echo: hel+o\" within 2000",
            "\tws close chat 1000 \"done\"",
            "\tws expectclose chat 4001 within 3000",
        };
    }
    /** Δ207: parse factory for `ws` (Δ166 WebSocket steps) (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new WsCommand(state.unsanitize(cmd.substring(3).trim()), cmdDetails, state);
    }
}

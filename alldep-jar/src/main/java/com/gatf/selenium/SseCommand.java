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
 * Δ166: {@code sse subscribe|expect|close …}: server-sent events steps, see {@link StreamStepSpec} for the grammar.
 */
public class SseCommand extends Command {

    final StreamStepSpec spec;

    SseCommand(String val, Object[] cmdDetails, CommandState state) {
        super(cmdDetails, state);
        StreamStepSpec s = null;
        try {
            s = StreamStepSpec.parse("sse", val, WsCommand::runTimeValue);
        } catch (IllegalArgumentException e) {
            throwParseError(cmdDetails, e);
        }
        spec = s;
    }

    String toCmd() {
        return spec.toCmd();
    }

    String javacode() {
        return WsCommand.javacode(spec);
    }

    public static String[] toSampleSelCmd() {
        return new String[] {
            "Server-sent events steps: subscribe (optionally to some event types), expect an event within a timeout, close",
            "\tsse subscribe {name} {http:// or https:// url} [event {type}]... [header \"{Name}: {value}\"]... [timeout {ms}] [max {events kept}]",
            "\tsse expect {name} [event {type}] [json|regex|text] {pattern} [within {ms}]",
            "\tsse close {name}",
            "Examples :-",
            "\tsse subscribe feed \"http://localhost:8080/events\" event price event status",
            "\tsse expect feed event price json '{\"symbol\":\"ACME\"}' within 5000",
            "\tsse expect feed text \"ready\"",
            "\tsse close feed",
        };
    }
    /** Δ207: parse factory for `sse` (Δ166 server-sent events steps) (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new SseCommand(state.unsanitize(cmd.substring(4).trim()), cmdDetails, state);
    }
}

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

/**
 * Δ166: a WebSocket / SSE step failed (connect, send, expect, close). The message is the one-line summary followed by
 * the connection's transcript, so the report, the trace and the console all show what was exchanged.
 */
public class StreamExpectationError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String summary;
    private final String transcript;

    public StreamExpectationError(String summary, Transcript transcript) {
        this(summary, transcript, null);
    }

    public StreamExpectationError(String summary, Transcript transcript, Throwable cause) {
        super(summary + (transcript == null ? "" : "\n" + transcript.render()), cause);
        this.summary = summary;
        this.transcript = transcript == null ? "" : transcript.render();
    }

    public String summary() {
        return summary;
    }

    public String transcript() {
        return transcript;
    }
}

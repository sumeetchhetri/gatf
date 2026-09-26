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

import java.net.http.HttpClient;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Δ166: runs an API case's {@link StreamSpec} against one URL. Pure apart from the connection: it returns an
 * {@link Outcome} and never throws for a step failure.
 */
public final class StreamScript {

    /** What happened. {@code error} is null on success; {@code transcript} is always set. */
    public static final class Outcome {
        public final boolean ok;
        public final String error;
        public final String errorDetail;
        public final String transcript;
        public final int statusCode;

        Outcome(boolean ok, String error, String errorDetail, String transcript, int statusCode) {
            this.ok = ok;
            this.error = error;
            this.errorDetail = errorDetail;
            this.transcript = transcript;
            this.statusCode = statusCode;
        }
    }

    private StreamScript() {
    }

    /** An outcome that failed before connecting. */
    static Outcome failed(String error) {
        return new Outcome(false, error, null, "", 0);
    }

    /**
     * @param templater applied to every step value holding a {@code $} (the case's workflow variables)
     */
    public static Outcome execute(HttpClient client, String url, List<String[]> headers, StreamSpec spec, String caseName,
            UnaryOperator<String> templater) {
        String kind;
        try {
            spec.validate();
            kind = spec.kind();
        } catch (IllegalArgumentException e) {
            return new Outcome(false, "invalid stream block: " + e.getMessage(), null, "", 0);
        }
        String name = caseName == null || caseName.isEmpty() ? kind : caseName;
        long timeout = spec.getTimeoutMs() == null ? StreamConnection.DEFAULT_TIMEOUT_MS : spec.getTimeoutMs();
        int max = spec.getMaxMessages() == null ? Inbox.DEFAULT_CAPACITY : spec.getMaxMessages();
        StreamConnection c;
        try {
            c = StreamConnection.open(client, kind, name, url, headers, spec.getProtocols(), spec.getEvents(), timeout, max);
        } catch (StreamExpectationError e) {
            return new Outcome(false, e.summary(), e.getMessage(), e.transcript(), 0);
        }
        int status = "ws".equals(kind) ? 101 : 200;
        boolean closed = false;
        try {
            for (StreamStep s : spec.getSteps()) {
                long within = s.getWithin() == null ? StreamConnection.DEFAULT_TIMEOUT_MS : s.getWithin();
                if (s.getSend() != null) {
                    c.send(tmpl(templater, s.getSend(), c.transcript()), timeout);
                } else if (s.getExpect() != null) {
                    MessageMatcher m;
                    try {
                        m = MessageMatcher.of(s.getMatch(), tmpl(templater, s.getExpect(), c.transcript()));
                    } catch (IllegalArgumentException e) {
                        throw new StreamExpectationError(kind + " expect " + name + ": " + e.getMessage(), c.transcript());
                    }
                    c.expect(m, s.getEvent() == null ? null : tmpl(templater, s.getEvent(), c.transcript()), within);
                } else if (s.getClose() != null) {
                    c.close(s.getClose(), s.getReason() == null ? null : tmpl(templater, s.getReason(), c.transcript()), timeout);
                    closed = true;
                } else {
                    c.expectClose(s.getExpectClose() == 0 ? null : s.getExpectClose(), within);
                    closed = true;
                }
            }
            if (!closed) c.close(null, null, Math.min(timeout, 2000L));
            return new Outcome(true, null, null, c.transcript().render(), status);
        } catch (StreamExpectationError e) {
            c.abort();
            return new Outcome(false, e.summary(), e.getMessage(), c.transcript().render(), status);
        } catch (RuntimeException | Error e) {
            c.abort();   // never leak the connection, not even on an Error
            if (e instanceof Error) throw (Error) e;
            return new Outcome(false, kind + " " + name + ": " + e, null, c.transcript().render(), status);
        }
    }

    private static String tmpl(UnaryOperator<String> t, String v, Transcript tr) {
        if (t == null || v == null || v.indexOf('$') < 0) return v;
        String r = t.apply(v);
        // GATF's evaluateTemplate returns "" when the case has no variables, or when Velocity fails: keep the text then
        if (r == null || (r.isEmpty() && !v.isEmpty())) {
            if (StreamStepSpec.dyn(v)) tr.info("variables not resolved, value used as written: " + v);
            return v;
        }
        return r;
    }
}

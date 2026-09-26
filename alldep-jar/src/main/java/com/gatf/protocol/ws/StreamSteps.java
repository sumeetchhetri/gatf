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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * Δ166: run time of the seleasy {@code ws} and {@code sse} steps. Generated code calls
 * {@link #run(Object, String, String, String[])} with the script session as owner; the open connections live per
 * owner (at most {@link #MAX_CONNECTIONS} each) and {@link #closeAll(Object)} drops them when the script ends.
 */
public final class StreamSteps {

    public static final int MAX_CONNECTIONS = 32;

    private static final Map<Object, Map<String, StreamConnection>> OPEN = new WeakHashMap<Object, Map<String, StreamConnection>>();

    /** The HTTP client the steps use: GATF's shared client (its TLS trust settings), else a plain JDK client. */
    static volatile Supplier<HttpClient> client = StreamSteps::defaultClient;

    private static volatile HttpClient fallback;

    private StreamSteps() {
    }

    private static HttpClient defaultClient() {
        try {
            return (HttpClient) Class.forName("com.gatf.executor.executor.TestCaseExecutorUtil").getMethod("getClient").invoke(null);
        } catch (Throwable t) {
            HttpClient c = fallback;
            if (c == null) {
                synchronized (StreamSteps.class) {
                    if (fallback == null) fallback = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
                    c = fallback;
                }
            }
            return c;
        }
    }

    /** For tests and embedders: the client the steps use ({@code null} restores the default). */
    public static void useClient(Supplier<HttpClient> c) {
        client = c == null ? StreamSteps::defaultClient : c;
    }

    /**
     * Run one step. {@code kv} holds the evaluated key/value pairs from {@link StreamStepSpec#toPairs()}. Returns a
     * one-line description for the trace; throws {@link StreamExpectationError} (with the transcript) on failure.
     */
    public static String run(Object owner, String kind, String verb, String[] kv) {
        StreamStepSpec s;
        try {
            s = StreamStepSpec.fromPairs(kind, verb, kv);
        } catch (IllegalArgumentException e) {
            throw new StreamExpectationError(e.getMessage(), null);
        }
        switch (verb) {
        case "connect":
        case "subscribe": {
            StreamConnection c = StreamConnection.open(client.get(), kind, s.name, s.url, s.headerPairs(), s.protocols,
                    s.events, s.timeoutMs(), s.maxMessages());
            put(owner, c);
            return kind + " " + verb + " " + s.name + " " + SecretMask.url(s.url);
        }
        case "send": {
            StreamConnection c = get(owner, kind, s.name, verb);
            c.send(s.text, s.timeoutMs());
            return "ws send " + s.name + " " + abbrev(SecretMask.text(s.text));
        }
        case "expect": {
            StreamConnection c = get(owner, kind, s.name, verb);
            MessageMatcher m = MessageMatcher.of(s.mode, s.pattern);
            Inbox.Message msg = c.expect(m, s.event, s.withinMs());
            return kind + " expect " + s.name + (msg.event == null ? "" : " [" + msg.event + "]") + " " + abbrev(SecretMask.text(msg.data));
        }
        case "close": {
            StreamConnection c = remove(owner, kind, s.name);
            c.close(s.codeValue(), s.reason, s.timeoutMs());
            return kind + " close " + s.name + " (" + c.inbox().state() + ")";
        }
        case "expectclose": {
            StreamConnection c = get(owner, kind, s.name, verb);
            try {
                c.expectClose(s.codeValue(), s.withinMs());
            } finally {
                if (c.inbox().isEnded()) remove(owner, kind, s.name);
            }
            return "ws expectclose " + s.name + " (" + c.inbox().state() + ")";
        }
        default:
            throw new StreamExpectationError(kind + ": unknown verb " + verb, null);
        }
    }

    /** The transcript of an open connection, or null. */
    public static String transcript(Object owner, String kind, String name) {
        synchronized (OPEN) {
            Map<String, StreamConnection> m = OPEN.get(owner);
            StreamConnection c = m == null ? null : m.get(key(kind, name));
            return c == null ? null : c.transcript().render();
        }
    }

    /** Names (kind name) of the owner's open connections. */
    public static List<String> open(Object owner) {
        synchronized (OPEN) {
            Map<String, StreamConnection> m = OPEN.get(owner);
            return m == null ? Collections.<String>emptyList() : new ArrayList<String>(m.keySet());
        }
    }

    /** Drop every connection the owner still has open (script end). Never throws. */
    public static void closeAll(Object owner) {
        List<StreamConnection> cs;
        synchronized (OPEN) {
            Map<String, StreamConnection> m = OPEN.remove(owner);
            if (m == null) return;
            cs = new ArrayList<StreamConnection>(m.values());
        }
        for (StreamConnection c : cs) {
            try {
                c.abort();
            } catch (Throwable t) {
                // script end: never fail here
            }
        }
    }

    private static String key(String kind, String name) {
        return kind + " " + name;
    }

    private static void put(Object owner, StreamConnection c) {
        StreamConnection old;
        synchronized (OPEN) {
            Map<String, StreamConnection> m = OPEN.get(owner);
            if (m == null) OPEN.put(owner, m = new LinkedHashMap<String, StreamConnection>());
            old = m.get(key(c.kind(), c.name()));
            if (old == null && m.size() >= MAX_CONNECTIONS) {
                c.abort();
                throw new StreamExpectationError(c.kind() + " " + c.name() + ": more than " + MAX_CONNECTIONS
                        + " open connections in one script (close some first)", c.transcript());
            }
            m.put(key(c.kind(), c.name()), c);
        }
        if (old != null) old.abort();   // re-connecting a name replaces the old connection
    }

    private static StreamConnection get(Object owner, String kind, String name, String verb) {
        synchronized (OPEN) {
            Map<String, StreamConnection> m = OPEN.get(owner);
            StreamConnection c = m == null ? null : m.get(key(kind, name));
            if (c == null) throw new StreamExpectationError(kind + " " + verb + " " + name + ": no open " + kind + " connection named '"
                    + name + "' (" + ("ws".equals(kind) ? "ws connect" : "sse subscribe") + " it first)", null);
            return c;
        }
    }

    private static StreamConnection remove(Object owner, String kind, String name) {
        synchronized (OPEN) {
            Map<String, StreamConnection> m = OPEN.get(owner);
            StreamConnection c = m == null ? null : m.remove(key(kind, name));
            if (c == null) throw new StreamExpectationError(kind + " close " + name + ": no open " + kind + " connection named '" + name + "'", null);
            return c;
        }
    }

    static String abbrev(String s) {
        String t = s == null ? "" : s.replace("\r", "\\r").replace("\n", "\\n");
        return t.length() <= 200 ? t : t.substring(0, 200) + "…";
    }
}

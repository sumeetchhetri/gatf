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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Δ166: the parsed form of one {@code ws …} / {@code sse …} seleasy step. Pure: no I/O.
 *
 * <pre>
 * ws connect NAME URL [protocol P]… [header "Name: value"]… [timeout MS] [max N]
 * ws send NAME TEXT
 * ws expect NAME [json|regex|text] PATTERN [within MS]
 * ws close NAME [CODE [REASON]]
 * ws expectclose NAME [CODE] [within MS]
 * sse subscribe NAME URL [event TYPE]… [header "Name: value"]… [timeout MS] [max N]
 * sse expect NAME [event TYPE] [json|regex|text] PATTERN [within MS]
 * sse close NAME
 * </pre>
 *
 * Option words and match modes count only unquoted. Values may be quoted ("…" with \" inside, or '…') and may use
 * {@code $variables}; then their checks wait until run time. Codegen passes every value as a separate evaluated
 * string ({@link #toPairs()}), so a variable can never change the step's structure.
 */
public final class StreamStepSpec {

    public static final int MAX_MESSAGES_LIMIT = 100_000;
    public static final long MAX_WAIT_MS = 3_600_000L;

    /** One source token: its raw text (quotes removed, escapes kept) and whether it was quoted. */
    public static final class Token {
        public final String text;
        public final boolean quoted;

        public Token(String text, boolean quoted) {
            this.text = text;
            this.quoted = quoted;
        }

        boolean word(String w) {
            return !quoted && text.equalsIgnoreCase(w);
        }
    }

    public String kind;
    public String verb;
    public String name;
    public String url;
    public String text;
    public String mode;
    public String pattern;
    public String event;
    public final List<String> events = new ArrayList<String>();
    public final List<String> headers = new ArrayList<String>();
    public final List<String> protocols = new ArrayList<String>();
    public String timeout;
    public String max;
    public String within;
    public String code;
    public String reason;

    /** Turns a raw source value into the value the run time will see (codegen escaping); identity-ish by default. */
    private transient java.util.function.UnaryOperator<String> runTime = StreamStepSpec::unescape;

    private static final java.util.regex.Pattern VAR = java.util.regex.Pattern.compile("\\$!?\\{?[A-Za-z_]");

    /** Split a step's argument text into tokens. */
    public static List<Token> tokenize(String s) {
        List<Token> out = new ArrayList<Token>();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '"' || c == '\'') {
                StringBuilder b = new StringBuilder();
                int j = i + 1;
                boolean closed = false;
                while (j < n) {
                    char d = s.charAt(j);
                    if (c == '"' && d == '\\' && j + 1 < n) {
                        b.append(d).append(s.charAt(j + 1));
                        j += 2;
                        continue;
                    }
                    if (d == c) {
                        closed = true;
                        break;
                    }
                    b.append(d);
                    j++;
                }
                if (!closed) throw new IllegalArgumentException("unbalanced quote " + c);
                out.add(new Token(b.toString(), true));
                i = j + 1;
            } else {
                int j = i;
                while (j < n && !Character.isWhitespace(s.charAt(j))) j++;
                out.add(new Token(s.substring(i, j), false));
                i = j;
            }
        }
        return out;
    }

    /** Parse and check {@code ws|sse <args>}; {@code kind} is "ws" or "sse". */
    public static StreamStepSpec parse(String kind, String args) {
        return parse(kind, args, null);
    }

    /**
     * As {@link #parse(String, String)}; {@code runTime} maps a raw source value to the string the generated code
     * will hand over at run time (seleasy's escaping), so parse-time checks see what the run time will see.
     */
    public static StreamStepSpec parse(String kind, String args, java.util.function.UnaryOperator<String> runTime) {
        List<Token> t = tokenize(args == null ? "" : args);
        StreamStepSpec s = new StreamStepSpec();
        if (runTime != null) s.runTime = runTime;
        s.kind = kind;
        if (t.isEmpty() || t.get(0).quoted) throw new IllegalArgumentException(kind + ": missing verb (" + verbs(kind) + ")");
        s.verb = t.get(0).text.toLowerCase(Locale.ROOT);
        if ("sse".equals(kind) && "connect".equals(s.verb)) s.verb = "subscribe";
        if (!verbList(kind).contains(s.verb)) throw new IllegalArgumentException(kind + ": unknown verb '" + t.get(0).text + "' (" + verbs(kind) + ")");
        if (t.size() < 2) throw new IllegalArgumentException(kind + " " + s.verb + ": missing connection name");
        s.name = t.get(1).text;
        int i = 2;
        switch (s.verb) {
        case "connect":
        case "subscribe":
            if (i >= t.size()) throw new IllegalArgumentException(kind + " " + s.verb + ": missing URL");
            s.url = t.get(i++).text;
            while (i < t.size()) {
                Token o = t.get(i);
                if (i + 1 >= t.size()) throw new IllegalArgumentException(kind + " " + s.verb + ": '" + o.text + "' needs a value");
                String v = t.get(i + 1).text;
                if ("ws".equals(kind) && o.word("protocol")) s.protocols.add(v);
                else if ("sse".equals(kind) && o.word("event")) s.events.add(v);
                else if (o.word("header")) s.headers.add(v);
                else if (o.word("timeout")) s.timeout = v;
                else if (o.word("max")) s.max = v;
                else throw new IllegalArgumentException(kind + " " + s.verb + ": unknown option '" + o.text + "'");
                i += 2;
            }
            break;
        case "send":
            if (i >= t.size()) throw new IllegalArgumentException("ws send: missing message text");
            s.text = t.get(i++).text;
            if (i < t.size()) throw new IllegalArgumentException("ws send: unexpected '" + t.get(i).text + "' (quote the message)");
            break;
        case "expect":
            if ("sse".equals(kind) && i + 1 < t.size() && t.get(i).word("event")) {
                s.event = t.get(i + 1).text;
                i += 2;
            }
            if (i + 1 < t.size() && (t.get(i).word("json") || t.get(i).word("regex") || t.get(i).word("text"))) {
                s.mode = t.get(i).text.toLowerCase(Locale.ROOT);
                i++;
            }
            if (i >= t.size()) throw new IllegalArgumentException(kind + " expect: missing pattern");
            s.pattern = t.get(i++).text;
            i = within(s, t, i);
            break;
        case "close":
            if ("ws".equals(kind)) {
                if (i < t.size()) s.code = t.get(i++).text;
                if (i < t.size()) s.reason = t.get(i++).text;
            }
            break;
        case "expectclose":
            if (i < t.size() && !t.get(i).word("within")) s.code = t.get(i++).text;
            i = within(s, t, i);
            break;
        default:
            break;
        }
        if (i < t.size()) throw new IllegalArgumentException(kind + " " + s.verb + ": unexpected '" + t.get(i).text + "'");
        s.validate(true);
        return s;
    }

    private static int within(StreamStepSpec s, List<Token> t, int i) {
        if (i < t.size() && t.get(i).word("within")) {
            if (i + 1 >= t.size()) throw new IllegalArgumentException(s.kind + " " + s.verb + ": 'within' needs milliseconds");
            s.within = t.get(i + 1).text;
            return i + 2;
        }
        return i;
    }

    private static List<String> verbList(String kind) {
        return "ws".equals(kind) ? java.util.Arrays.asList("connect", "send", "expect", "close", "expectclose")
                : java.util.Arrays.asList("subscribe", "expect", "close");
    }

    private static String verbs(String kind) {
        return String.join("|", verbList(kind));
    }

    /** True when the value refers to a variable ({@code $x}, {@code ${x}}, {@code $!x}); a bare {@code $} is text. */
    static boolean dyn(String v) {
        return v != null && VAR.matcher(v).find();
    }

    /** Value as the runtime will see it for a quoted source token ({@code \"} → {@code "}). */
    static String unescape(String v) {
        return v == null ? null : v.replace("\\\"", "\"");
    }

    /**
     * Check the values. With {@code source} true (parse time) values holding {@code $} are skipped; at run time
     * every value is checked.
     */
    public void validate(boolean source) {
        String w = kind + " " + verb;
        if (name == null || (!(source && dyn(name)) && !name.matches("[A-Za-z0-9_.-]{1,64}"))) {
            throw new IllegalArgumentException(w + ": connection name must be 1-64 of A-Z a-z 0-9 _ . - (" + name + ")");
        }
        if (url != null && !(source && dyn(url))) {
            String l = (source ? runTime.apply(url) : url).trim().toLowerCase(Locale.ROOT);
            boolean ok = "ws".equals(kind) ? l.matches("(wss?|https?)://.+") : l.matches("https?://.+");
            if (!ok) throw new IllegalArgumentException(w + ": URL must start with " + ("ws".equals(kind) ? "ws://, wss://, http:// or https://" : "http:// or https://"));
        }
        for (String h : headers) {
            if (source && dyn(h)) continue;
            int c = h.indexOf(':');
            if (c <= 0 || h.substring(0, c).trim().isEmpty()) throw new IllegalArgumentException(w + ": header must be \"Name: value\"");
        }
        if (pattern != null && !(source && dyn(pattern))) {
            MessageMatcher.of(mode, source ? runTime.apply(pattern) : pattern);
        }
        num(w, "timeout", timeout, 1, MAX_WAIT_MS, source);
        num(w, "within", within, 0, MAX_WAIT_MS, source);
        num(w, "max", max, 1, MAX_MESSAGES_LIMIT, source);
        if (code != null && !(source && dyn(code))) {
            long c = num(w, "close code", code, 1000, 4999, source);
            if ("close".equals(verb) && c != 1000 && c < 3000) {
                throw new IllegalArgumentException(w + ": a client may only send close code 1000 or 3000-4999");
            }
        }
    }

    private static long num(String w, String what, String v, long min, long maxV, boolean source) {
        if (v == null || (source && dyn(v))) return -1;
        long n;
        try {
            n = Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(w + ": " + what + " must be a number (" + v + ")");
        }
        if (n < min || n > maxV) throw new IllegalArgumentException(w + ": " + what + " must be " + min + ".." + maxV);
        return n;
    }

    /** Key/value pairs for codegen and {@link #fromPairs}; repeatable keys repeat. Values are the raw source text. */
    public List<String> toPairs() {
        List<String> p = new ArrayList<String>();
        pair(p, "name", name);
        pair(p, "url", url);
        pair(p, "text", text);
        pair(p, "event", event);
        pair(p, "mode", mode);
        pair(p, "pattern", pattern);
        for (String e : events) pair(p, "events", e);
        for (String h : headers) pair(p, "header", h);
        for (String pr : protocols) pair(p, "protocol", pr);
        pair(p, "timeout", timeout);
        pair(p, "max", max);
        pair(p, "within", within);
        pair(p, "code", code);
        pair(p, "reason", reason);
        return p;
    }

    private static void pair(List<String> p, String k, String v) {
        if (v != null) {
            p.add(k);
            p.add(v);
        }
    }

    /** Rebuild a step from evaluated key/value pairs at run time, and check it. */
    public static StreamStepSpec fromPairs(String kind, String verb, String[] kv) {
        if (kv == null || kv.length % 2 != 0) throw new IllegalArgumentException(kind + " " + verb + ": bad arguments");
        StreamStepSpec s = new StreamStepSpec();
        s.kind = kind;
        s.verb = verb;
        for (int i = 0; i < kv.length; i += 2) {
            String k = kv[i], v = kv[i + 1];
            switch (k) {
            case "name": s.name = v; break;
            case "url": s.url = v; break;
            case "text": s.text = v; break;
            case "event": s.event = v; break;
            case "mode": s.mode = v; break;
            case "pattern": s.pattern = v; break;
            case "events": s.events.add(v); break;
            case "header": s.headers.add(v); break;
            case "protocol": s.protocols.add(v); break;
            case "timeout": s.timeout = v; break;
            case "max": s.max = v; break;
            case "within": s.within = v; break;
            case "code": s.code = v; break;
            case "reason": s.reason = v; break;
            default: throw new IllegalArgumentException(kind + " " + verb + ": unknown argument " + k);
            }
        }
        s.validate(false);
        return s;
    }

    /** Headers as {@code [name, value]} pairs (run time). */
    public List<String[]> headerPairs() {
        if (headers.isEmpty()) return Collections.emptyList();
        List<String[]> out = new ArrayList<String[]>();
        for (String h : headers) {
            int c = h.indexOf(':');
            out.add(new String[] {h.substring(0, c).trim(), h.substring(c + 1).trim()});
        }
        return out;
    }

    public long timeoutMs() {
        return timeout == null ? StreamConnection.DEFAULT_TIMEOUT_MS : Long.parseLong(timeout.trim());
    }

    public long withinMs() {
        return within == null ? StreamConnection.DEFAULT_TIMEOUT_MS : Long.parseLong(within.trim());
    }

    public int maxMessages() {
        return max == null ? Inbox.DEFAULT_CAPACITY : Integer.parseInt(max.trim());
    }

    public Integer codeValue() {
        return code == null ? null : Integer.valueOf(code.trim());
    }

    /** The step back as seleasy source. */
    public String toCmd() {
        StringBuilder b = new StringBuilder(kind).append(' ').append(verb).append(' ').append(q(name));
        if (url != null) b.append(' ').append(q(url));
        for (String p : protocols) b.append(" protocol ").append(q(p));
        for (String e : events) b.append(" event ").append(q(e));
        for (String h : headers) b.append(" header ").append(q(h));
        if (timeout != null) b.append(" timeout ").append(timeout);
        if (max != null) b.append(" max ").append(max);
        if (text != null) b.append(' ').append(q(text));
        if (event != null) b.append(" event ").append(q(event));
        if (mode != null) b.append(' ').append(mode);
        if (pattern != null) b.append(' ').append(q(pattern));
        if (code != null) b.append(' ').append(code);
        if (reason != null) b.append(' ').append(q(reason));
        if (within != null) b.append(" within ").append(within);
        return b.toString();
    }

    private static String q(String v) {
        return v.indexOf('"') >= 0 && v.indexOf('\'') < 0 && v.indexOf("\\\"") < 0 ? "'" + v + "'" : "\"" + v + "\"";
    }
}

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
package com.gatf.secret;

import java.io.PrintStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Δ174: the one global redactor. Every resolved secret value is {@link #register registered} here, and every writer
 * (reports, traces, logs, the run console, MCP replies) passes its text through {@link #mask} / {@link #maskJson}.
 * <p>
 * A registered value is masked whole and, when it is at least {@link #SLICE} characters long, every
 * {@code SLICE}-character slice of it is masked too, so a truncated or partially echoed value cannot leak (the
 * {@code AiSecret} rule). Each run of masked characters collapses to one {@code ***}.
 * <p>
 * The static API ({@code register}, {@code mask}) is stable: other cards call it.
 * With nothing registered every method returns its input unchanged, so a run without secret refs behaves as before.
 */
public final class Redactor {

    /** The replacement for one run of masked characters (as {@code AiSecret}). */
    public static final String MASK = "***";
    /** Slices of at least this many characters are masked too (as {@code AiSecret.SLICE}). */
    public static final int SLICE = 12;
    /** Values shorter than this are not registered: masking them would garble unrelated text. */
    public static final int MIN_LENGTH = 4;

    /** Immutable snapshot, swapped on register. */
    private static final class Table {
        final List<String> plain;   // whole values + variants for plain text
        final List<String> json;    // whole values + variants safe to replace inside JSON text
        final List<String> plainSlices;
        final List<String> jsonSlices;
        private volatile List<List<String>> latin1;
        Table(List<String> plain, List<String> json, List<String> plainSlices, List<String> jsonSlices) {
            this.plain = plain; this.json = json; this.plainSlices = plainSlices; this.jsonSlices = jsonSlices;
        }
        /** 0 plain, 1 json, 2 plain slices, 3 json slices; as ISO-8859-1 views of their UTF-8 bytes. */
        List<String> latin1(int k) {
            List<List<String>> l = latin1;
            if (l == null) latin1 = l = List.of(Redactor.latin1(plain), Redactor.latin1(json), Redactor.latin1(plainSlices), Redactor.latin1(jsonSlices));
            return l.get(k);
        }
    }

    private static final Table EMPTY = new Table(List.of(), List.of(), List.of(), List.of());
    private static final Set<String> VALUES = new LinkedHashSet<>();
    private static volatile Table table = EMPTY;
    private static volatile boolean tooShortSeen = false;
    private static final List<Runnable> ON_FIRST = new ArrayList<>();
    private static final Map<PrintStream, PrintStream> GUARDS = Collections.synchronizedMap(new IdentityHashMap<>());

    private Redactor() {}

    /**
     * Register a secret value so every later {@link #mask} hides it. Null, blank and multi-line-free duplicates are
     * ignored; values shorter than {@link #MIN_LENGTH} are refused (see {@link #tooShortSeen()}).
     *
     * @return true if the value is (now) masked
     */
    public static boolean register(String value) {
        if (value == null || value.isBlank()) return false;
        if (value.length() < MIN_LENGTH) { tooShortSeen = true; return false; }
        List<Runnable> first = null;
        synchronized (VALUES) {
            if (!VALUES.add(value)) return true;
            table = build(VALUES);
            if (VALUES.size() == 1 && !ON_FIRST.isEmpty()) first = new ArrayList<>(ON_FIRST);
        }
        if (first != null) for (Runnable r : first) { try { r.run(); } catch (Throwable ignored) { } }
        return true;
    }

    /** True once any value is registered. */
    public static boolean active() { return table != EMPTY; }

    /** True if a value was refused for being shorter than {@link #MIN_LENGTH}. */
    public static boolean tooShortSeen() { return tooShortSeen; }

    /** Run {@code r} when the first value is registered (or now, if one already is). Used to install log masking. */
    public static void onFirstRegister(Runnable r) {
        boolean now;
        synchronized (VALUES) {
            ON_FIRST.add(r);
            now = !VALUES.isEmpty();
        }
        if (now) r.run();
    }

    /** Mask every registered value (and its slices) in plain text: logs, console lines, HTML, XML. */
    public static String mask(String text) {
        Table t = table;
        if (t == EMPTY || text == null || text.isEmpty()) return text;
        return apply(text, t.plain, t.plainSlices, false);
    }

    /**
     * Mask inside JSON text without breaking it: matches are replaced only inside string values (never keys, numbers
     * or literals), so the result still parses and keeps its shape (HAR, NDJSON, report data, MCP replies). If any
     * form of a value would survive that (the text isn't JSON, or a value is used as a key or a number), the text is
     * masked as plain text instead: no leak takes priority over valid JSON.
     */
    public static String maskJson(String text) {
        Table t = table;
        if (t == EMPTY || text == null || text.isEmpty()) return text;
        return applyJson(text, t.json, t.jsonSlices, t.plain, t.plainSlices);
    }

    /**
     * Byte-safe mask: the bytes are read as ISO-8859-1 (one char per byte, lossless) and matched against the UTF-8
     * bytes of each value, so binary content survives untouched and UTF-8 text is masked.
     */
    public static byte[] maskBytes(byte[] bytes, boolean json) {
        Table t = table;
        if (t == EMPTY || bytes == null || bytes.length == 0) return bytes;
        String s = new String(bytes, StandardCharsets.ISO_8859_1);
        String m = json ? applyJson(s, t.latin1(1), t.latin1(3), t.latin1(0), t.latin1(2)) : apply(s, t.latin1(0), t.latin1(2), false);
        return m.equals(s) ? bytes : m.getBytes(StandardCharsets.ISO_8859_1);
    }

    /**
     * A stream that masks what is written to {@code ps}; {@code ps} itself while nothing is registered. The wrapper
     * buffers to the end of each line (or flush), so a value written in one print call is always masked whole.
     */
    public static PrintStream guard(PrintStream ps) {
        if (ps == null || !active() || ps instanceof MaskingPrintStream) return ps;
        return GUARDS.computeIfAbsent(ps, MaskingPrintStream::new);
    }

    /** Tests only: forget every value. */
    static void clear() {
        synchronized (VALUES) {
            VALUES.clear();
            table = EMPTY;
            tooShortSeen = false;
            GUARDS.clear();
        }
    }

    // ---- internals ----

    private static Table build(Set<String> values) {
        Set<String> plain = new LinkedHashSet<>(), json = new LinkedHashSet<>();
        Set<String> plainSlices = new LinkedHashSet<>(), jsonSlices = new LinkedHashSet<>();
        for (String v : values) {
            String ue = URLEncoder.encode(v, StandardCharsets.UTF_8);
            String ue20 = ue.replace("+", "%20");
            // the forms a value takes in GATF's outputs: raw, URL-encoded (query strings), HTML/XML-escaped (HTML
            // reports, JUnit XML), shell-quoted (the curl line) and JSON-escaped once or twice (JSON in a JSON string)
            String[] forms = { v, ue, ue20, html(v, "&#39;"), html(v, "&apos;"), html(v, "'"),
                    v.replace("'", "\\'"), v.replace("'", "'\\''"), jsonEscape(v), jsonEscape(jsonEscape(v)) };
            for (String f : forms) {
                plain.add(f);
                json.add(jsonEscape(f));
            }
            for (String form : new String[] { v, ue, ue20 }) {
                if (form.length() < SLICE) continue;
                for (int i = 0; i + SLICE <= form.length(); i++) {
                    String sl = form.substring(i, i + SLICE);
                    plainSlices.add(sl);
                    if (jsonSafe(sl)) jsonSlices.add(sl);
                }
            }
        }
        return new Table(longestFirst(plain), longestFirst(json), new ArrayList<>(plainSlices), new ArrayList<>(jsonSlices));
    }

    /** HTML/XML text escaping, with {@code apos} for the single quote. */
    static String html(String v, String apos) {
        return v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", apos);
    }

    private static List<String> longestFirst(Set<String> s) {
        List<String> l = new ArrayList<>(s);
        l.sort((a, b) -> b.length() - a.length());
        return Collections.unmodifiableList(l);
    }

    private static List<String> latin1(List<String> l) {
        List<String> out = new ArrayList<>(l.size());
        for (String s : l) out.add(new String(s.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1));
        return out;
    }

    /** No character that JSON escapes ({@code "}, {@code \}, controls): replacing it can never split an escape. */
    static boolean jsonSafe(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\' || c < 0x20) return false;
        }
        return true;
    }

    /** The form Jackson / {@code trace.Json} write a string in (non-ASCII kept as is). */
    static String jsonEscape(String v) {
        StringBuilder b = new StringBuilder(v.length() + 8);
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.toString();
    }

    private static String apply(String text, List<String> wholes, List<String> slices, boolean json) {
        boolean[] hit = null;
        for (String w : wholes) hit = mark(text, w, hit);
        for (String s : slices) hit = mark(text, s, hit);
        if (hit == null) return text;
        StringBuilder b = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            if (hit[i]) {
                b.append(MASK);
                while (i < text.length() && hit[i]) i++;
            } else {
                b.append(text.charAt(i++));
            }
        }
        return b.toString();
    }

    /** In JSON text, is the char at {@code at} the second half of an escape (odd run of backslashes before it)? */
    private static boolean escapedAt(String text, int at) {
        int n = 0;
        for (int i = at - 1; i >= 0 && text.charAt(i) == '\\'; i--) n++;
        return (n & 1) == 1;
    }

    /** Char classes of JSON text: outside any token, inside a string (key or value), inside a number/literal token. */
    static final byte OTHER = 0, STRING = 1, SCALAR = 2;

    /**
     * Classify JSON text. Works for a document, NDJSON lines and ISO-8859-1 views of UTF-8 bytes (UTF-8 multi-byte
     * sequences never contain {@code "} or {@code \\}). A raw newline ends a string, so a truncated NDJSON line can't
     * flip the next line. Structure and whitespace are OTHER; so is bare text that is not a JSON number or literal.
     */
    static byte[] classes(String t) {
        int n = t.length();
        byte[] c = new byte[n];
        int i = 0;
        while (i < n) {
            char ch = t.charAt(i);
            if (ch == '"') {
                int j = i + 1;
                while (j < n && t.charAt(j) != '"' && t.charAt(j) != '\n') j += t.charAt(j) == '\\' ? 2 : 1;
                for (int x = i + 1; x < Math.min(j, n); x++) c[x] = STRING;
                i = j + 1;
            } else if (Character.isLetterOrDigit(ch) || ch == '-' || ch == '+' || ch == '.') {
                int j = i;
                while (j < n && (Character.isLetterOrDigit(t.charAt(j)) || "-+.".indexOf(t.charAt(j)) >= 0)) j++;
                String tok = t.substring(i, j);
                if (SCALAR_TOKEN.matcher(tok).matches()) for (int x = i; x < j; x++) c[x] = SCALAR;
                i = j;
            } else {
                i++;
            }
        }
        return c;
    }

    private static final java.util.regex.Pattern SCALAR_TOKEN =
            java.util.regex.Pattern.compile("-?\\d+(\\.\\d+)?([eE][+-]?\\d+)?|true|false|null");

    /**
     * JSON-safe masking. A match inside a string (key or value) becomes {@code ***}; a number token that is the value
     * (signed or not), or holds a value of 6+ characters, becomes the string {@code "***"}; a shorter value inside a
     * number, and the literals true/false/null, are coincidences and stay. Any form of a value found in non-JSON text makes the whole text fall back to plain masking: no leak
     * takes priority over valid JSON.
     */
    private static String applyJson(String text, List<String> wholes, List<String> slices, List<String> plainWholes, List<String> plainSlices) {
        byte[] c = null;   // classified on the first match only
        boolean[] hit = null, quote = null;
        List<List<String>> lists = List.of(wholes, slices, plainWholes, plainSlices);
        for (int li = 0; li < lists.size(); li++) {
            for (String needle : lists.get(li)) {
                if (needle.isEmpty()) continue;
                int from = 0, at;
                while ((at = text.indexOf(needle, from)) >= 0) {
                    from = at + 1;
                    if (c == null) c = classes(text);
                    int e = at + needle.length() - 1;
                    boolean inString = true, inScalar = true;
                    for (int x = at; x <= e; x++) {
                        if (c[x] != STRING) inString = false;
                        if (c[x] != SCALAR) inScalar = false;
                    }
                    if (inString) {
                        // a raw form that JSON would have escaped can't sit in a real JSON string: this is not JSON
                        if (li >= 2 && !jsonSafe(needle) && !wholes.contains(needle)) return apply(text, plainWholes, plainSlices, false);
                        if (li >= 2 || escapedAt(text, at)) continue; // raw forms inside a string are covered by the escaped ones
                        if (hit == null) hit = new boolean[text.length()];
                        for (int x = at; x <= e; x++) hit[x] = true;
                    } else if (inScalar) {
                        // JSON literals (true/false/null) carry no secret; slices inside numbers are coincidences
                        if (li == 1 || li == 3 || Character.isLetter(text.charAt(at))) continue;
                        int ts = at, te = e;
                        while (ts > 0 && c[ts - 1] == SCALAR) ts--;
                        while (te + 1 < c.length && c[te + 1] == SCALAR) te++;
                        boolean whole = (at == ts || (at == ts + 1 && text.charAt(ts) == '-')) && e == te;
                        // the value itself (signed or not) or, for 6+ digits, inside a longer number: the token becomes "***";
                        // a short value inside a number (a PIN in 14821.5) is a coincidence
                        if (!whole && needle.length() < 6) continue;
                        if (hit == null) hit = new boolean[text.length()];
                        if (quote == null) quote = new boolean[text.length()];
                        for (int x = ts; x <= te; x++) hit[x] = true;
                        quote[ts] = true;
                    } else {
                        return apply(text, plainWholes, plainSlices, false);
                    }
                }
            }
        }
        if (hit == null) return text;
        StringBuilder b = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            if (hit[i]) {
                b.append(quote != null && quote[i] ? "\"" + MASK + "\"" : MASK);
                while (i < text.length() && hit[i]) i++;
            } else {
                b.append(text.charAt(i++));
            }
        }
        return b.toString();
    }

    private static boolean[] mark(String text, String needle, boolean[] hit) {
        if (needle.isEmpty()) return hit;
        int from = 0, at;
        while ((at = text.indexOf(needle, from)) >= 0) {
            if (hit == null) hit = new boolean[text.length()];
            for (int k = at; k < at + needle.length(); k++) hit[k] = true;
            from = at + 1;
        }
        return hit;
    }
}

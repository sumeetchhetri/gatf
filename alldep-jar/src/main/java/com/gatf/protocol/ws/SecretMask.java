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

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ166: masks secret-looking values before they reach a transcript, a report, a trace or a log.
 * <p>
 * Δ174b: {@link #text} (and so {@link #header} and {@link #redact}) and {@link #url} pass every value through the
 * global {@link com.gatf.secret.Redactor} first, so resolved {@code ${secret:…}} values are masked whatever their name;
 * the name rules below cover literal secrets.
 */
public final class SecretMask {

    public static final String MASK = "****";

    /** Header / query-parameter names: secret when they end in one of these words (or are exactly key / auth). */
    private static final Pattern SECRET_NAME = Pattern.compile(
            "(?i)(.*(authorization|auth|cookie|token|secret|password|passwd|pwd|key|credentials?|session([-_]?id)?|signature|sig|jwt))");

    /** JSON field names: secret when they contain one of these words. */
    private static final Pattern SECRET_FIELD = Pattern.compile(
            "(?i).*(token|secret|password|passwd|pwd|api[-_]?key|apikey|private[-_]?key|authorization|credential|jwt|cookie|session[-_]?id).*|key|auth|sig|signature");

    // "name" : at the start of a JSON value (bounded; the value itself is scanned by hand, never by a regex loop)
    private static final Pattern JSON_NAME = Pattern.compile("\"([A-Za-z0-9_.-]{1,64})\"[ \\t\\r\\n]{0,16}:[ \\t\\r\\n]{0,16}");

    // HTTP auth credentials in plain text (8+ chars): "Bearer abc.def.ghi", "Basic dXNlcjpwdw=="
    private static final Pattern AUTH_SCHEME = Pattern.compile("(?i)\\b(Bearer|Basic)(\\s+)[A-Za-z0-9._~+/=-]{8,}+");

    // name=value in a query string
    private static final Pattern QUERY_PARAM = Pattern.compile("([?&;]([^=&#;]{1,128})=)([^&#;]*+)");

    private SecretMask() {
    }

    /** True when a header, parameter or field with this name carries a secret. */
    public static boolean isSecretName(String name) {
        if (name == null) return false;
        String n = name.trim().toLowerCase(Locale.ROOT);
        return !n.isEmpty() && n.length() <= 128 && SECRET_NAME.matcher(n).matches();
    }

    static boolean isSecretField(String name) {
        return name != null && SECRET_FIELD.matcher(name).matches();
    }

    /** The header value as it may be shown: masked when the header name is secret-looking. */
    public static String header(String name, String value) {
        return isSecretName(name) ? MASK : text(value);
    }

    /** The URL with secret-looking query parameter values and any user-info masked. */
    public static String url(String url) {
        if (url == null) return null;
        String u = com.gatf.secret.Redactor.mask(url);   // Δ174b
        int scheme = u.indexOf("://");
        if (scheme > 0) {
            int hostStart = scheme + 3;
            int pathStart = indexOfAny(u, hostStart, '/', '?', '#');
            int at = u.lastIndexOf('@', pathStart < 0 ? u.length() - 1 : pathStart - 1);
            if (at >= hostStart) {
                u = u.substring(0, hostStart) + MASK + u.substring(at);
            }
        }
        Matcher m = QUERY_PARAM.matcher(u);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String repl = isSecretName(decodeLoose(m.group(2))) ? m.group(1) + MASK : m.group(0);
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Text with secrets masked: values of secret-looking JSON fields (strings, numbers, literals, even when the text is
     * cut off inside the value) and the credential after {@code Bearer} / {@code Basic}. Linear time.
     */
    public static String text(String text) {
        if (text == null || text.isEmpty()) return text;
        String t = com.gatf.secret.Redactor.mask(text);   // Δ174b
        if (t.indexOf('"') >= 0) t = jsonFields(t);
        Matcher a = AUTH_SCHEME.matcher(t);
        if (a.find()) {
            a.reset();
            StringBuilder sb = new StringBuilder();
            while (a.find()) a.appendReplacement(sb, Matcher.quoteReplacement(a.group(1) + a.group(2) + MASK));
            a.appendTail(sb);
            t = sb.toString();
        }
        return t;
    }

    /** Mask every value whose field name is secret-looking, together with every value that the JDK printed for one. */
    public static String redact(String text, java.util.Collection<String> secrets) {
        String t = text(text);
        if (t == null || secrets == null) return t;
        for (String s : secrets) {
            if (s != null && s.length() >= 3) t = t.replace(s, MASK);
        }
        return t;
    }

    private static String jsonFields(String t) {
        Matcher m = JSON_NAME.matcher(t);
        StringBuilder out = null;
        int copied = 0, from = 0, n = t.length();
        while (from < n && m.find(from)) {
            int vs = m.end();
            from = vs;
            if (!isSecretField(m.group(1)) || vs >= n) continue;
            int ve;
            char c = t.charAt(vs);
            if (c == '"') {
                ve = vs + 1;
                while (ve < n && t.charAt(ve) != '"') ve += t.charAt(ve) == '\\' ? 2 : 1;
                ve = Math.min(n, ve + 1);
                if (out == null) out = new StringBuilder(n);
                out.append(t, copied, vs).append('"').append(MASK).append('"');
            } else if (c == '{' || c == '[') {
                continue;   // nested values: their own secret fields are found by the scan
            } else {
                ve = vs;
                while (ve < n && ",}] \t\r\n".indexOf(t.charAt(ve)) < 0) ve++;
                if (ve == vs) continue;
                if (out == null) out = new StringBuilder(n);
                out.append(t, copied, vs).append(MASK);
            }
            copied = ve;
            from = ve;
        }
        if (out == null) return t;
        return out.append(t, copied, n).toString();
    }

    private static int indexOfAny(String s, int from, char... cs) {
        int best = -1;
        for (char c : cs) {
            int i = s.indexOf(c, from);
            if (i >= 0 && (best < 0 || i < best)) best = i;
        }
        return best;
    }

    private static String decodeLoose(String s) {
        try {
            return java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }
}

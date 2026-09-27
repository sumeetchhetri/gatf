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
package com.gatf.executor.perf.metrics;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Δ170: keeps secrets and junk out of metric tags. Every tag value passes {@link #value}:
 * <ul>
 *   <li>a URL loses its user-info, query and fragment ({@link #endpoint}), where tokens usually travel;</li>
 *   <li>control characters go, the length is capped at 200;</li>
 *   <li>a value that contains a registered secret, or any 12+ character slice of one (as {@code AiSecret} does), is
 *       replaced by {@code [masked]}.</li>
 * </ul>
 * Tag names are made valid Prometheus label names. Pure.
 * <p>
 * Δ174b: {@link #mask} (and so {@link #value}) runs the global {@link com.gatf.secret.Redactor} first, so resolved
 * {@code ${secret:…}} values never reach a tag; {@link #register} stays local on purpose (exporter header values and
 * URL credentials, which must not be masked JVM-wide).
 */
public final class MetricLabels {

    public static final String MASK = "[masked]";
    static final int SLICE = 12, MAX_LEN = 200;

    private static final Set<String> SECRETS = ConcurrentHashMap.newKeySet();

    private MetricLabels() {}

    /** Marks {@code secret} so that no tag, log line or stat ever carries it. Blank or 1-3 char values are ignored. */
    public static void register(String secret) {
        if (secret != null && secret.trim().length() >= 4) SECRETS.add(secret);   // Δ174b: local registry; resolved secrets come in via Redactor.mask
    }

    /** {@code text} with every registered secret (and 12+ char slice of one) replaced. */
    public static String mask(String text) {
        if (text == null || text.isEmpty()) return text;
        String out = com.gatf.secret.Redactor.mask(text);   // Δ174b: resolved ${secret:…} values
        for (String s : SECRETS) {
            if (out.contains(s)) out = out.replace(s, MASK);
            if (s.length() > SLICE) {
                for (int i = 0; i + SLICE <= s.length(); i++) {
                    String slice = s.substring(i, i + SLICE);
                    if (out.contains(slice)) out = out.replace(slice, MASK);
                }
            }
        }
        return out;
    }

    /** A tag value: masked as a whole when it carries a secret, control characters removed, at most 200 chars. */
    public static String value(String v) {
        if (v == null) return "";
        if (!mask(v).equals(v)) return MASK;
        StringBuilder b = new StringBuilder(Math.min(v.length(), MAX_LEN));
        for (int i = 0; i < v.length() && b.length() < MAX_LEN; i++) {
            char c = v.charAt(i);
            if (c >= 0x20 && c != 0x7f) b.append(c);
        }
        if (b.length() > 0 && Character.isHighSurrogate(b.charAt(b.length() - 1))) b.setLength(b.length() - 1);   // cap split a pair
        return b.toString().trim();
    }

    /** A Prometheus-valid label name: {@code [a-zA-Z_][a-zA-Z0-9_]*}; never starts with {@code __} (reserved). */
    public static String name(String n) {
        if (n == null || n.isEmpty()) return "_";
        StringBuilder b = new StringBuilder();
        if (n.charAt(0) >= '0' && n.charAt(0) <= '9') b.append('_');   // 9lives → _9lives
        for (int i = 0; i < n.length() && b.length() < 100; i++) {
            char c = n.charAt(i);
            boolean ok = c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            b.append(ok ? c : '_');
        }
        String s = b.toString();
        while (s.startsWith("__")) s = s.substring(1);
        return s;
    }

    /** The cleaned map: names via {@link #name}, values via {@link #value}, empty values dropped. */
    public static Map<String, String> clean(Map<String, String> tags) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (tags == null) return m;
        for (Map.Entry<String, String> e : tags.entrySet()) {
            if (e.getKey() == null) continue;
            String v = value(e.getValue());
            if (!v.isEmpty()) m.put(name(e.getKey()), v);
        }
        return m;
    }

    /** {@code GET /api/users}: method plus path only (no host, user-info, query or fragment). */
    public static String endpoint(String method, String url) {
        String m = method == null || method.isBlank() ? "GET" : method.trim().toUpperCase();
        return m + " " + path(url);
    }

    /** {@code http://host:8080}: scheme, host and port only. Empty when the URL does not parse. */
    public static String target(String url) {
        try {
            URI u = new URI(strip(url));
            if (u.getScheme() == null || u.getHost() == null) return "";
            return u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception e) {
            return "";
        }
    }

    static String path(String url) {
        String s = strip(url);
        try {
            URI u = new URI(s);
            if (u.getRawPath() != null && (u.getScheme() != null || s.startsWith("/"))) return u.getRawPath().isEmpty() ? "/" : u.getRawPath();
        } catch (Exception e) {
            // fall through: a template or a malformed URL
        }
        int i = s.indexOf("://");
        if (i >= 0) {
            int slash = s.indexOf('/', i + 3);
            s = slash < 0 ? "/" : s.substring(slash);
        }
        return s.isEmpty() ? "/" : s;
    }

    /** The URL without query, fragment and user-info. */
    static String strip(String url) {
        if (url == null) return "";
        String s = url.trim();
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#');
        if (h >= 0) s = s.substring(0, h);
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            int hostEnd = s.indexOf('/', scheme + 3);
            String auth = hostEnd < 0 ? s.substring(scheme + 3) : s.substring(scheme + 3, hostEnd);
            int at = auth.lastIndexOf('@');
            if (at >= 0) s = s.substring(0, scheme + 3) + auth.substring(at + 1) + (hostEnd < 0 ? "" : s.substring(hostEnd));
        }
        return s;
    }
}

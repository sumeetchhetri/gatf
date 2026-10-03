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
package com.gatf.imports;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ189: keeps credentials found in imported sources out of the generated files, the CLI output and the /import reply.
 *
 * <p>A literal credential (an {@code Authorization} header, an API-key header or query parameter, a session cookie, a
 * password or token field in a JSON or form body) becomes a GATF variable reference such as {@code ${bearerToken}}; the
 * variable is listed in {@link ImportResult#variables} with an empty value and one warning says to set it from an
 * environment variable or secret reference. Variables whose name looks secret (or that Postman marks
 * {@code type: secret}) keep their name but lose their value. The value itself is never written anywhere.
 *
 * <p>Δ174b: {@link #masked} and {@link #redactText} also pass through the global redactor
 * ({@link com.gatf.secret.Redactor#mask}), so a resolved {@code ${secret:…}} value is hidden wherever it sits.
 */
public final class ImportSecrets {

    private ImportSecrets() {}

    private static final Pattern SECRET_NAME = Pattern.compile(
            "(?i).*(pass(word|wd)?|pwd|secret|token|api[-_.]?key|apikey|access[-_.]?key|private[-_.]?key|credential|auth|"
                    + "session|sessid|jsessionid|sid|jwt|bearer|signature|sig|cookie|remember|refresh|csrf|xsrf).*");
    private static final Pattern NOT_SECRET = Pattern.compile("(?i)(author|authors|authority|token_type|tokentype|"
            + "auth_?type|auth_?url|auth_?uri|.*_url|.*_uri|.*url|.*uri|.*endpoint|.*expires?(_in|_at)?|.*_type|session_?state)");

    /** True for a variable, header, field or parameter name that names a credential. */
    public static boolean isSecretName(String name) {
        return name != null && SECRET_NAME.matcher(name).matches() && !NOT_SECRET.matcher(name).matches();
    }

    /** The value as it may be shown: "****" for anything non-empty. */
    public static String mask(String value) {
        return value == null || value.isEmpty() ? value : "****";
    }

    /** A copy of {@code vars} with the values of secret-named variables masked (for printing). */
    public static Map<String, Object> masked(Map<String, Object> vars) {
        if (vars == null) return null;
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> e : vars.entrySet()) {
            Object v = e.getValue();
            m.put(e.getKey(), isSecretName(e.getKey()) && v != null ? mask(String.valueOf(v)) : global(v));
        }
        return m;
    }

    /** Δ174b: a value under a harmless name that holds a resolved {@code ${secret:…}} value, masked by the global redactor. */
    private static Object global(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v), r = com.gatf.secret.Redactor.mask(s);
        return r.equals(s) ? v : r;
    }

    /** True when {@code v} already is (or holds) a template reference, so nothing literal is left to hide. */
    static boolean templated(String v) {
        if (v == null || v.isBlank()) return true;
        if (!v.contains("${") && !v.contains("{{")) return false;
        // Δ189 verifier: "{{x REAL" is not a template; only references and punctuation may remain
        String rest = v.replaceAll("\\$\\{[A-Za-z_][A-Za-z0-9_]*\\}", "").replaceAll("\\{\\{\\s*\\$?[A-Za-z_][A-Za-z0-9_.\\-]*\\s*\\}\\}", "");
        return rest.replaceAll("[\\s\\p{Punct}]", "").isEmpty();
    }

    private static final java.util.Set<String> CRED_HEADERS = java.util.Set.of("authorization", "proxy-authorization",
            "x-api-key", "api-key", "apikey", "x-apikey", "x-auth-token", "x-access-token", "x-session-token", "x-amz-security-token",
            "ocp-apim-subscription-key", "x-functions-key", "private-token", "x-vault-token");
    private static final Pattern SCHEME = Pattern.compile("(?i)^(bearer|basic|token|digest|negotiate|ntlm|aws4-hmac-sha256|apikey|sharedkey)\\s+(.+)$", Pattern.DOTALL);
    // unrolled loop with possessive quantifiers: no backtracking stack per character (a long string value must not overflow)
    private static final Pattern JSON_FIELD = Pattern.compile("\"([A-Za-z_][A-Za-z0-9_.\\-]*+)\"(\\s*+:\\s*+)\"([^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+)\"");
    private static final Pattern XML_FIELD = Pattern.compile("<([A-Za-z_][\\w.:-]*+)>([^<]++)</\\1>");

    /** Per-import state: the variable each literal secret became, so the same value always maps to one variable. */
    static final class Scrubber {
        final ImportResult res;
        final Map<String, String> byValue = new LinkedHashMap<String, String>();
        final Map<String, String> byName = new LinkedHashMap<String, String>();

        Scrubber(ImportResult res) {
            this.res = res;
        }

        /** The variable reference for a literal secret, reporting it the first time it is seen. */
        String ref(String baseName, String value, int src, String location, String construct) {
            String v = byValue.get(value);
            if (v == null) {
                String base = varName(baseName);
                v = base;
                for (int i = 2; byName.containsKey(v) || (res.variables != null && res.variables.containsKey(v)); i++) v = base + "_" + i;
                byValue.put(value, v);
                byName.put(v, value);
                if (res.variables == null) res.variables = new LinkedHashMap<String, Object>();
                res.variables.putIfAbsent(v, "");
                res.partial(src, location, construct, "literal credential replaced by ${" + v + "}: set " + v
                        + " from an environment variable or secret reference (the value is not written anywhere)");
            } else if (src > 0) {
                res.partial(src, location, construct, "literal credential replaced by ${" + v + "}");
            }
            return "${" + v + "}";
        }
    }

    /** Δ189: replaces literal credentials in the requests' headers, query strings and bodies (see the class comment). */
    public static void scrub(List<ApiRequest> reqs, ImportResult res) {
        Scrubber s = new Scrubber(res);
        for (ApiRequest r : reqs) {
            String loc = r.location;
            for (Map.Entry<String, String> h : r.headers.entrySet()) {
                String ln = h.getKey().toLowerCase(Locale.ROOT);
                String v = h.getValue();
                if (v == null || v.isEmpty()) continue;
                if (ln.equals("cookie")) {
                    h.setValue(cookies(v, s, r, loc));
                } else if (CRED_HEADERS.contains(ln) || r.credentials.contains(ln) || ln.endsWith("-key") || ln.endsWith("_key")
                        || (isSecretName(h.getKey()) && !ln.startsWith("accept") && !ln.startsWith("content-"))) {
                    h.setValue(header(h.getKey(), v, s, r, loc));
                }
            }
            if (r.baseUrl != null && r.baseUrl.matches("(?s)[A-Za-z][A-Za-z0-9+.-]*://[^/@]*@.*")) {
                // Δ189 verifier: https://user:pass@host — the credential leaves the URL for an Authorization header
                int at = r.baseUrl.indexOf('@'), sch = r.baseUrl.indexOf("://") + 3;
                String userinfo = r.baseUrl.substring(sch, at);
                r.baseUrl = r.baseUrl.substring(0, sch) + r.baseUrl.substring(at + 1);
                r.fullUrl = r.baseUrl + (r.url == null ? "" : r.url);
                if (r.header("Authorization") == null && !templated(userinfo)) r.putHeader("Authorization", "Basic " + s.ref("basicAuth", userinfo, r.src, loc, "URL user:password"));
            }
            if (r.url != null && r.url.indexOf('?') >= 0) r.setUrl(r.url.substring(0, r.url.indexOf('?')),
                    query(r.url.substring(r.url.indexOf('?') + 1), s, r, loc, "query parameter "));
            if (r.body != null && !r.body.isEmpty()) {
                String ct = r.header("Content-Type");
                String lct = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
                String bt = r.body.trim();
                if (lct.contains("json") || bt.startsWith("{") || bt.startsWith("[")) r.body = json(r.body, s, r, loc);
                else if (lct.contains("xml") || bt.startsWith("<")) r.body = xml(r.body, s, r, loc);
                else if (lct.contains("x-www-form-urlencoded") || bt.matches("[^\\s=&]+=[^\\s]*")) r.body = String.join("&", query(r.body, s, r, loc, "form field "));
            }
            for (int i = 0; i < r.formParts.size(); i++) {
                String[] p = r.formParts.get(i).split(":", 4);
                if (p.length >= 3 && "text".equals(p[1]) && isSecretName(p[0]) && !templated(p[2])) {
                    p[2] = s.ref(p[0], p[2], r.src, loc, "form part " + p[0]);
                    r.formParts.set(i, String.join(":", p));
                }
            }
        }
    }

    private static String header(String name, String v, Scrubber s, ApiRequest r, String loc) {
        Matcher m = SCHEME.matcher(v.trim());
        if (m.matches()) {
            if (templated(m.group(2))) return v;
            String scheme = m.group(1);
            String base = scheme.equalsIgnoreCase("bearer") || scheme.equalsIgnoreCase("token") ? "bearerToken"
                    : scheme.equalsIgnoreCase("basic") ? "basicAuth" : name + "_" + scheme;
            return scheme + " " + s.ref(base, m.group(2), r.src, loc, "header " + name);
        }
        if (templated(v)) return v;
        return s.ref(name, v, r.src, loc, "header " + name);
    }

    private static String cookies(String v, Scrubber s, ApiRequest r, String loc) {
        String[] parts = v.split(";");
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            int eq = t.indexOf('=');
            if (eq > 0 && isSecretName(t.substring(0, eq)) && !templated(t.substring(eq + 1))) {
                t = t.substring(0, eq + 1) + s.ref(t.substring(0, eq), t.substring(eq + 1), r.src, loc, "cookie " + t.substring(0, eq));
            }
            if (b.length() > 0) b.append("; ");
            b.append(t);
        }
        return b.toString();
    }

    private static List<String> query(String q, Scrubber s, ApiRequest r, String loc, String what) {
        List<String> out = new java.util.ArrayList<String>();
        for (String kv : q.split("&", -1)) {
            int eq = kv.indexOf('=');
            if (eq > 0) {
                String k = kv.substring(0, eq), v = kv.substring(eq + 1);
                String dk = decode(k);
                if ((isSecretName(dk) || QUERY_KEYS.contains(dk.toLowerCase(Locale.ROOT)) || r.credentials.contains(dk.toLowerCase(Locale.ROOT)))
                        && !templated(v) && !v.isEmpty()) {
                    kv = k + "=" + s.ref(dk, v, r.src, loc, what + dk);
                }
            }
            out.add(kv);
        }
        return out;
    }

    /** Query parameter names that carry API keys without saying so (Google-style ?key=, signed URLs). */
    private static final java.util.Set<String> QUERY_KEYS = java.util.Set.of("key", "code", "sig", "signature", "x-amz-signature", "x-goog-signature");

    private static String xml(String body, Scrubber s, ApiRequest r, String loc) {
        Matcher m = XML_FIELD.matcher(body);
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String k = m.group(1), v = m.group(2);
            String local = k.indexOf(':') >= 0 ? k.substring(k.indexOf(':') + 1) : k;
            if (!isSecretName(local) || templated(v) || v.isBlank()) continue;
            b.append(body, last, m.start()).append('<').append(k).append('>').append(s.ref(local, v, r.src, loc, "body element " + k))
                    .append("</").append(k).append('>');
            last = m.end();
        }
        if (last == 0) return body;
        return b.append(body.substring(last)).toString();
    }

    private static String json(String body, Scrubber s, ApiRequest r, String loc) {
        Matcher m = JSON_FIELD.matcher(body);
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String k = m.group(1), v = m.group(3);
            if (!isSecretName(k) || templated(v) || v.isEmpty()) continue;
            b.append(body, last, m.start());
            b.append('"').append(k).append('"').append(m.group(2)).append('"').append(s.ref(k, v, r.src, loc, "body field " + k)).append('"');
            last = m.end();
        }
        if (last == 0) return body;
        return b.append(body.substring(last)).toString();
    }

    private static String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    private static final Pattern R_SCHEME = Pattern.compile("(?i)\\b(bearer|basic|token|digest|apikey)(\\s+)((?=[^\\s]*[0-9._~+/=-])[A-Za-z0-9._~+/=:-]{6,})");
    private static final Pattern R_KV = Pattern.compile("([\"'`]?)([A-Za-z_][\\w.-]*)\\1(\\s*[:=]\\s*|\\s*,\\s*)([\"'`])([^\"'`]*)\\4");
    private static final Pattern R_QUERY = Pattern.compile("([?&;\\s]|^)([A-Za-z_][\\w.%-]*)=([^&\\s'\"`;)]+)");
    private static final Pattern R_SET = Pattern.compile("(\\.set\\w*\\(\\s*([\"'`])[^\"'`]*\\2\\s*,\\s*)([\"'`])([^\"'`]*)\\3");
    private static final Pattern R_USERINFO = Pattern.compile("(://[^/:@\\s]+:)([^/@\\s]+)@");
    private static final Pattern R_OPT = Pattern.compile("(?i)(^|\\s)(-u|--user|-U|--proxy-user|-E|--cert|--pass|--oauth2-bearer)(\\s+|=)(\\S+)");
    private static final Pattern R_COOKIEVAL = Pattern.compile("(?i)(\\bvalue\\s*:\\s*)([\"'`])([^\"'`]*)\\2");

    /**
     * Δ189 (verifier): source text echoed in a warning or an UNSUPPORTED comment (a script line, a curl option, a
     * Playwright statement) with credential-looking values replaced by "****": auth schemes, secret-named keys and
     * parameters, variables set from literals, URL user:password, curl credential options and cookie values.
     */
    public static String redactText(String t) {
        if (t == null || t.isEmpty()) return t;
        String x = R_USERINFO.matcher(com.gatf.secret.Redactor.mask(t)).replaceAll("$1****@");   // Δ174b
        x = R_SCHEME.matcher(x).replaceAll(mr -> Matcher.quoteReplacement(mr.group(1) + mr.group(2) + (templated(mr.group(3)) ? mr.group(3) : "****")));
        x = R_SET.matcher(x).replaceAll(mr -> Matcher.quoteReplacement(mr.group(1) + mr.group(3) + (mr.group(4).isEmpty() ? "" : "****") + mr.group(3)));
        x = R_KV.matcher(x).replaceAll(mr -> Matcher.quoteReplacement(isSecretName(mr.group(2)) && !templated(mr.group(5))
                ? mr.group(1) + mr.group(2) + mr.group(1) + mr.group(3) + mr.group(4) + "****" + mr.group(4) : mr.group()));
        x = R_QUERY.matcher(x).replaceAll(mr -> Matcher.quoteReplacement((isSecretName(mr.group(2)) || QUERY_KEYS.contains(mr.group(2).toLowerCase(Locale.ROOT)))
                && !templated(mr.group(3)) ? mr.group(1) + mr.group(2) + "=****" : mr.group()));
        x = R_OPT.matcher(x).replaceAll(mr -> {
            String v = mr.group(4);
            int c = v.indexOf(':');
            String masked = mr.group(2).equalsIgnoreCase("--pass") || mr.group(2).equalsIgnoreCase("--oauth2-bearer") || c < 0 ? "****" : v.substring(0, c + 1) + "****";
            return Matcher.quoteReplacement(mr.group(1) + mr.group(2) + mr.group(3) + masked);
        });
        if (x.contains("ookie")) x = R_COOKIEVAL.matcher(x).replaceAll(mr -> Matcher.quoteReplacement(mr.group(1) + mr.group(2) + "****" + mr.group(2)));
        return x;
    }

    /**
     * Δ189 (verifier): {@link #scrub} for importers that build {@link com.gatf.executor.core.TestCase}s directly
     * (JMeter): each case goes through the same header / query / body / multipart pass.
     */
    public static void scrubCases(List<com.gatf.executor.core.TestCase> cases, List<Integer> srcs, List<String> locations, ImportResult res) {
        List<ApiRequest> reqs = new java.util.ArrayList<ApiRequest>();
        for (int i = 0; i < cases.size(); i++) {
            com.gatf.executor.core.TestCase tc = cases.get(i);
            ApiRequest r = new ApiRequest();
            r.src = i < srcs.size() ? srcs.get(i) : 0;
            r.location = i < locations.size() ? locations.get(i) : null;
            r.baseUrl = tc.getBaseUrl();
            r.url = tc.getUrl();
            if (tc.getHeaders() != null) r.headers.putAll(tc.getHeaders());
            r.body = tc.getContent();
            if (tc.getMultipartContent() != null) r.formParts.addAll(tc.getMultipartContent());
            reqs.add(r);
        }
        scrub(reqs, res);
        for (int i = 0; i < cases.size(); i++) {
            com.gatf.executor.core.TestCase tc = cases.get(i);
            ApiRequest r = reqs.get(i);
            if (r.baseUrl != null || tc.getBaseUrl() != null) tc.setBaseUrl(r.baseUrl);
            tc.setUrl(r.url);
            if (!r.headers.isEmpty()) tc.setHeaders(new LinkedHashMap<String, String>(r.headers));
            if (r.body != null) tc.setContent(r.body);
            if (!r.formParts.isEmpty()) tc.setMultipartContent(new java.util.ArrayList<String>(r.formParts));
        }
    }

    /** A Velocity-safe variable name: letters, digits and '_', not starting with a digit. */
    public static String varName(String raw) {
        String n = raw == null ? "" : raw.trim().replaceAll("[^A-Za-z0-9_]", "_");
        if (n.isEmpty()) n = "secret";
        if (Character.isDigit(n.charAt(0))) n = "_" + n;
        return n;
    }
}

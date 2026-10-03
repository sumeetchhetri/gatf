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
package com.gatf.docs;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ190 — masks secrets in what {@code gatf docs} writes (test-case sheets, tool exports, the traceability page and
 * JSON): credential headers, credential query parameters, credential fields in a body, and basic-auth user info in
 * a URL. Test cases are documents that get shared, so a header value such as {@code Authorization: Bearer …} must
 * never reach them.
 *
 * <p>Δ174b: every entry point also passes the text through the global redactor ({@link com.gatf.secret.Redactor#mask}),
 * so a resolved {@code ${secret:…}} value is masked by value wherever it appears, whatever its name.
 */
public final class DocsRedact {

    public static final String MASK = "****";

    private DocsRedact() {}

    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i).*(authorization|auth[-_]?token|auth[-_]?key|cookie|api[-_]?key|apikey|access[-_]?token|refresh[-_]?token|id[-_]?token|secret|password|passwd|pwd"
                    + "|private[-_]?key|client[-_]?secret|session[-_]?id|subscription[-_]?key|x-amz-security-token|x-goog-api-key|signature|credential"
                    + "|^sig$|^token$|^key$|^otp$|^pin$|-token$|_token$|-key$|_key$).*");

    /** A header, parameter, field, column or locator name that holds a credential. */
    public static boolean sensitive(String name) {
        return name != null && SENSITIVE.matcher(name.trim()).matches();
    }

    /** A value that is a credential whatever its name: an HTTP auth scheme with its token, a JWT. */
    private static final Pattern TOKEN_VALUE = Pattern.compile("(?i)\\b(Bearer|Basic|Token|Digest|Negotiate|ApiKey)(\\s+)[A-Za-z0-9._~+/=:-]{6,}"
            + "|\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]*");

    /** A header value as shown: masked when the header is a credential, or the value is an auth token. */
    public static String header(String name, String value) {
        return sensitive(name) ? MASK : tokens(value);
    }

    /** Auth-scheme tokens and JWTs in any text, masked. */
    public static String tokens(String s) {
        if (s == null) return "";
        Matcher m = TOKEN_VALUE.matcher(com.gatf.secret.Redactor.mask(s));   // Δ174b
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(m.group(1) != null ? m.group(1) + m.group(2) + MASK : MASK));
        m.appendTail(b);
        return b.toString();
    }

    private static final Pattern QUERY = Pattern.compile("([?&;])([^=&#;\\s]+)=([^&#;\\s\"']*)");
    private static final Pattern USERINFO = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)([^/@\\s:\"']+):([^/@\\s\"']+)@");

    /** A URL with credential query values and user:password@ masked. */
    public static String url(String url) {
        if (url == null) return "";
        String u = USERINFO.matcher(com.gatf.secret.Redactor.mask(url))   // Δ174b
               .replaceAll("$1$2:" + MASK + "@");
        Matcher m = QUERY.matcher(u);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String repl = sensitive(m.group(2)) ? m.group(1) + m.group(2) + "=" + MASK : m.group();
            m.appendReplacement(b, Matcher.quoteReplacement(repl));
        }
        m.appendTail(b);
        return b.toString();
    }

    /** JSON {@code "name": value} where value is a scalar (nested objects are scanned field by field). */
    private static final Pattern JSON_FIELD = Pattern.compile("(\"([^\"\\\\]{1,64})\"\\s*:\\s*)(\"(?:[^\"\\\\]|\\\\.)*\"|-?\\d[\\d.eE+-]*|true|false|null)");
    private static final Pattern XML_FIELD = Pattern.compile("(<([A-Za-z_][\\w.:-]{0,63})(?:\\s[^>]*)?>)([^<]*)(</\\2>)");
    private static final Pattern XML_ATTR = Pattern.compile("(\\s([A-Za-z_][\\w.:-]{0,63})\\s*=\\s*)(\"[^\"]*\"|'[^']*')");
    private static final Pattern FORM_FIELD = Pattern.compile("(^|&)([^=&\\s]+)=([^&\\s]*)");
    /** {@code name: value} / {@code name=value} pairs in free text (a curl -H, a typed header line). */
    private static final Pattern TEXT_PAIR = Pattern.compile("([A-Za-z][\\w.-]{0,63})(\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s,;&\"']+)");

    /** A request / response body summary: JSON, XML (elements and attributes) and form fields with credential names masked. */
    public static String body(String body) {
        if (body == null) return "";
        String s = com.gatf.secret.Redactor.mask(body);   // Δ174b
        s = replace(JSON_FIELD, s, m -> sensitive(m.group(2)) ? m.group(1) + "\"" + MASK + "\"" : m.group());
        s = replace(XML_FIELD, s, m -> sensitive(local(m.group(2))) ? m.group(1) + MASK + m.group(4) : m.group());
        s = replace(XML_ATTR, s, m -> sensitive(local(m.group(2))) ? m.group(1) + "\"" + MASK + "\"" : m.group());
        String t = s.trim();
        if (!t.startsWith("{") && !t.startsWith("[") && !t.startsWith("<") && t.indexOf('=') > 0) {
            s = replace(FORM_FIELD, s, m -> sensitive(m.group(2)) ? m.group(1) + m.group(2) + "=" + MASK : m.group());
        }
        return tokens(s);
    }

    /**
     * Free text that may carry credentials (a UI step, a curl line, a data value): URLs, auth tokens, credential
     * {@code name: value} pairs and body fields masked.
     */
    public static String text(String s) {
        if (s == null || s.isEmpty()) return s == null ? "" : s;
        String out = replace(URL, s, m -> url(m.group()));
        out = body(out);
        return replace(TEXT_PAIR, out, m -> sensitive(m.group(1)) && !m.group(3).equals(MASK) && !m.group(3).equals("\"" + MASK + "\"")
                ? m.group(1) + m.group(2) + MASK : m.group());
    }

    private static final Pattern URL = Pattern.compile("(?i)\\b[a-z][a-z0-9+.-]*://[^\\s\"'<>]+");

    private static String replace(Pattern p, String s, java.util.function.Function<Matcher, String> f) {
        Matcher m = p.matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(f.apply(m)));
        m.appendTail(b);
        return b.toString();
    }

    private static String local(String qname) {
        int c = qname.indexOf(':');
        return (c >= 0 ? qname.substring(c + 1) : qname).toLowerCase(Locale.ROOT);
    }
}

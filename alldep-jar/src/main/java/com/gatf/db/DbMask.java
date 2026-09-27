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
package com.gatf.db;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ184: masking for database URLs, credentials and bound values.
 *
 * <p>TODO(Δ174): this is the local seam the wave-1 rules ask for. At merge, {@link #register(String)} delegates to
 * {@code com.gatf.secret.Redactor.register(value)} and {@link #mask(String)} to {@code Redactor.mask(text)} (after
 * the URL patterns below, which the global redactor doesn't know). Nothing else in {@code com.gatf.db} masks on
 * its own, so this is the only class to rewire.
 */
public final class DbMask {

    public static final String MASK = "****";

    /**
     * Values shorter than this are never registered: masking "a" or "1" everywhere would destroy every message. Such a
     * password is still masked where a URL or key/value pattern carries it.
     */
    static final int MIN_SECRET_LEN = 3;

    private static final Set<String> SECRETS = ConcurrentHashMap.newKeySet();

    /** {@code password=x}, {@code pwd=x}, {@code secret=x}, {@code token=x}, ... in JDBC/ODBC URLs and property lists. */
    private static final String KEYS = "(?:password|passwd|pass|pwd|secret|token|access[_-]?key|secret[_-]?key|api[_-]?key|"
            + "sslpassword|trustStorePassword|keyStorePassword|clientCertificateKeyPassword)";

    private static final Pattern KEY_VALUE = Pattern.compile(
            "(?i)(" + KEYS + "\\s*[=:]\\s*)"
            + "(\"[^\"]*\"|'[^']*'|\\{[^}]*\\}|[^;&,\\s)\\]]+)");

    /** JSON / YAML style: {@code "password": "x"}. */
    private static final Pattern JSON_KEY_VALUE = Pattern.compile("(?i)(\"" + KEYS + "\"\\s*:\\s*\")((?:[^\"\\\\]|\\\\.)*)(\")");

    /** {@code scheme://user:password@host}: keeps the user, masks the password. */
    private static final Pattern USERINFO = Pattern.compile("(?i)([a-z][a-z0-9+.\\-]*://[^/:@\\s]*:)([^@\\s/]+)(@)");

    /** Oracle thin style {@code jdbc:oracle:thin:user/password@host}. */
    private static final Pattern ORACLE_THIN = Pattern.compile("(?i)(jdbc:oracle:[a-z]+:[^/@:\\s]+/)([^@\\s]+)(@)");

    private DbMask() {
    }

    /** Registers a secret (a password, a token) so every later {@link #mask} call hides it. */
    public static void register(String secret) {
        // Δ174 (merge): kept local on purpose; registering here would mask the value JVM-wide (tests register "test")
        if (secret != null && secret.length() >= MIN_SECRET_LEN) {
            SECRETS.add(secret);
        }
    }

    /** Masks registered secrets and every credential pattern in {@code text}. Null-safe. */
    public static String mask(String text) {
        if (text == null || text.isEmpty()) return text;
        String out = USERINFO.matcher(text).replaceAll("$1" + Matcher.quoteReplacement(MASK) + "$3");
        out = ORACLE_THIN.matcher(out).replaceAll("$1" + Matcher.quoteReplacement(MASK) + "$3");
        out = JSON_KEY_VALUE.matcher(out).replaceAll("$1" + Matcher.quoteReplacement(MASK) + "$3");
        out = KEY_VALUE.matcher(out).replaceAll("$1" + Matcher.quoteReplacement(MASK));
        for (String s : SECRETS) {
            if (out.contains(s)) {
                // whole occurrences only, so a password "test" doesn't turn "testdb" into "****db"
                out = Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(s) + "(?![A-Za-z0-9])").matcher(out)
                        .replaceAll(Matcher.quoteReplacement(MASK));
            }
        }
        return com.gatf.secret.Redactor.mask(out);   // Δ174 (rewired at merge): plus every resolved ${secret:…} value
    }

    /** A bound value for display: never the value itself, only its type and length. */
    public static String bindPreview(Object value) {
        if (value == null) return "null";
        String s = String.valueOf(value);
        return value.getClass().getSimpleName() + "(" + s.length() + ")";
    }

    /** Test hook: forget registered secrets. */
    static void clearForTest() {
        SECRETS.clear();
    }
}

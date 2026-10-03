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
package com.gatf.executor.perf;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Δ168: masks secret request-header values (cookies, authorization, API keys) in load-engine report text; some engines
 * print their argv, and autocannon passes headers as {@code -H name=value}. Δ174b: resolved {@code ${secret:…}} values
 * are masked first by the global {@link com.gatf.secret.Redactor}, wherever they appear.
 */
public final class PerfSecretMask {

    public static final String MASK = "***";
    static final Set<String> SECRET_HEADERS = Set.of("cookie", "authorization", "proxy-authorization", "x-api-key", "api-key",
            "x-auth-token", "x-csrf-token", "x-xsrf-token");

    private PerfSecretMask() {}

    public static boolean isSecretHeader(String name) {
        return name != null && SECRET_HEADERS.contains(name.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * {@code text} with each secret header's value replaced by {@value #MASK} where it appears header-shaped: after the
     * header name and {@code :} or {@code =} (curl {@code -H 'Cookie: v'}, autocannon {@code -H Cookie=v}, JSON
     * {@code "Cookie":"v"}), case-insensitive. A value elsewhere in the text (a number in the engine's output that
     * happens to equal it) is left alone.
     */
    public static String mask(String text, Map<String, String> headers) {
        if (text == null || text.isEmpty()) return text;
        String s = com.gatf.secret.Redactor.mask(text);   // Δ174b
        if (headers == null) return s;
        for (Map.Entry<String, String> h : headers.entrySet()) {
            if (!isSecretHeader(h.getKey()) || h.getValue() == null || h.getValue().trim().isEmpty()) continue;
            Pattern p = Pattern.compile("(?i)(" + Pattern.quote(h.getKey().trim()) + "[\"']?\\s*[:=]\\s*[\"']?)" + Pattern.quote(h.getValue().trim()));
            s = p.matcher(s).replaceAll("$1" + MASK);   // MASK has no $ or \\
        }
        return s;
    }
}

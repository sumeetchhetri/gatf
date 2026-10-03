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
package com.gatf.executor.perf.slo;

import java.util.regex.Pattern;

/**
 * Δ169: masks secret-looking values in the case labels the SLO outputs carry (report, JSON, JUnit, annotations).
 * Δ174b: resolved {@code ${secret:…}} values are masked first by the global {@link com.gatf.secret.Redactor}. Pure.
 */
final class SloRedact {

    private static final Pattern USERINFO = Pattern.compile("(?i)(\\b[a-z][a-z0-9+.-]*://)[^/@\\s]+@");
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern KV = Pattern.compile(
            "(?i)\\b([a-z0-9_.-]*(?:token|secret|passw(?:or)?d|pwd|api[_-]?key|apikey|auth|credential|session|signature|sig)[a-z0-9_.-]*)(\\s*[=:]\\s*)([^&;,\\s]+)");

    private SloRedact() {}

    static String mask(String s) {
        if (s == null) return null;
        String r = USERINFO.matcher(com.gatf.secret.Redactor.mask(s)).replaceAll("$1***@");
        r = BEARER.matcher(r).replaceAll("$1 ***");
        r = KV.matcher(r).replaceAll("$1$2***");
        return r;
    }
}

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
package com.gatf.ui.http;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ220: decodes a query string or an {@code application/x-www-form-urlencoded} body: {@code +} is a space, a bad
 * {@code %} escape is kept as typed, a name without {@code =} has the value {@code ""}. Pure.
 */
public final class FormDecoder {

    private FormDecoder() {
    }

    public static Map<String, List<String>> parse(String raw, Charset cs) {
        Map<String, List<String>> out = new LinkedHashMap<String, List<String>>();
        if (raw == null || raw.isEmpty()) return out;
        for (String pair : raw.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = decode(eq < 0 ? pair : pair.substring(0, eq), cs);
            String v = eq < 0 ? "" : decode(pair.substring(eq + 1), cs);
            if (k.isEmpty()) continue;
            out.computeIfAbsent(k, x -> new ArrayList<String>()).add(v);
        }
        return out;
    }

    /** Percent-decodes {@code s} ({@code +} as a space); a malformed escape stays literal. */
    public static String decode(String s, Charset cs) {
        if (s.indexOf('%') < 0 && s.indexOf('+') < 0) return s;
        ByteArrayOutputStream b = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '+') {
                b.write(' ');
            } else if (c == '%' && i + 2 < s.length() && hex(s.charAt(i + 1)) >= 0 && hex(s.charAt(i + 2)) >= 0) {
                b.write(hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2)));
                i += 2;
            } else {
                byte[] raw = String.valueOf(c).getBytes(cs);
                b.write(raw, 0, raw.length);
            }
        }
        return new String(b.toByteArray(), cs);
    }

    /** Percent-decodes a path ({@code +} stays a plus). */
    public static String decodePath(String s, Charset cs) {
        if (s == null || s.indexOf('%') < 0) return s;
        return decode(s.replace("+", "%2B"), cs);
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }
}

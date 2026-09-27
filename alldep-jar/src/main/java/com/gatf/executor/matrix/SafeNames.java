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
package com.gatf.executor.matrix;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Δ175: file-name-safe pieces of a matrix row id. A piece keeps only {@code A-Z a-z 0-9 _ -} (so it is valid on Windows,
 * macOS and Linux and never holds the {@code .} that joins the pieces), is at most {@link #MAX} characters, and is never
 * a Windows device name ({@code CON}, {@code NUL}, {@code COM1}…). A value that had to change gets a short hash of the
 * original appended, so two different values never collapse to the same piece. Pure.
 */
public final class SafeNames {

    /** Longest kept prefix of a piece (before the hash suffix). */
    public static final int MAX = 24;

    private static final Pattern DEVICE = Pattern.compile("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])");

    private SafeNames() {}

    /** A file-name-safe piece for {@code raw}; equal to {@code raw} when it is already safe and short. */
    public static String piece(String raw) {
        String r = raw == null ? "" : raw;
        StringBuilder b = new StringBuilder();
        boolean us = false;
        for (int i = 0; i < r.length(); i++) {
            char c = r.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (ok) {
                b.append(c);
                us = false;
            } else if (!us) {
                b.append('_');
                us = true;
            }
        }
        String s = b.toString();
        while (s.startsWith("_")) s = s.substring(1);
        while (s.endsWith("_")) s = s.substring(0, s.length() - 1);
        if (s.length() > MAX) s = s.substring(0, MAX);
        if (s.isEmpty()) s = "x";
        if (DEVICE.matcher(s).matches()) s = s + "_";
        return s.equals(r) ? s : s + "-" + hash6(r);
    }

    /** True when {@code name} is a safe single path segment by the rules above (pieces joined with dots included). */
    public static boolean isSafe(String name) {
        if (name == null || name.isEmpty() || name.length() > 200) return false;
        if (!name.matches("[A-Za-z0-9_.-]+")) return false;
        if (name.startsWith(".") || name.endsWith(".")) return false;
        String stem = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
        return !DEVICE.matcher(stem).matches();
    }

    /** First 6 hex digits of the 64-bit FNV-1a hash of the UTF-8 bytes. */
    static String hash6(String s) {
        long h = 0xcbf29ce484222325L;
        for (byte x : s.getBytes(StandardCharsets.UTF_8)) {
            h ^= (x & 0xff);
            h *= 0x100000001b3L;
        }
        return String.format(Locale.ROOT, "%016x", h).substring(0, 6);
    }
}

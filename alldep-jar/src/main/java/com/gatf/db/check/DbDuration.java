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
package com.gatf.db.check;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.gatf.db.DbException;

/** Δ185: {@code within} / {@code poll} durations: {@code 500ms}, {@code 5s}, {@code 1.5s}, {@code 2m}. */
public final class DbDuration {

    /** Default poll interval when {@code within} is set without {@code poll}. */
    public static final long DEFAULT_POLL_MS = 250;

    /** Smallest accepted poll interval (a tighter loop only loads the database). */
    public static final long MIN_POLL_MS = 10;

    /** Longest accepted window. */
    public static final long MAX_WITHIN_MS = 30L * 60 * 1000;

    private static final Pattern P = Pattern.compile("^\\s*(\\d+(?:\\.\\d+)?)\\s*(ms|s|m)\\s*$", Pattern.CASE_INSENSITIVE);

    private DbDuration() {
    }

    /** Milliseconds; 0 for null/blank. */
    public static long parse(String what, String s) {
        if (s == null || s.trim().isEmpty()) return 0;
        Matcher m = P.matcher(s);
        if (!m.matches()) {
            throw new DbException(what + " must be a duration such as 500ms, 5s or 2m, got '" + s.trim() + "'");
        }
        BigDecimal v = new BigDecimal(m.group(1));
        String u = m.group(2).toLowerCase(java.util.Locale.ROOT);
        BigDecimal ms = u.equals("ms") ? v : u.equals("s") ? v.multiply(BigDecimal.valueOf(1000)) : v.multiply(BigDecimal.valueOf(60_000));
        if (ms.compareTo(BigDecimal.valueOf(MAX_WITHIN_MS)) > 0) {
            throw new DbException(what + " is longer than 30m: '" + s.trim() + "'");
        }
        return ms.longValue();
    }

    /** The poll interval for a window: {@code poll} when set (at least {@link #MIN_POLL_MS}), else the default. */
    public static long poll(long withinMs, long pollMs) {
        if (withinMs <= 0) return 0;
        long p = pollMs <= 0 ? DEFAULT_POLL_MS : Math.max(MIN_POLL_MS, pollMs);
        return Math.min(p, withinMs);
    }

    public static String show(long ms) {
        return ms % 1000 == 0 ? (ms / 1000) + "s" : ms + "ms";
    }
}

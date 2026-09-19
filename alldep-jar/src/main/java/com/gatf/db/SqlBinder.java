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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Δ184: turns {@code ?} and {@code :name} markers into JDBC {@code ?} placeholders plus an ordered value list.
 * Markers inside literals, quoted identifiers and comments are ignored, as are {@code ::type} casts,
 * {@code :=} assignments and a {@code :} glued to a word or digit ({@code 10:30}, {@code jdbc:x}).
 *
 * <p>Binding never edits values into the text, so {@code ' OR 1=1 --} bound to {@code :name} is just a string.
 */
public final class SqlBinder {

    /** The rewritten statement and the values for its {@code ?} slots, in order. */
    public static final class Bound {
        public final String sql;
        public final List<Object> values;

        Bound(String sql, List<Object> values) {
            this.sql = sql;
            this.values = Collections.unmodifiableList(values);
        }

        /** No slot to bind: the caller may run the text through a plain {@code Statement}, as before Δ184. */
        public boolean noBinds() {
            return values.isEmpty();
        }
    }

    private SqlBinder() {
    }

    /**
     * @param positional values for {@code ?} in order, or null when the caller has none (then a bare {@code ?} is
     *                   left as text for the driver, e.g. the Postgres jsonb {@code ?} operator)
     * @param named      lookup for {@code :name}
     * @param strict     an unknown {@code :name} fails; when false it stays text (the legacy, compatible mode)
     */
    public static Bound bind(String sql, List<Object> positional, Function<String, Optional<Object>> named, boolean strict) {
        StringBuilder out = new StringBuilder(sql.length());
        List<Object> values = new ArrayList<>();
        int nextPos = 0;
        int n = sql.length();
        int i = 0;
        while (i < n) {
            int j = SqlLexer.skipNonCode(sql, i);
            if (j != i) {
                out.append(sql, i, j);
                i = j;
                continue;
            }
            char c = sql.charAt(i);
            if (c == '?' && positional != null) {
                // ?? / ?| / ?& are Postgres jsonb operators, not markers
                char d = i + 1 < n ? sql.charAt(i + 1) : 0;
                if (d == '?' || d == '|' || d == '&') {
                    out.append(sql, i, Math.min(n, i + 2));
                    i += 2;
                    continue;
                }
                if (nextPos >= positional.size()) {
                    throw new DbException("Statement has more ? markers than the " + positional.size() + " values bound");
                }
                values.add(positional.get(nextPos++));
                out.append('?');
                i++;
                continue;
            }
            if (c == ':' && i + 1 < n) {
                char d = sql.charAt(i + 1);
                char p = i > 0 ? sql.charAt(i - 1) : ' ';
                if (d == ':' ) { out.append("::"); i += 2; continue; }
                if (d == '=' || p == ':' || SqlLexer.isIdentPart(p) || !SqlLexer.isIdentStart(d)) {
                    out.append(c);
                    i++;
                    continue;
                }
                int k = i + 1;
                while (k < n && SqlLexer.isIdentPart(sql.charAt(k))) k++;
                String name = sql.substring(i + 1, k);
                Optional<Object> v = named == null ? Optional.empty() : named.apply(name);
                if (v == null || !v.isPresent()) {
                    if (strict) throw new DbException("No value bound for :" + name);
                    out.append(sql, i, k);
                } else {
                    values.add(v.get() == DbValues.NULL ? null : v.get());
                    out.append('?');
                }
                i = k;
                continue;
            }
            out.append(c);
            i++;
        }
        if (positional != null && nextPos != positional.size()) {
            throw new DbException("Statement has " + nextPos + " ? markers but " + positional.size() + " values were bound");
        }
        return new Bound(out.toString(), values);
    }
}

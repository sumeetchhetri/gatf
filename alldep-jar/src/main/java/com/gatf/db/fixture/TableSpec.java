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
package com.gatf.db.fixture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ201: a table named in a step, with an optional explicit key: {@code orders}, {@code orders(id)},
 * {@code order_lines(order_id+line_no)}. Without a key the primary key is read from the database (JDBC) or
 * {@code _id} is used (MongoDB).
 */
public final class TableSpec {

    /**
     * A table name: a SQL table, a collection, an index, a DynamoDB table, a node label, or (Δ213) a Redis key, which
     * may hold {@code :} and a <code>{hash tag}</code> and may start with a digit. Each dialect checks the name again
     * against its own, stricter rules.
     */
    public static final String NAME = "[A-Za-z0-9_{][A-Za-z0-9_$.:{}\\-]*";

    private static final Pattern ONE = Pattern.compile(
            "\\s*(" + NAME + ")\\s*(?:\\(\\s*([A-Za-z_][A-Za-z0-9_$]*(?:\\s*\\+\\s*[A-Za-z_][A-Za-z0-9_$]*)*)\\s*\\))?\\s*");

    public final String table;
    public final List<String> key;

    public TableSpec(String table, List<String> key) {
        this.table = table;
        this.key = Collections.unmodifiableList(new ArrayList<>(key == null ? List.of() : key));
    }

    /** {@code a, b(id), c(k1+k2)}: commas between tables. */
    public static List<TableSpec> parseList(String text) {
        List<TableSpec> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;
        for (String part : splitTop(text)) {
            Matcher m = ONE.matcher(part);
            if (!m.matches()) {
                throw new IllegalArgumentException("can't read table '" + part.trim() + "'; use name or name(key1+key2)");
            }
            List<String> key = new ArrayList<>();
            if (m.group(2) != null) {
                for (String k : m.group(2).split("\\+")) key.add(k.trim());
            }
            for (TableSpec t : out) {
                if (t.table.equalsIgnoreCase(m.group(1))) throw new IllegalArgumentException("table " + m.group(1) + " is listed twice");
            }
            out.add(new TableSpec(m.group(1), key));
        }
        return out;
    }

    private static List<String> splitTop(String text) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth = Math.max(0, depth - 1);
            else if (c == ',' && depth == 0) {
                out.add(text.substring(start, i));
                start = i + 1;
            }
        }
        out.add(text.substring(start));
        return out;
    }

    /** {@code name} or {@code name(k1+k2)}. */
    public String toSpec() {
        return key.isEmpty() ? table : table + "(" + String.join("+", key) + ")";
    }

    public static String toSpec(List<TableSpec> specs) {
        List<String> s = new ArrayList<>();
        for (TableSpec t : specs) s.add(t.toSpec());
        return String.join(",", s);
    }
}

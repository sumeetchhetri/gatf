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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ184: rows or documents from {@link DbProvider#query}.
 *
 * <p>{@link #columns()} is the column order (JDBC: labels, de-duplicated as {@code id}, {@code id_2}; Mongo: the
 * union of top-level keys in first-seen order). Each row is an insertion-ordered map; a key that is absent (a Mongo
 * document without that field) is not the same as a key mapped to null (SQL NULL).
 */
public final class DbResult {

    private final List<String> columns;
    private final List<Map<String, Object>> rows;
    private final long durationMs;

    public DbResult(List<String> columns, List<Map<String, Object>> rows, long durationMs) {
        this.columns = Collections.unmodifiableList(new ArrayList<>(columns));
        this.rows = Collections.unmodifiableList(rows);
        this.durationMs = durationMs;
    }

    public List<String> columns() { return columns; }
    public List<Map<String, Object>> rows() { return rows; }
    public int size() { return rows.size(); }
    public long durationMs() { return durationMs; }

    /**
     * Legacy SQL mapping: column {@code i} → variable {@code vars[i]}, every value as text. A var named {@code ""} or
     * {@code "_"} skips its column. The column count must equal the variable count (the old provider's rule).
     */
    public List<Map<String, String>> toVarsByPosition(List<String> vars) {
        if (columns.size() != vars.size()) {
            throw new DbException("The number of columns from the query (" + columns.size()
                    + ") does not match the variable names provided (" + vars.size() + ")");
        }
        List<Map<String, String>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, String> m = new HashMap<>();
            for (int i = 0; i < vars.size(); i++) {
                String v = vars.get(i);
                if (v.equals("") || v.equals("_")) continue;
                m.put(v, DbValues.asString(row.get(columns.get(i))));
            }
            out.add(m);
        }
        return out;
    }

    /**
     * Legacy Mongo mapping: property {@code props[i]} (dotted paths allowed) → variable {@code vars[i]} as text; an
     * absent property leaves the variable unset (the old provider's rule).
     */
    public List<Map<String, String>> toVarsByName(List<String> props, List<String> vars) {
        if (props.size() != vars.size()) {
            throw new DbException("property name and variable name sizes don't match");
        }
        List<Map<String, String>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, String> m = new HashMap<>();
            for (int i = 0; i < vars.size(); i++) {
                String v = vars.get(i);
                if (v.equals("") || v.equals("_")) continue;
                Object[] found = DbValues.path(row, props.get(i).trim());
                if (found != null) m.put(v, DbValues.asString(found[0]));
            }
            out.add(m);
        }
        return out;
    }
}

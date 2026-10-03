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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Δ201: a loaded fixture: an ordered list of operations, each either one SQL statement (from a {@code .sql} file) or
 * one row/document for a table/collection (from {@code .json} / {@code .csv}). {@link #tables()} lists every table
 * the fixture writes, in first-seen order: the ones a later {@code restore} resets.
 */
public final class Fixture {

    /** One operation: {@link #statement} is set for SQL, {@link #table} + {@link #row} for data rows. */
    public static final class Op {
        public final String statement;
        public final String table;
        public final Map<String, Object> row;

        private Op(String statement, String table, Map<String, Object> row) {
            this.statement = statement;
            this.table = table;
            this.row = row == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(row));
        }

        public static Op sql(String statement, String table) {
            return new Op(statement, table, null);
        }

        public static Op row(String table, Map<String, Object> row) {
            return new Op(null, table, row);
        }

        public boolean isStatement() {
            return statement != null;
        }
    }

    private final String source;
    private final List<Op> ops;
    private final List<String> tables;

    public Fixture(String source, List<Op> ops) {
        this.source = source;
        this.ops = Collections.unmodifiableList(new ArrayList<>(ops));
        List<String> t = new ArrayList<>();
        for (Op op : ops) {
            if (op.table != null && !containsIgnoreCase(t, op.table)) t.add(op.table);
        }
        this.tables = Collections.unmodifiableList(t);
    }

    /** The file name the fixture came from, for messages. */
    public String source() { return source; }

    public List<Op> ops() { return ops; }

    /** Tables written, first-seen order (SQL statements count when their INSERT target could be read). */
    public List<String> tables() { return tables; }

    /** Number of data rows (statements not counted). */
    public int rowCount() {
        int n = 0;
        for (Op op : ops) if (!op.isStatement()) n++;
        return n;
    }

    static boolean containsIgnoreCase(List<String> list, String s) {
        String l = s.toLowerCase(Locale.ROOT);
        for (String x : list) if (x.toLowerCase(Locale.ROOT).equals(l)) return true;
        return false;
    }
}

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.gatf.db.DbException;

/**
 * Δ201: the row-level difference between two snapshots of the same table, by primary key: rows only in the later
 * snapshot are <b>inserted</b>, rows only in the earlier one are <b>deleted</b>, rows in both whose values differ are
 * <b>updated</b> (with the changed columns). A keyless table is compared as a multiset of whole rows.
 */
public final class DbDiff {

    /** One updated row. */
    public static final class Change {
        public final Map<String, Object> before;
        public final Map<String, Object> after;
        public final List<String> columns;

        Change(Map<String, Object> before, Map<String, Object> after, List<String> columns) {
            this.before = before;
            this.after = after;
            this.columns = Collections.unmodifiableList(columns);
        }
    }

    /** The difference for one table. */
    public static final class TableDiff {
        public final String table;
        public final List<Map<String, Object>> inserted;
        public final List<Map<String, Object>> deleted;
        public final List<Change> updated;

        TableDiff(String table, List<Map<String, Object>> inserted, List<Map<String, Object>> deleted, List<Change> updated) {
            this.table = table;
            this.inserted = Collections.unmodifiableList(inserted);
            this.deleted = Collections.unmodifiableList(deleted);
            this.updated = Collections.unmodifiableList(updated);
        }

        public int count(String kind) {
            switch (kind) {
            case "inserted": return inserted.size();
            case "deleted": return deleted.size();
            case "updated": return updated.size();
            default: throw new IllegalArgumentException(kind);
            }
        }

        public boolean isEmpty() {
            return inserted.isEmpty() && deleted.isEmpty() && updated.isEmpty();
        }

        @Override
        public String toString() {
            return table + ": inserted " + inserted.size() + ", updated " + updated.size() + ", deleted " + deleted.size();
        }
    }

    private DbDiff() {
    }

    /** {@code before} → {@code after} for one table; the key is {@code before}'s. */
    public static TableDiff table(TableSnapshot before, TableSnapshot after) {
        if (!before.table().equalsIgnoreCase(after.table())) {
            throw new DbException("Cannot diff " + before.table() + " against " + after.table());
        }
        TableSnapshot later = before.key().equals(after.key()) ? after
                : new TableSnapshot(after.table(), after.columns(), before.key(), after.rows(), after.generated());
        Map<String, List<Map<String, Object>>> b = before.byIdentity();
        Map<String, List<Map<String, Object>>> a = later.byIdentity();
        List<Map<String, Object>> inserted = new ArrayList<>();
        List<Map<String, Object>> deleted = new ArrayList<>();
        List<Change> updated = new ArrayList<>();
        Set<String> cols = new LinkedHashSet<>(before.columns());
        cols.addAll(later.columns());
        for (Map.Entry<String, List<Map<String, Object>>> e : a.entrySet()) {
            List<Map<String, Object>> was = b.get(e.getKey());
            List<Map<String, Object>> now = e.getValue();
            int common = was == null ? 0 : Math.min(was.size(), now.size());
            for (int i = 0; i < common; i++) {
                List<String> changed = changed(was.get(i), now.get(i), cols);
                if (!changed.isEmpty()) updated.add(new Change(was.get(i), now.get(i), changed));
            }
            for (int i = common; i < now.size(); i++) inserted.add(now.get(i));
        }
        for (Map.Entry<String, List<Map<String, Object>>> e : b.entrySet()) {
            List<Map<String, Object>> now = a.get(e.getKey());
            int keep = now == null ? 0 : now.size();
            List<Map<String, Object>> was = e.getValue();
            for (int i = keep; i < was.size(); i++) deleted.add(was.get(i));
        }
        return new TableDiff(before.table(), inserted, deleted, updated);
    }

    /** Every table of {@code before}, diffed against the same-named table of {@code after}, in {@code before}'s order. */
    public static List<TableDiff> all(Map<String, TableSnapshot> before, Map<String, TableSnapshot> after) {
        List<TableDiff> out = new ArrayList<>();
        for (Map.Entry<String, TableSnapshot> e : before.entrySet()) {
            TableSnapshot later = after.get(e.getKey());
            if (later == null) throw new DbException("No current snapshot of " + e.getKey());
            out.add(table(e.getValue(), later));
        }
        return out;
    }

    private static List<String> changed(Map<String, Object> was, Map<String, Object> now, Set<String> cols) {
        List<String> out = new ArrayList<>();
        for (String c : cols) {
            if (!TableSnapshot.norm(was, c).equals(TableSnapshot.norm(now, c))) out.add(c);
        }
        return out;
    }

    /** Short, masked text of a few rows for a failure message. */
    static String sample(List<Map<String, Object>> rows, int max) {
        List<Map<String, Object>> show = new ArrayList<>();
        for (int i = 0; i < rows.size() && i < max; i++) show.add(new LinkedHashMap<>(rows.get(i)));
        return show.toString() + (rows.size() > max ? " … (" + (rows.size() - max) + " more)" : "");
    }
}

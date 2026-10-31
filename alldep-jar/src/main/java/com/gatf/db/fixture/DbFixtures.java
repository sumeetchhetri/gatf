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

import com.gatf.db.DbException;
import com.gatf.db.DbProvider;

/**
 * Δ201: seed, restore, teardown, snapshot and diff for one data source, through a {@link StoreDialect} over the
 * {@link DbProvider} SPI. No Selenium, Grizzly or run-context types: the run-time glue is {@link DbSteps}.
 *
 * <ul>
 * <li><b>seed</b> records each fixture table's rows first (the <i>pre-seed</i> state, once per table), writes the
 *     fixture, then records the <i>seeded</i> state;</li>
 * <li><b>restore</b> puts the listed (default: all seeded) tables back to the seeded state;</li>
 * <li><b>teardown</b> puts every seeded table back to its pre-seed state and forgets the fixture.</li>
 * </ul>
 * A restore is a row-level diff applied in reverse: rows inserted since are deleted (tables in reverse seed order,
 * for foreign keys), changed rows are updated back, deleted rows are re-inserted; a keyless table is emptied and
 * refilled. The result is checked with a fresh snapshot, so "restored" is proven, not assumed.
 *
 * <p>Every write first passes {@link WriteGuard}: {@code allowWrites} on the data source, and never under a
 * protected profile.
 */
public final class DbFixtures {

    /** What a data source has been seeded with (kept across steps by {@link DbSteps}). */
    public static final class State {
        final Map<String, TableSnapshot> preSeed = new LinkedHashMap<>();
        final Map<String, TableSnapshot> seeded = new LinkedHashMap<>();

        /** Seeded tables, in seed order. */
        public synchronized List<String> tables() {
            List<String> out = new ArrayList<>();
            for (TableSnapshot t : seeded.values()) out.add(t.table());
            return out;
        }

        public synchronized boolean isEmpty() {
            return seeded.isEmpty();
        }
    }

    private final DbProvider provider;
    private final StoreDialect dialect;
    private final String dsn;
    private final boolean allowWrites;
    private final String profile;
    private final boolean profileProtected;
    private boolean compareTtl;

    public DbFixtures(DbProvider provider, String dsn, boolean allowWrites, String profile, boolean profileProtected) {
        this(provider, StoreDialect.of(provider), dsn, allowWrites, profile, profileProtected);
    }

    DbFixtures(DbProvider provider, StoreDialect dialect, String dsn, boolean allowWrites, String profile, boolean profileProtected) {
        this.provider = provider;
        this.dialect = dialect;
        this.dsn = dsn;
        this.allowWrites = allowWrites;
        this.profile = profile;
        this.profileProtected = profileProtected;
    }

    /** Δ219: {@link #diff} also reports a Redis key's TTL change (the data source's {@code compareTtl}). */
    public DbFixtures compareTtl(boolean on) {
        this.compareTtl = on;
        return this;
    }

    private void guard(String action) {
        WriteGuard.check(action, dsn, allowWrites, profile, profileProtected);
    }

    /** Δ221: whether the store's table names ignore case (its dialect's {@code namesIgnoreCase}: SQL, Cassandra). */
    public boolean namesIgnoreCase() {
        return dialect.namesIgnoreCase();
    }

    /** Δ221: a table listed twice in one step (Users,users counts twice only where names ignore case). */
    private void distinct(List<TableSpec> tables) {
        try {
            TableSpec.checkDistinct(tables, dialect.namesIgnoreCase());
        } catch (IllegalArgumentException e) {
            throw new DbException(e.getMessage());
        }
    }

    private String k(String table) {
        return dialect.namesIgnoreCase() ? table.toLowerCase(Locale.ROOT) : table;   // Δ213: Redis keys etc. are case-sensitive
    }

    /**
     * Writes {@code fixture}. {@code extra} names more tables to track (for a {@code .sql} fixture whose statements
     * aren't all {@code INSERT INTO <table>}) and explicit keys. Returns a one-line summary.
     */
    public String seed(State st, Fixture fixture, List<TableSpec> extra) {
        guard("db seed");
        distinct(extra);
        Map<String, TableSpec> tables = new LinkedHashMap<>();
        for (String t : fixture.tables()) tables.put(k(t), new TableSpec(t, null));
        for (TableSpec t : extra) tables.put(k(t.table), t);
        synchronized (st) {
            for (TableSpec t : tables.values()) {
                if (!st.preSeed.containsKey(k(t.table))) {
                    st.preSeed.put(k(t.table), dialect.snapshot(provider, t.table, t.key));
                }
            }
            List<TableSnapshot> tracked = new ArrayList<>();   // Δ219: tables derived from the tracked ones
            for (TableSnapshot t : st.preSeed.values()) if (t.meta(TableSnapshot.DERIVED_FROM) == null) tracked.add(t);
            for (TableSnapshot d : dialect.derived(provider, tracked)) {
                if (!st.preSeed.containsKey(k(d.table()))) st.preSeed.put(k(d.table()), d);
            }
            int rows = 0;
            int stmts = 0;
            List<Map<String, Object>> batch = new ArrayList<>();   // Δ213: consecutive rows of one table go as one batch
            String batchTable = null;
            for (Fixture.Op op : fixture.ops()) {
                if (op.isStatement() || batchTable != null && !batchTable.equals(op.table)) {
                    if (!batch.isEmpty()) dialect.insertAll(provider, batchTable, batch);
                    batch = new ArrayList<>();
                    batchTable = null;
                }
                if (op.isStatement()) {
                    dialect.statement(provider, op.statement);
                    stmts++;
                } else {
                    batchTable = op.table;
                    batch.add(op.row);
                    rows++;
                }
            }
            if (!batch.isEmpty()) dialect.insertAll(provider, batchTable, batch);
            for (TableSpec t : tables.values()) {
                TableSnapshot pre = st.preSeed.get(k(t.table));
                st.seeded.put(k(t.table), dialect.again(provider, pre));
            }
            for (Map.Entry<String, TableSnapshot> e : st.preSeed.entrySet()) {   // Δ219: derived tables follow every seed
                if (e.getValue().meta(TableSnapshot.DERIVED_FROM) != null) st.seeded.put(e.getKey(), dialect.again(provider, e.getValue()));
            }
            return "seeded " + fixture.source() + " into " + dsn + ": " + rows + " row(s)"
                    + (stmts > 0 ? ", " + stmts + " statement(s)" : "") + "; tracking " + names(tables.values());
        }
    }

    /** Resets {@code tables} (empty = every seeded table) to the seeded state. */
    public String restore(State st, List<TableSpec> tables) {
        guard("db restore");
        distinct(tables);
        synchronized (st) {
            if (st.seeded.isEmpty()) throw new DbException("db restore on " + dsn + ": nothing was seeded on this data source");
            Map<String, TableSnapshot> targets = new LinkedHashMap<>();
            if (tables == null || tables.isEmpty()) {
                targets.putAll(st.seeded);
            } else {
                Map<String, TableSnapshot> picked = new LinkedHashMap<>();
                for (TableSpec t : tables) {
                    TableSnapshot s = st.seeded.get(k(t.table));
                    if (s == null) throw new DbException("db restore on " + dsn + ": table " + t.table + " was not seeded (seeded: " + st.tables() + ")");
                    picked.put(k(t.table), s);
                }
                for (Map.Entry<String, TableSnapshot> e : st.seeded.entrySet()) {   // Δ219: a label brings its relationships,
                    Object of = e.getValue().meta(TableSnapshot.DERIVED_FROM);                // both ways
                    if (of == null) continue;
                    boolean touches = picked.containsKey(k(String.valueOf(of)));
                    Object ends = e.getValue().meta(TableSnapshot.ENDS);
                    if (ends instanceof Map) for (Object l : ((Map<?, ?>) ends).keySet()) touches |= picked.containsKey(k(String.valueOf(l)));
                    if (touches) picked.put(e.getKey(), e.getValue());
                }
                for (Map.Entry<String, TableSnapshot> e : st.seeded.entrySet()) {   // keep seed order
                    if (picked.containsKey(e.getKey())) targets.put(e.getKey(), e.getValue());
                }
            }
            int[] n = restoreTo(new ArrayList<>(targets.values()));
            return "restored " + names(targets.values()) + " on " + dsn + " to the seeded state (" + summary(n) + ")";
        }
    }

    /** Puts every seeded table back to its pre-seed state and forgets the fixture. */
    public String teardown(State st) {
        synchronized (st) {
            if (st.preSeed.isEmpty()) return "teardown on " + dsn + ": nothing was seeded";
            guard("db teardown");
            List<TableSnapshot> targets = new ArrayList<>(st.preSeed.values());
            int[] n = restoreTo(targets);
            String tables = names(targets);
            List<String> dropped = new ArrayList<>();   // Δ219: an index the seed created goes too, never a pre-existing one
            for (TableSnapshot t : targets) {
                TableSnapshot seeded = st.seeded.get(k(t.table()));
                boolean created = Boolean.TRUE.equals(t.meta(TableSnapshot.MISSING))
                        && seeded != null && !Boolean.TRUE.equals(seeded.meta(TableSnapshot.MISSING));
                if (created && dialect.dropCreated(provider, t)) dropped.add(t.table());
            }
            st.preSeed.clear();
            st.seeded.clear();
            return "tore down " + tables + " on " + dsn + " to the pre-seed state (" + summary(n) + ")"
                    + (dropped.isEmpty() ? "" : "; dropped " + dropped + ", created by the seed");
        }
    }

    /** Read-only: the current rows of {@code tables}. */
    public Map<String, TableSnapshot> snapshot(List<TableSpec> tables) {
        if (tables == null || tables.isEmpty()) throw new DbException("db snapshot needs at least one table");
        distinct(tables);
        Map<String, TableSnapshot> out = new LinkedHashMap<>();
        for (TableSpec t : tables) out.put(t.table, dialect.snapshot(provider, t.table, t.key));
        for (TableSnapshot d : dialect.derived(provider, new ArrayList<>(out.values()))) out.put(d.table(), d);   // Δ219
        return Collections.unmodifiableMap(out);
    }

    /** Read-only: {@code before} against the tables' current rows, by {@code before}'s keys. */
    public List<DbDiff.TableDiff> diff(Map<String, TableSnapshot> before) {
        Map<String, TableSnapshot> now = new LinkedHashMap<>();
        for (Map.Entry<String, TableSnapshot> e : before.entrySet()) {
            now.put(e.getKey(), dialect.again(provider, e.getValue()));
        }
        return DbDiff.all(before, now, compareTtl);
    }

    /**
     * {inserted rows removed, rows updated back, rows re-inserted}. The order keeps foreign keys valid at every step:
     * re-insert deleted rows (parents first), update changed rows back (parents first), then delete the rows inserted
     * since (children first; by then nothing restored points at them). A keyless table is emptied and refilled in the
     * delete pass. Generated columns are never written. Not one transaction (the SPI has none): a restore that stops
     * part-way can simply be run again, as it works from a fresh diff.
     */
    private int[] restoreTo(List<TableSnapshot> tables) {
        List<TableSnapshot> targets = new ArrayList<>();   // Δ219: derived tables (relationships) after every table they join
        for (TableSnapshot t : tables) if (t.meta(TableSnapshot.DERIVED_FROM) == null) targets.add(t);
        for (TableSnapshot t : tables) if (t.meta(TableSnapshot.DERIVED_FROM) != null) targets.add(t);
        for (TableSnapshot t : targets) dialect.prepareRestore(provider, t);
        List<DbDiff.TableDiff> diffs = new ArrayList<>();
        for (TableSnapshot t : targets) diffs.add(DbDiff.table(view(t), view(dialect.again(provider, t))));
        int[] n = new int[3];
        for (int i = 0; i < targets.size(); i++) {   // 1. re-insert deleted rows, parents first
            TableSnapshot t = targets.get(i);
            if (!t.hasKey() && !derived(t)) continue;
            List<Map<String, Object>> back = new ArrayList<>();
            for (Map<String, Object> row : diffs.get(i).deleted) {
                back.add(t.writable(row));
                n[2]++;
            }
            if (!back.isEmpty()) dialect.insertAll(provider, t.table(), back);
        }
        for (int i = 0; i < targets.size(); i++) {   // 2. update changed rows back
            TableSnapshot t = targets.get(i);
            for (DbDiff.Change c : diffs.get(i).updated) {
                List<String> cols = t.writable(c.columns);
                if (!cols.isEmpty()) dialect.update(provider, t.table(), t.key(), cols, c.before);
                n[1]++;
            }
        }
        for (int i = targets.size() - 1; i >= 0; i--) {   // 3. delete inserted rows, children first
            TableSnapshot t = targets.get(i);
            DbDiff.TableDiff d = diffs.get(i);
            if (d.isEmpty()) continue;
            if (!t.hasKey() && !derived(t)) {
                dialect.deleteAll(provider, t.table());
                List<Map<String, Object>> refill = new ArrayList<>();
                for (Map<String, Object> row : t.rows()) refill.add(t.writable(row));
                if (!refill.isEmpty()) dialect.insertAll(provider, t.table(), refill);
                n[0] += d.inserted.size();
                n[2] += d.deleted.size();
                continue;
            }
            for (Map<String, Object> row : d.inserted) {
                dialect.delete(provider, t.table(), t.key(), row);
                n[0]++;
            }
        }
        List<TableSnapshot> expected = new ArrayList<>();
        for (TableSnapshot t : targets) {   // Δ219: TTLs; a key whose recorded TTL has run out is expected gone
            expected.add(dialect.restoreMeta(provider, t) ? t : t.withRows(List.of()).withMeta(TableSnapshot.EXPIRES_AT, null));
        }
        for (TableSnapshot t : expected) {
            DbDiff.TableDiff left = DbDiff.table(view(t), view(dialect.again(provider, t)), true);
            if (!left.isEmpty()) {
                throw new DbException("Could not restore " + t.table() + " on " + dsn + " (" + left
                        + " still differ; an identity column GENERATED ALWAYS, a trigger or another writer may be changing it)");
            }
        }
        return n;
    }

    private static boolean derived(TableSnapshot t) {
        return t.meta(TableSnapshot.DERIVED_FROM) != null;
    }

    /**
     * Δ219: a derived table (Neo4j relationships) is restored as a multiset of whole rows: re-create what is missing,
     * delete what was added, one row at a time. Parallel relationships share a key, so a keyed "update" could rewrite
     * the wrong one.
     */
    private static TableSnapshot view(TableSnapshot t) {
        return derived(t) ? t.keyless() : t;
    }

    private static String summary(int[] n) {
        return n[0] + " removed, " + n[1] + " updated back, " + n[2] + " re-inserted";
    }

    private static String names(Iterable<?> items) {
        List<String> out = new ArrayList<>();
        for (Object o : items) out.add(o instanceof TableSpec ? ((TableSpec) o).table : ((TableSnapshot) o).table());
        return out.toString();
    }
}

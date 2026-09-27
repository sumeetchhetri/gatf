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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

import com.gatf.db.DbException;
import com.gatf.db.DbMask;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;

/**
 * Δ185: one database assertion ready to run: the query (never templated: values reach it only as binds), the binds,
 * the expectations and the polling window. {@link #run} goes through the Δ184 {@link DbProvider} SPI only, always
 * read-only ({@link DbQuery#readOnly()}: JDBC runs a single read in a read-only transaction that is rolled back,
 * Mongo runs find/aggregate without $out/$merge), so any provider added later (Tier 5) gets assertions as is.
 * <p>
 * Polling: with {@code within}, the query is re-run every {@code poll} until the expectations hold or the window ends;
 * a query error ends it at once (a broken query is not "not yet consistent").
 */
public final class DbCheck {

    /** Rows fetched at most; more fails the check (narrow the query), so a stray SELECT * can't exhaust memory. */
    public static final int MAX_FETCH = 10_000;

    /** Rows shown in the report by default. */
    public static final int DEFAULT_SHOW_ROWS = 5;

    /** Sleeps between polls; replaced in tests. */
    public interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    private final String name;
    private final String dataSource;
    private final String target;
    private final String query;
    private final Function<String, Optional<Object>> binds;
    private final DbExpect expect;
    private final long withinMs;
    private final long pollMs;
    private final int showRows;
    private final UnaryOperator<String> templater;

    private DbCheck(Builder b) {
        this.name = b.name;
        this.dataSource = b.dataSource;
        this.target = b.target == null || b.target.trim().isEmpty() ? null : b.target.trim();
        this.query = b.query;
        this.binds = b.binds;
        this.expect = b.expect;
        this.withinMs = b.withinMs;
        this.pollMs = DbDuration.poll(b.withinMs, b.pollMs);
        this.showRows = b.showRows < 0 ? DEFAULT_SHOW_ROWS : b.showRows;
        this.templater = b.templater;
    }

    public static Builder builder(String dataSource, String query, DbExpect expect) {
        return new Builder(dataSource, query, expect);
    }

    public String dataSource() { return dataSource; }
    public String target() { return target; }
    public long withinMs() { return withinMs; }
    public long pollMs() { return pollMs; }

    public DbCheckResult run(DbProvider provider) {
        return run(provider, System::currentTimeMillis, Thread::sleep);
    }

    public DbCheckResult run(DbProvider provider, LongSupplier clock, Sleeper sleeper) {
        Map<String, String> used = Collections.synchronizedMap(new LinkedHashMap<>());
        Function<String, Optional<Object>> recording = n -> {
            Optional<Object> v = binds == null ? Optional.empty() : binds.apply(n);
            if (v != null && v.isPresent()) {
                Object o = v.get();
                used.put(n, o == DbValues.NULL || o == null ? "null" : DbMask.bindPreview(o));   // the card's "masked binds": type and length, never the value
            }
            return v == null ? Optional.empty() : v;
        };
        long t0 = clock.getAsLong();
        long deadline = t0 + withinMs;
        int attempts = 0;
        DbResult last = null;
        List<String> fails = new ArrayList<>();
        String message;
        if (provider == null) {
            return result(used, null, t0, clock, 0, false, "data source " + dataSource + " has no database provider", fails);
        }
        String effect = sideEffect(query, target);
        if (effect != null) {
            return result(used, null, t0, clock, 0, false, "query refused: " + effect, fails);
        }
        while (true) {
            attempts++;
            try {
                DbQuery.Builder q = DbQuery.of(query).named(recording).strict(true).readOnly(true).maxRows(MAX_FETCH + 1);
                if (target != null) q.target(target);
                last = provider.query(q.build());
            } catch (Throwable e) {   // DbException is an AssertionError; a driver may throw anything
                if (e instanceof VirtualMachineError) throw (VirtualMachineError) e;
                String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                return result(used, last, t0, clock, attempts, false, "query failed: " + why, Collections.emptyList());
            }
            if (last.size() > MAX_FETCH) {
                return result(used, last, t0, clock, attempts, false,
                        "the query returned more than " + MAX_FETCH + " rows; narrow it (WHERE, LIMIT, a count)", Collections.emptyList());
            }
            fails = expect.evaluate(last, templater);
            if (fails.isEmpty()) {
                return result(used, last, t0, clock, attempts, true, null, fails);
            }
            long now = clock.getAsLong();
            if (withinMs <= 0 || now >= deadline) break;
            try {
                sleeper.sleep(Math.max(1, Math.min(pollMs, deadline - now)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return result(used, last, t0, clock, attempts, false, "interrupted while polling: " + String.join("; ", fails), fails);
            }
        }
        message = withinMs > 0
                ? "not satisfied within " + DbDuration.show(withinMs) + " (" + attempts + " attempts): " + String.join("; ", fails)
                : String.join("; ", fails);
        return result(used, last, t0, clock, attempts, false, message, fails);
    }

    /** SQL only (no collection): a known side-effecting function makes the check fail before it runs; else null. */
    static String sideEffect(String query, String target) {
        if (target != null && !target.trim().isEmpty()) return null;
        String f = com.gatf.db.SqlSideEffects.find(query);
        return f == null ? null : "read-only assertions don't call side-effecting functions (" + f + ")";
    }

    private DbCheckResult result(Map<String, String> used, DbResult last, long t0, LongSupplier clock, int attempts,
            boolean passed, String message, List<String> fails) {
        List<String> exp = expect.describe();
        if (withinMs > 0) exp = append(exp, "within " + DbDuration.show(withinMs) + " poll " + DbDuration.show(pollMs));
        return new DbCheckResult(name, dataSource, target, query, used, exp, last, showRows, clock.getAsLong() - t0, attempts,
                withinMs, passed, message, fails);
    }

    private static List<String> append(List<String> l, String s) {
        List<String> out = new ArrayList<>(l);
        out.add(s);
        return out;
    }

    @Override
    public String toString() {
        return "DbCheck[" + dataSource + " " + DbMask.mask(query) + (target != null ? " on " + target : "") + " " + expect + "]";
    }

    public static final class Builder {
        private String name;
        private final String dataSource;
        private String target;
        private final String query;
        private Function<String, Optional<Object>> binds;
        private final DbExpect expect;
        private long withinMs;
        private long pollMs;
        private int showRows = -1;
        private UnaryOperator<String> templater;

        private Builder(String dataSource, String query, DbExpect expect) {
            if (dataSource == null || dataSource.trim().isEmpty()) throw new DbException("a database assertion needs a dataSource");
            if (query == null || query.trim().isEmpty()) throw new DbException("a database assertion needs a query");
            if (expect == null) throw new DbException("a database assertion needs expectations");
            this.dataSource = dataSource.trim();
            this.query = query;
            this.expect = expect;
        }

        public Builder name(String v) { this.name = v; return this; }
        public Builder target(String v) { this.target = v; return this; }
        public Builder binds(Function<String, Optional<Object>> v) { this.binds = v; return this; }
        public Builder within(long ms, long pollMs) { this.withinMs = Math.max(0, ms); this.pollMs = pollMs; return this; }
        public Builder showRows(int v) { this.showRows = v; return this; }
        public Builder templater(UnaryOperator<String> v) { this.templater = v; return this; }

        public DbCheck build() {
            return new DbCheck(this);
        }
    }
}

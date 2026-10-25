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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.dataprovider.GatfTestDataSourceHook;
import com.gatf.executor.dataprovider.TestDataSource;
import com.gatf.executor.env.EnvProfiles;

/**
 * Δ201: run-time glue between the run context and {@link DbFixtures}: the seleasy {@code db seed|restore|teardown|
 * snapshot|diff} steps (generated code calls {@link #run}) and fixture data-source hooks ({@link #runHook}: per suite
 * with {@code executeOnStart} / {@code executeOnShutdown}, per case through {@code preExecutionDataSourceHookName} /
 * {@code postExecutionDataSourceHookName}).
 *
 * <p>Seeded state is kept per run context and data source, so a seleasy script and an API case in the same run see
 * the same fixture. Snapshots are kept per owner (the running script) and name.
 */
public final class DbSteps {

    private static final Map<Object, Map<String, DbFixtures.State>> STATES = new WeakHashMap<>();
    private static final Map<Object, Map<String, Snapshot>> SNAPSHOTS = new WeakHashMap<>();

    private static final class Snapshot {
        final String dsn;
        final Map<String, TableSnapshot> tables;

        Snapshot(String dsn, Map<String, TableSnapshot> tables) {
            this.dsn = dsn;
            this.tables = tables;
        }
    }

    private DbSteps() {
    }

    /**
     * One seleasy step. {@code args} are key/value pairs: {@code dsn}, {@code file}, {@code into}, {@code tables},
     * {@code name}, {@code expect}. Returns a one-line summary for the trace; throws (an {@code AssertionError}) on
     * any failure, a refused write or an unmet diff.
     */
    public static String run(AcceptanceTestContext ctx, Object owner, String verb, String[] args) {
        Map<String, String> a = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) a.put(args[i], args[i + 1]);
        switch (verb) {
        case "seed": {
            List<TableSpec> extra = TableSpec.parseList(a.get("tables"));
            return fixtures(ctx, a.get("dsn")).seed(state(ctx, a.get("dsn")), load(ctx, a.get("file"), a.get("into")), extra);
        }
        case "restore":
            return fixtures(ctx, a.get("dsn")).restore(state(ctx, a.get("dsn")), TableSpec.parseList(a.get("tables")));
        case "teardown":
            return fixtures(ctx, a.get("dsn")).teardown(state(ctx, a.get("dsn")));
        case "snapshot": {
            String name = a.get("name");
            Map<String, TableSnapshot> s = fixtures(ctx, a.get("dsn")).snapshot(TableSpec.parseList(a.get("tables")));
            synchronized (SNAPSHOTS) {
                SNAPSHOTS.computeIfAbsent(owner, o -> new HashMap<>()).put(name, new Snapshot(a.get("dsn"), s));
            }
            int rows = 0;
            for (TableSnapshot t : s.values()) rows += t.rows().size();
            return "snapshot " + name + " of " + s.keySet() + " on " + a.get("dsn") + " (" + rows + " row(s))";
        }
        case "diff": {
            String name = a.get("name");
            Snapshot snap;
            synchronized (SNAPSHOTS) {
                Map<String, Snapshot> m = SNAPSHOTS.get(owner);
                snap = m == null ? null : m.get(name);
            }
            if (snap == null) throw new DbException("db diff: no snapshot named " + name + " (take one with db snapshot ... as " + name + ")");
            DiffExpect expect = DiffExpect.parse(a.get("expect"));
            DbFixtures f = fixtures(ctx, snap.dsn);
            try {
                expect.checkDistinct(f.namesIgnoreCase());   // Δ221: a case variant is a second table only on a case-sensitive store
            } catch (IllegalArgumentException e) {
                throw new DbException(e.getMessage());
            }
            List<DbDiff.TableDiff> diffs = f.diff(snap.tables);
            List<String> bad = expect.check(diffs, f.namesIgnoreCase());
            if (!bad.isEmpty()) {
                throw new DbException("db diff " + name + " on " + snap.dsn + ": " + String.join("; ", bad));
            }
            return "db diff " + name + " on " + snap.dsn + " as expected: " + diffs;
        }
        default:
            throw new DbException("db: unknown step " + verb);
        }
    }

    /** Validates a fixture hook's settings at load time. */
    public static void checkHook(GatfTestDataSourceHook h) {
        String verb = h.getFixture() == null ? "" : h.getFixture().trim().toLowerCase(Locale.ROOT);
        if (!verb.equals("seed") && !verb.equals("restore") && !verb.equals("teardown")) {
            throw new DbException("DataSourceHook " + h.getHookName() + ": fixture must be seed, restore or teardown, got '" + h.getFixture() + "'");
        }
        if (h.getQueryStrs() != null && h.getQueryStrs().length > 0) {
            throw new DbException("DataSourceHook " + h.getHookName() + ": a fixture hook takes fixtureFiles, not queryStrs (use a separate hook for the queries)");
        }
        if (verb.equals("seed") && (h.getFixtureFiles() == null || h.getFixtureFiles().length == 0)) {
            throw new DbException("DataSourceHook " + h.getHookName() + ": a seed fixture needs fixtureFiles");
        }
        TableSpec.parseList(h.getFixtureTables());
    }

    /** A fixture hook: seed every file in order, or restore / tear down. Returns a summary for the log. */
    public static String runHook(AcceptanceTestContext ctx, GatfTestDataSourceHook h) {
        checkHook(h);
        String verb = h.getFixture().trim().toLowerCase(Locale.ROOT);
        String dsn = h.getDataSourceName();
        List<TableSpec> tables = TableSpec.parseList(h.getFixtureTables());
        DbFixtures f = fixtures(ctx, dsn);
        if (verb.equals("seed")) {
            List<String> out = new ArrayList<>();
            String[] files = h.getFixtureFiles();
            for (int i = 0; i < files.length; i++) {
                out.add(f.seed(state(ctx, dsn), load(ctx, files[i], null), i == files.length - 1 ? tables : new ArrayList<>()));
            }
            return "hook " + h.getHookName() + ": " + String.join("; ", out);
        }
        if (verb.equals("restore")) return "hook " + h.getHookName() + ": " + f.restore(state(ctx, dsn), tables);
        return "hook " + h.getHookName() + ": " + f.teardown(state(ctx, dsn));
    }

    private static DbFixtures.State state(AcceptanceTestContext ctx, String dsn) {
        synchronized (STATES) {
            return STATES.computeIfAbsent(ctx, c -> new LinkedHashMap<>()).computeIfAbsent(dsn, d -> new DbFixtures.State());
        }
    }

    private static DbFixtures fixtures(AcceptanceTestContext ctx, String dsn) {
        if (ctx == null) throw new DbException("db steps need a run context");
        if (dsn == null || dsn.trim().isEmpty()) throw new DbException("db: a data source name is required");
        TestDataSource tds = ctx.getDSN(dsn);
        if (tds == null) throw new DbException("db: no data source named " + dsn);
        DbProvider p = tds.getDbProvider();
        GatfExecutorConfig c = ctx.getGatfExecutorConfig();
        String profile = c != null && c.getActiveProfile() != null ? c.getActiveProfile() : EnvProfiles.active();
        boolean prot = (c != null && c.isActiveProfileProtected()) || EnvProfiles.activeProtected();
        return new DbFixtures(p, dsn, tds.isAllowWrites(), profile, prot).compareTtl(tds.isCompareTtl());   // Δ219
    }

    private static Fixture load(AcceptanceTestContext ctx, String path, String into) {
        if (path == null || path.trim().isEmpty()) throw new DbException("db seed: a fixture file is required");
        File f = ctx.getResourceFile(path.trim());
        if (f == null || !f.isFile()) throw new DbException("db seed: fixture file not found: " + path);
        try {
            return FixtureLoader.parse(f.getName(), new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), into);
        } catch (IOException e) {
            throw new DbException("db seed: can't read " + path + ": " + e.getMessage());
        }
    }

    /** Test hook: forget every seeded state and snapshot. */
    static void reset() {
        synchronized (STATES) { STATES.clear(); }
        synchronized (SNAPSHOTS) { SNAPSHOTS.clear(); }
    }
}

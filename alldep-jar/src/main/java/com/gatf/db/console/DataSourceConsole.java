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
package com.gatf.db.console;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.gatf.db.DbMask;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;
import com.gatf.db.SqlKind;
import com.gatf.executor.dataprovider.GatfTestDataSource;
import com.gatf.executor.dataprovider.MongoDBTestDataSource;
import com.gatf.executor.dataprovider.SQLDatabaseTestDataSource;
import com.gatf.executor.dataprovider.TestDataSource;
import com.gatf.secret.Redactor;

/**
 * Δ201: the data-source panel's back end, without Grizzly types: list the configured data sources, test a
 * connection, and run a read-only query.
 *
 * <ul>
 * <li>No password ever leaves: the list says only {@code hasPassword}, URLs go through {@link DbMask}, and every
 *     error message is masked with {@link DbMask}, {@link Redactor} and the data source's own secret arguments.</li>
 * <li>The query console runs a single SELECT (JDBC: {@link SqlKind#isReadOnlySafe}, then the provider's read-only,
 *     rolled-back transaction; MongoDB: find / aggregate without {@code $out} / {@code $merge}), with a row cap
 *     ({@link #MAX_ROWS}) and a timeout ({@link #MAX_TIMEOUT_SEC}).</li>
 * <li>Each call opens the data source with a pool of one and closes it.</li>
 * </ul>
 */
public final class DataSourceConsole {

    public static final int DEFAULT_ROWS = 100;
    public static final int MAX_ROWS = 500;
    public static final int DEFAULT_TIMEOUT_SEC = 10;
    public static final int MAX_TIMEOUT_SEC = 60;
    /** A longer text cell is cut (the console is for looking, not for exporting). */
    public static final int MAX_CELL_CHARS = 2000;
    /** Console calls in flight at once; more get a "busy" answer instead of another thread. */
    public static final int MAX_CONCURRENT = 4;

    private static final java.util.concurrent.Semaphore SLOTS = new java.util.concurrent.Semaphore(MAX_CONCURRENT);

    /**
     * Functions with side effects outside the rolled-back transaction (files, sequences, sessions, the OS, other
     * databases), across H2, PostgreSQL, MySQL, SQL Server and Oracle. {@code SqlKind.isReadOnlySafe} can't see inside
     * functions, so the console refuses these by name. Best effort: point the console at a read-only database user.
     */
    static final java.util.Set<String> SIDE_EFFECT_FUNCTIONS = java.util.Set.of(
            "csvwrite", "csvread", "file_write", "file_read", "link_schema", "runscript", "script", "set", "nextval",
            "setval", "currval", "lastval", "gen_id", "load_file", "sys_exec", "sys_eval", "pg_read_file",
            "pg_read_binary_file", "pg_ls_dir", "pg_stat_file", "pg_write_file", "lo_import", "lo_export", "lo_from_bytea",
            "lo_put", "lo_create", "lo_unlink", "dblink", "dblink_exec", "dblink_connect", "set_config",
            "pg_terminate_backend", "pg_cancel_backend", "pg_reload_conf", "pg_advisory_lock", "xp_cmdshell",
            "openrowset", "opendatasource", "openquery", "utl_file", "utl_http", "utl_tcp", "dbms_lock", "dbms_pipe",
            "dbms_scheduler", "dbms_java", "java_call", "shutdown");

    /** Opens a configured data source (a run context's class loader, or the UI's). */
    public interface Opener {
        TestDataSource open(GatfTestDataSource ds) throws Exception;
    }

    private static final java.util.regex.Pattern USERINFO_GREEDY = java.util.regex.Pattern.compile("(?i)([a-z][a-z0-9+.\\-]*://[^/:@\\s]*:)[^/\\s]*@");

    private DataSourceConsole() {
    }

    /**
     * Opens a configured data source the way a run does ({@code AcceptanceTestContext.handleDataSources}), with a
     * pool of one and no run context; drivers load through {@code cl} (the project's, when the UI has one).
     */
    public static Opener opener(ClassLoader cl) {
        return ds -> {
            ClassLoader loader = cl != null ? cl : DataSourceConsole.class.getClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            TestDataSource t;
            String k = kind(ds);
            if (k.equals("jdbc")) {
                SQLDatabaseTestDataSource s = new SQLDatabaseTestDataSource();
                s.setQueryTimeoutSec(ds.getQueryTimeoutSec());
                t = s;
            } else if (k.equals("mongo")) {
                t = new MongoDBTestDataSource();
            } else {
                Class<?> c = Class.forName(ds.getDataSourceClass(), true, loader);
                if (!TestDataSource.class.isAssignableFrom(c)) throw new IllegalArgumentException("DataSource class should extend the TestDataSource class");
                t = (TestDataSource) c.getDeclaredConstructor().newInstance();
            }
            if (ds.getArgs() == null || ds.getArgs().length == 0) throw new IllegalArgumentException("DataSource args not defined");
            t.setClassName(ds.getDataSourceClass());
            String[] args = ds.getArgs().clone();   // ${secret:...} refs resolve (and register with the Redactor) here, as in a run
            for (int i = 0; i < args.length; i++) if (args[i] != null) args[i] = com.gatf.secret.Secrets.expand(args[i]);
            t.setArgs(args);
            t.setDataSourceName(ds.getDataSourceName());
            t.setPoolSize(1);
            t.setNewResourceCheckoutTimeMs(ds.getNewResourceCheckoutTimeMs());
            t.init();
            return t;
        };
    }

    /**
     * {@code jdbc}, {@code mongo}, a built-in store kind (Δ213: {@code cassandra}, {@code redis}, {@code valkey}, or a
     * {@code StoreTestDataSource}'s kind argument such as {@code elasticsearch}) or {@code custom}, from the configured
     * class. Only jdbc and mongo run in the query console; the store kinds are shown so a list tells them apart.
     */
    public static String kind(GatfTestDataSource ds) {
        String c = ds.getDataSourceClass();
        if (SQLDatabaseTestDataSource.class.getCanonicalName().equals(c)) return "jdbc";
        if (MongoDBTestDataSource.class.getCanonicalName().equals(c)) return "mongo";
        if (com.gatf.executor.dataprovider.CassandraTestDataSource.class.getCanonicalName().equals(c)) return "cassandra";   // Δ213
        if (com.gatf.executor.dataprovider.RedisTestDataSource.class.getCanonicalName().equals(c)) return "redis";   // Δ213
        if (com.gatf.executor.dataprovider.ValkeyTestDataSource.class.getCanonicalName().equals(c)) return "valkey";   // Δ213
        if (com.gatf.executor.dataprovider.StoreTestDataSource.class.getCanonicalName().equals(c)) {   // Δ213
            String[] a = ds.getArgs();
            String k = a != null && a.length > 0 && a[0] != null ? a[0].trim().toLowerCase(java.util.Locale.ROOT) : "";
            if (STORE_KINDS.contains(k)) return k;
        }
        return "custom";
    }

    /** Δ213: the built-in store kinds a StoreTestDataSource may name (shown as is; anything else is "custom"). */
    static final java.util.Set<String> STORE_KINDS = java.util.Set.of("cassandra", "redis", "valkey", "elasticsearch",
            "opensearch", "clickhouse", "dynamodb", "neo4j");

    /** One data source as the SPA shows it: no password, masked URL. */
    public static Map<String, Object> describe(GatfTestDataSource ds) {
        Map<String, Object> m = new LinkedHashMap<>();
        String kind = kind(ds);
        String[] a = ds.getArgs() == null ? new String[0] : ds.getArgs();
        m.put("name", ds.getDataSourceName());
        m.put("kind", kind);
        m.put("class", ds.getDataSourceClass());
        if (kind.equals("jdbc")) {
            m.put("url", a.length > 0 ? safe(ds, a[0]) : null);
            m.put("driver", a.length > 1 ? a[1] : null);
            m.put("user", a.length > 2 ? a[2] : null);
            m.put("hasPassword", a.length > 3 && a[3] != null && !a[3].trim().isEmpty());
        } else if (kind.equals("mongo")) {
            m.put("url", a.length > 2 ? safe(ds, "mongodb://" + a[0] + ":" + a[1] + "/" + a[2]) : null);
            m.put("user", a.length > 3 ? a[3] : null);
            m.put("hasPassword", a.length > 4 && a[4] != null && !a[4].trim().isEmpty());
        } else {
            m.put("url", null);
            m.put("hasPassword", null);
        }
        m.put("poolSize", ds.getPoolSize());
        m.put("allowWrites", ds.isAllowWrites());
        return m;
    }

    public static List<Map<String, Object>> list(List<GatfTestDataSource> all) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (all != null) for (GatfTestDataSource ds : all) out.add(describe(ds));
        return out;
    }

    public static GatfTestDataSource find(List<GatfTestDataSource> all, String name) {
        if (all != null && name != null) {
            for (GatfTestDataSource ds : all) if (name.equals(ds.getDataSourceName())) return ds;
        }
        return null;
    }

    /** {@code {ok, message, durationMs}}; the message never holds the password. */
    public static Map<String, Object> test(GatfTestDataSource ds, Opener opener, int timeoutSec) {
        long t0 = System.nanoTime();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", ds.getDataSourceName());
        try {
            String msg = withTimeout(timeout(timeoutSec), () -> {
                TestDataSource t = opener.open(ds);
                try {
                    DbProvider p = t.getDbProvider();
                    if (p == null) return "Opened (a custom data source: no query was run)";
                    ping(p);
                    return "Connected: " + p.describe();
                } finally {
                    t.destroy();
                }
            });
            out.put("ok", true);
            out.put("message", safe(ds, msg));
        } catch (Throwable e) {
            out.put("ok", false);
            out.put("message", safe(ds, message(e)));
        }
        out.put("durationMs", (System.nanoTime() - t0) / 1_000_000);
        return out;
    }

    /**
     * A read-only query: {@code {columns, rows, truncated, durationMs}} or {@code {error}} (with {@code refused: true}
     * for a statement that is not a single SELECT).
     */
    public static Map<String, Object> query(GatfTestDataSource ds, Opener opener, String text, String collection, Integer maxRows, Integer timeoutSec) {
        Map<String, Object> out = new LinkedHashMap<>();
        String kind = kind(ds);
        if (text == null || text.trim().isEmpty()) {
            out.put("error", "Enter a query");
            out.put("refused", true);
            return out;
        }
        if (kind.equals("jdbc") && !SqlKind.isReadOnlySafe(text)) {
            out.put("error", "The query console runs a single SELECT only (got " + SqlKind.of(text) + "); it never writes");
            out.put("refused", true);
            return out;
        }
        if (kind.equals("jdbc")) {
            String fn = sideEffect(text);
            if (fn != null) {
                out.put("error", "The query console refuses " + fn.toUpperCase(java.util.Locale.ROOT)
                        + ": it can change state or touch files outside the read-only transaction");
                out.put("refused", true);
                return out;
            }
        }
        if (kind.equals("mongo") && (collection == null || collection.trim().isEmpty())) {
            out.put("error", "Enter the collection to query");
            out.put("refused", true);
            return out;
        }
        if (!kind.equals("jdbc") && !kind.equals("mongo")) {   // Δ213: store kinds are listed but not queried here
            out.put("error", "The query console needs a jdbc or mongo data source" + (kind.equals("custom") ? ""
                    : " (" + kind + " data sources are checked with db steps and assertions)"));
            out.put("refused", true);
            return out;
        }
        int rows = maxRows == null || maxRows <= 0 ? DEFAULT_ROWS : Math.min(maxRows, MAX_ROWS);
        int tmo = timeout(timeoutSec);
        long t0 = System.nanoTime();
        try {
            DbResult r = withTimeout(tmo, () -> {
                TestDataSource t = opener.open(ds);
                try {
                    DbProvider p = t.getDbProvider();
                    if (p == null) throw new IllegalStateException("The data source has no DbProvider");
                    DbQuery.Builder q = DbQuery.of(text).readOnly(true).strict(false).maxRows(rows + 1).timeoutSec(tmo);
                    if (collection != null && !collection.trim().isEmpty()) q.target(collection.trim());
                    return p.query(q.build());
                } finally {
                    t.destroy();
                }
            });
            List<Map<String, Object>> outRows = new ArrayList<>();
            for (int i = 0; i < r.rows().size() && i < rows; i++) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (Map.Entry<String, Object> e : r.rows().get(i).entrySet()) row.put(e.getKey(), cell(ds, e.getValue()));
                outRows.add(row);
            }
            out.put("columns", r.columns());
            out.put("rows", outRows);
            out.put("truncated", r.rows().size() > rows);
            out.put("maxRows", rows);
        } catch (Throwable e) {
            out.put("error", safe(ds, message(e)));
        }
        out.put("durationMs", (System.nanoTime() - t0) / 1_000_000);
        return out;
    }

    /** The first side-effecting function (or {@code NEXT VALUE FOR}) the statement calls, or null. */
    static String sideEffect(String sql) {
        java.util.List<String> w = com.gatf.db.SqlScript.codeWords(sql);
        for (int i = 0; i < w.size(); i++) {
            String t = w.get(i);
            boolean call = i + 1 < w.size() && w.get(i + 1).equals("(");
            if (call && SIDE_EFFECT_FUNCTIONS.contains(t)) return t;
            if (t.startsWith("dbms_") || t.startsWith("utl_") || t.startsWith("xp_")) return t;
            if (t.equals("next") && i + 2 < w.size() && w.get(i + 1).equals("value") && w.get(i + 2).equals("for")) return "next value for";
            if (t.equals("outfile") || t.equals("dumpfile")) return "into " + t;
        }
        return null;
    }

    private static void ping(DbProvider p) {
        if ("mongo".equals(p.kind())) {
            p.query(DbQuery.of("{}").target("__gatf_ping__").readOnly(true).maxRows(1).build());
        }
        // JDBC: open() already checked a connection out of the pool (and validated it)
    }

    private static int timeout(Integer t) {
        return t == null || t <= 0 ? DEFAULT_TIMEOUT_SEC : Math.min(t, MAX_TIMEOUT_SEC);
    }

    private interface Call<T> {
        T call() throws Exception;
    }

    /** Runs {@code c} on a daemon thread; past {@code sec} it is interrupted and a timeout is reported. */
    private static <T> T withTimeout(int sec, Call<T> c) throws Exception {
        if (!SLOTS.tryAcquire()) throw new IllegalStateException("The console is busy (" + MAX_CONCURRENT + " calls in flight); try again");
        FutureTask<T> f = new FutureTask<>(() -> {
            try {
                return c.call();
            } finally {
                SLOTS.release();   // when the work really ends, so a hung driver keeps its slot
            }
        });
        Thread th = new Thread(f, "gatf-db-console");
        th.setDaemon(true);
        th.start();
        try {
            return f.get(sec, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new IllegalStateException("Timed out after " + sec + "s");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw e;
        }
    }

    private static String message(Throwable e) {
        StringBuilder b = new StringBuilder();
        Throwable t = e;
        for (int i = 0; t != null && i < 4; i++, t = t.getCause()) {
            String m = t.getMessage();
            if (m == null || m.isEmpty()) m = t.getClass().getSimpleName();
            if (b.indexOf(m) < 0) {
                if (b.length() > 0) b.append(": ");
                b.append(m);
            }
        }
        return b.toString();
    }

    private static Object cell(GatfTestDataSource ds, Object v) {
        if (v == null || v instanceof Number || v instanceof Boolean) return v;
        String t = DbValues.asString(v);
        if (t != null && t.length() > MAX_CELL_CHARS) t = t.substring(0, MAX_CELL_CHARS) + "… (" + t.length() + " chars)";
        return safe(ds, t);
    }

    /** Masks registered secrets, URL credentials and this data source's password argument. */
    static String safe(GatfTestDataSource ds, String s) {
        if (s == null) return null;
        // a URL password may itself hold '@': mask everything up to the LAST '@' before the host
        String out = USERINFO_GREEDY.matcher(s).replaceAll("$1" + java.util.regex.Matcher.quoteReplacement(DbMask.MASK) + "@");
        out = DbMask.mask(Redactor.mask(out));
        String[] a = ds.getArgs();
        if (a != null) {
            int pw = kind(ds).equals("jdbc") ? 3 : kind(ds).equals("mongo") ? 4 : -1;
            if (pw >= 0 && a.length > pw && a[pw] != null && !a[pw].trim().isEmpty()) {
                out = out.replace(a[pw].trim(), DbMask.MASK);
            }
            if (pw < 0) {   // a custom data source: any argument could be a secret; hide the longer ones
                for (int i = 1; i < a.length; i++) if (a[i] != null && a[i].trim().length() >= 4) out = out.replace(a[i].trim(), DbMask.MASK);
            }
        }
        return out;
    }
}

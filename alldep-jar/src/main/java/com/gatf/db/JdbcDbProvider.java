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

import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.CustomDriverManager;

/**
 * Δ184: the JDBC provider. Statements with bind markers run as {@code PreparedStatement}s; statements without any
 * run through a plain {@code Statement}, exactly as before, so vendor syntax that a prepare would reject (a bare
 * {@code ?} jsonb operator, some DDL) keeps working.
 */
public class JdbcDbProvider implements DbProvider {

    private DbConfig config;
    private JdbcPool pool;

    @Override
    public String kind() {
        return "jdbc";
    }

    @Override
    public void open(DbConfig cfg) {
        this.config = cfg;
        ClassLoader cl = cfg.classLoader() != null ? cfg.classLoader() : Thread.currentThread().getContextClassLoader();
        if (cfg.driverClass() != null && !cfg.driverClass().trim().isEmpty()) {
            try {
                Driver driver = (Driver) cl.loadClass(cfg.driverClass().trim()).getDeclaredConstructor().newInstance();
                CustomDriverManager.registerDriver(driver);
            } catch (Throwable e) {
                throw new DbException(String.format("Driver class %s not found", cfg.driverClass()), e);
            }
        }
        pool = new JdbcPool(() -> connect(cl), cfg.poolSize(), cfg.maxWaitMs(), cfg.validationTimeoutSec());
        try {
            pool.fill();
        } catch (SQLException | RuntimeException e) {
            throw new DbException("Connection to the database " + cfg.name() + " using the JDBC URL " + cfg.maskedUrl() + " failed", e);
        }
    }

    private Connection connect(ClassLoader cl) throws SQLException {
        Thread t = Thread.currentThread();
        ClassLoader old = t.getContextClassLoader();
        try {
            t.setContextClassLoader(cl);
            return CustomDriverManager.getConnection(config.url(), config.user(), config.password());
        } finally {
            t.setContextClassLoader(old);
        }
    }

    JdbcPool pool() {
        return pool;
    }

    @Override
    public DbResult query(DbQuery q) {
        SqlKind kind = SqlKind.of(q.text());
        if (kind != SqlKind.QUERY) {
            throw new DbException("Only queries that return rows are allowed here (SELECT, WITH ... SELECT, VALUES, SHOW, "
                    + "EXPLAIN), got " + kind + ": " + q);
        }
        if (SqlKind.isMultiStatement(q.text())) {
            throw new DbException("One statement per query: " + q);
        }
        if (q.readOnly() && !SqlKind.isReadOnlySafe(q.text())) {
            throw new DbException("Read-only data source access: refused a query that can change data: " + q);
        }
        SqlBinder.Bound b = SqlBinder.bind(q.text(), q.positional(), q.named(), q.strict());
        long t0 = System.nanoTime();
        JdbcPool.Lease lease = checkout(q);
        boolean broken = false;
        ReadOnlyTx tx = null;
        try {
            Connection c = lease.connection();
            if (q.readOnly()) tx = ReadOnlyTx.begin(c);
            Statement st = null;
            ResultSet rs = null;
            try {
                st = prepare(c, b, q);
                rs = b.noBinds() ? st.executeQuery(b.sql) : ((PreparedStatement) st).executeQuery();
                return read(rs, q, t0);
            } finally {
                closeQuietly(rs);
                closeQuietly(st);
            }
        } catch (SQLException | RuntimeException e) {
            broken = isConnectionError(e);
            throw new DbException("Query failed on " + config.name() + " [" + DbMask.mask(q.text()) + "]", e);
        } finally {
            if (tx != null && !tx.end()) broken = true;
            lease.release(broken);
        }
    }

    @Override
    public long execute(DbQuery q) {
        SqlKind kind = SqlKind.of(q.text());
        if (q.readOnly() && !SqlKind.isReadOnlySafe(q.text())) {
            throw new DbException("Read-only data source access: refused " + kind + " statement: " + q);
        }
        if (kind == SqlKind.EMPTY) {
            throw new DbException("Statement is empty: " + q);
        }
        SqlBinder.Bound b = SqlBinder.bind(q.text(), q.positional(), q.named(), q.strict());
        JdbcPool.Lease lease = checkout(q);
        boolean broken = false;
        ReadOnlyTx tx = null;
        try {
            Statement st = null;
            try {
                Connection c = lease.connection();
                if (q.readOnly()) tx = ReadOnlyTx.begin(c);
                st = prepare(c, b, q);
                boolean hasRs = b.noBinds() ? st.execute(b.sql) : ((PreparedStatement) st).execute();
                if (hasRs) {
                    closeQuietly(st.getResultSet());
                    return -1;
                }
                long n = st.getUpdateCount();
                return n < 0 ? -1 : n;
            } finally {
                closeQuietly(st);
            }
        } catch (SQLException | RuntimeException e) {
            broken = isConnectionError(e);
            throw new DbException("Statement failed on " + config.name() + " [" + DbMask.mask(q.text()) + "]", e);
        } finally {
            if (tx != null && !tx.end()) broken = true;
            lease.release(broken);
        }
    }

    private JdbcPool.Lease checkout(DbQuery q) {
        if (pool == null) throw new DbException("Data source is not open");
        try {
            return pool.checkout();
        } catch (SQLException | RuntimeException e) {
            throw new DbException("No connection to " + config.name() + " (" + config.maskedUrl() + ")", e);
        }
    }

    private Statement prepare(Connection c, SqlBinder.Bound b, DbQuery q) throws SQLException {
        Statement st;
        if (b.noBinds()) {
            st = c.createStatement();
        } else {
            PreparedStatement ps = c.prepareStatement(b.sql);
            for (int i = 0; i < b.values.size(); i++) {
                ps.setObject(i + 1, b.values.get(i));
            }
            st = ps;
        }
        int timeout = q.timeoutSec() >= 0 ? q.timeoutSec() : config.queryTimeoutSec();
        if (timeout > 0) st.setQueryTimeout(timeout);
        if (q.maxRows() > 0) st.setMaxRows(q.maxRows());
        return st;
    }

    private static DbResult read(ResultSet rs, DbQuery q, long t0) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        int n = md.getColumnCount();
        List<String> cols = new ArrayList<>(n);
        int[] types = new int[n];
        Set<String> seen = new HashSet<>();
        for (int i = 1; i <= n; i++) {
            String label = md.getColumnLabel(i);
            if (label == null || label.isEmpty()) label = md.getColumnName(i);
            if (label == null || label.isEmpty()) label = "col" + i;
            String key = label;
            for (int k = 2; !seen.add(key); k++) key = label + "_" + k;
            cols.add(key);
            types[i - 1] = md.getColumnType(i);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= n; i++) {
                Object v = DbValues.read(rs, i, types[i - 1], q.asText());
                row.put(cols.get(i - 1), q.asText() ? DbValues.asString(v) : v);
            }
            rows.add(row);
            if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
        }
        return new DbResult(cols, rows, (System.nanoTime() - t0) / 1_000_000);
    }

    /**
     * A read-only statement runs in its own transaction, marked read-only (enforced by Postgres, MySQL and Oracle once
     * autocommit is off) and always rolled back, so even a side effect the keyword check can't see is undone.
     */
    static final class ReadOnlyTx {
        private final Connection c;
        private final boolean autoCommit;
        private final boolean readOnly;

        private ReadOnlyTx(Connection c, boolean autoCommit, boolean readOnly) {
            this.c = c;
            this.autoCommit = autoCommit;
            this.readOnly = readOnly;
        }

        static ReadOnlyTx begin(Connection c) throws SQLException {
            boolean ac = c.getAutoCommit();
            boolean ro = c.isReadOnly();
            try {
                c.setReadOnly(true);
            } catch (SQLException e) {
                // a driver that can't switch: the rollback still undoes any write
            }
            if (ac) c.setAutoCommit(false);
            return new ReadOnlyTx(c, ac, ro);
        }

        /** Rolls back and restores the connection; false when it couldn't (the caller then drops the connection). */
        boolean end() {
            try {
                c.rollback();
                c.setReadOnly(readOnly);
                if (autoCommit) c.setAutoCommit(true);
                return true;
            } catch (SQLException | RuntimeException e) {
                return false;
            }
        }
    }

    /** SQLState class 08 (connection exception) or a closed connection: don't return it to the pool. */
    private static boolean isConnectionError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof SQLException) {
                String st = ((SQLException) t).getSQLState();
                if (st != null && st.startsWith("08")) return true;
            }
        }
        return false;
    }

    /**
     * Δ201: the primary-key columns of {@code table} ({@code schema.table} allowed) from {@code DatabaseMetaData},
     * in key order; the name is tried as given, upper-cased and lower-cased. Empty when the table has no primary key.
     */
    public List<String> primaryKey(String table) {
        String schema = null;
        String name = table;
        int dot = table.lastIndexOf('.');
        if (dot > 0) {
            schema = table.substring(0, dot);
            name = table.substring(dot + 1);
        }
        JdbcPool.Lease lease = checkout(null);
        boolean broken = false;
        try {
            java.sql.DatabaseMetaData md = lease.connection().getMetaData();
            for (String n : new String[] {name, name.toUpperCase(java.util.Locale.ROOT), name.toLowerCase(java.util.Locale.ROOT)}) {
                String s = schema == null ? null : (n.equals(name) ? schema
                        : n.equals(name.toUpperCase(java.util.Locale.ROOT)) ? schema.toUpperCase(java.util.Locale.ROOT)
                        : schema.toLowerCase(java.util.Locale.ROOT));
                java.util.TreeMap<Short, String> cols = new java.util.TreeMap<>();
                try (ResultSet rs = md.getPrimaryKeys(null, s, n)) {
                    while (rs.next()) cols.put(rs.getShort("KEY_SEQ"), rs.getString("COLUMN_NAME"));
                }
                if (!cols.isEmpty()) return new ArrayList<>(cols.values());
            }
            return new ArrayList<>();
        } catch (SQLException | RuntimeException e) {
            broken = isConnectionError(e);
            throw new DbException("Reading the primary key of " + table + " on " + config.name() + " failed", e);
        } finally {
            lease.release(broken);
        }
    }

    /**
     * Δ201: the columns of {@code table} the database computes and won't accept a value for
     * ({@code IS_GENERATEDCOLUMN = YES} in {@code DatabaseMetaData.getColumns}); a restore never writes them.
     */
    public java.util.Set<String> generatedColumns(String table) {
        String schema = null;
        String name = table;
        int dot = table.lastIndexOf('.');
        if (dot > 0) {
            schema = table.substring(0, dot);
            name = table.substring(dot + 1);
        }
        JdbcPool.Lease lease = checkout(null);
        boolean broken = false;
        try {
            java.sql.DatabaseMetaData md = lease.connection().getMetaData();
            java.util.Locale r = java.util.Locale.ROOT;
            for (String n : new String[] {name, name.toUpperCase(r), name.toLowerCase(r)}) {
                String s = schema == null ? null : (n.equals(name) ? schema : n.equals(name.toUpperCase(r)) ? schema.toUpperCase(r) : schema.toLowerCase(r));
                java.util.Set<String> out = new java.util.LinkedHashSet<>();
                boolean any = false;
                try (ResultSet rs = md.getColumns(null, s, n, null)) {
                    while (rs.next()) {
                        any = true;
                        String g = null;
                        try {
                            g = rs.getString("IS_GENERATEDCOLUMN");
                        } catch (SQLException noSuchColumn) {
                            // an old driver without the JDBC 4.1 column: nothing is generated
                        }
                        if ("YES".equalsIgnoreCase(g)) out.add(rs.getString("COLUMN_NAME"));
                    }
                }
                if (any) return out;
            }
            return new java.util.LinkedHashSet<>();
        } catch (SQLException | RuntimeException e) {
            broken = isConnectionError(e);
            throw new DbException("Reading the columns of " + table + " on " + config.name() + " failed", e);
        } finally {
            lease.release(broken);
        }
    }

    @Override
    public String describe() {
        return config == null ? "jdbc (not open)" : "jdbc " + config;
    }

    @Override
    public void close() {
        if (pool != null) pool.close();
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignore) {
            // nothing useful to do
        }
    }
}

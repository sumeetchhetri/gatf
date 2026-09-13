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
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Δ184: a small JDBC connection pool, replacing the {@code TestDataSource} list pool for SQL.
 *
 * <ul>
 * <li>{@code poolSize} connections are opened up front (as before) and kept idle in a deque.</li>
 * <li>A checkout waits up to {@code maxWaitMs} (the existing {@code newResourceCheckoutTimeMs}, default 1000) for an
 *     idle connection. If none frees up it opens a <b>temporary</b> one, as the old pool did, but the temporary
 *     connection is closed on release instead of joining the pool forever (the old pool grew without bound).</li>
 * <li>Every checkout validates with {@code Connection.isValid(validationTimeoutSec)} and replaces a dead one, so a
 *     database restart or an idle-timeout no longer fails every later query.</li>
 * <li>{@link #close()} closes idle connections, and in-use ones when they come back.</li>
 * </ul>
 */
public final class JdbcPool implements AutoCloseable {

    /** Opens a new connection; implemented by the provider (driver lookup, credentials). */
    public interface Opener {
        Connection open() throws SQLException;
    }

    /** A checked-out connection; {@link #close()} returns it to the pool. */
    public final class Lease implements AutoCloseable {
        private final Connection conn;
        private final boolean temporary;
        private boolean returned;

        Lease(Connection conn, boolean temporary) {
            this.conn = conn;
            this.temporary = temporary;
        }

        public Connection connection() {
            return conn;
        }

        boolean isTemporary() {
            return temporary;
        }

        /** Returns the connection; {@code broken} closes it instead (after a failed statement left it unusable). */
        public void release(boolean broken) {
            if (returned) return;
            returned = true;
            JdbcPool.this.giveBack(this, broken);
        }

        @Override
        public void close() {
            release(false);
        }
    }

    private final Opener opener;
    private final int size;
    private final long maxWaitMs;
    private final int validationTimeoutSec;
    private final LinkedBlockingDeque<Connection> idle = new LinkedBlockingDeque<>();
    private final AtomicInteger pooled = new AtomicInteger();
    private final AtomicInteger temporaries = new AtomicInteger();
    private volatile boolean closed;

    public JdbcPool(Opener opener, int size, long maxWaitMs, int validationTimeoutSec) {
        this.opener = opener;
        this.size = Math.max(1, size);
        this.maxWaitMs = Math.max(0, maxWaitMs);
        this.validationTimeoutSec = Math.max(0, validationTimeoutSec);
    }

    /** Opens {@code size} connections; on failure closes what was opened and rethrows. */
    public void fill() throws SQLException {
        List<Connection> opened = new ArrayList<>();
        try {
            for (int i = 0; i < size; i++) opened.add(opener.open());
        } catch (SQLException | RuntimeException e) {
            for (Connection c : opened) closeQuietly(c);
            throw e;
        }
        idle.addAll(opened);
        pooled.set(opened.size());
    }

    public Lease checkout() throws SQLException {
        if (closed) throw new DbException("connection pool is closed");
        Connection c;
        try {
            c = maxWaitMs == 0 ? idle.pollFirst() : idle.pollFirst(maxWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DbException("interrupted while waiting for a database connection");
        }
        if (c == null) {
            temporaries.incrementAndGet();
            try {
                return new Lease(opener.open(), true);
            } catch (SQLException | RuntimeException e) {
                temporaries.decrementAndGet();
                throw e;
            }
        }
        if (!valid(c)) {
            closeQuietly(c);
            try {
                c = opener.open();
            } catch (SQLException | RuntimeException e) {
                pooled.decrementAndGet();
                throw e;
            }
        }
        return new Lease(c, false);
    }

    private boolean valid(Connection c) {
        if (validationTimeoutSec == 0) return true;
        try {
            return !c.isClosed() && c.isValid(validationTimeoutSec);
        } catch (SQLException | RuntimeException | AbstractMethodError e) {
            // a pre-JDBC4 driver without isValid: trust the connection, as the old pool did
            return !(e instanceof SQLException);
        }
    }

    private void giveBack(Lease lease, boolean broken) {
        if (lease.isTemporary()) {
            temporaries.decrementAndGet();
            closeQuietly(lease.connection());
            return;
        }
        synchronized (this) {
            // under the lock, so a concurrent close() can't drain the deque between the check and the add
            if (!closed && !broken) {
                idle.addLast(lease.connection());
                return;
            }
        }
        {
            closeQuietly(lease.connection());
            if (broken && !closed) {
                try {
                    Connection fresh = opener.open();
                    synchronized (this) {
                        if (!closed) {
                            idle.addLast(fresh);
                            return;
                        }
                    }
                    closeQuietly(fresh);
                } catch (SQLException | RuntimeException e) {
                    // the next checkout opens a temporary connection; the pool shrinks by one
                }
            }
            pooled.decrementAndGet();
        }
    }

    /** Idle pooled connections (for tests and diagnostics). */
    public int idleCount() {
        return idle.size();
    }

    /** Temporary connections currently checked out. */
    public int temporaryCount() {
        return temporaries.get();
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        Connection c;
        while ((c = idle.pollFirst()) != null) closeQuietly(c);
    }

    public boolean isClosed() {
        return closed;
    }

    static void closeQuietly(Connection c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignore) {
            // closing a dead connection may throw; nothing to do
        }
    }
}

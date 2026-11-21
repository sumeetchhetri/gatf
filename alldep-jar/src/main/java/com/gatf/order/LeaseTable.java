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
package com.gatf.order;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Δ236: the coordinator's lease table for named test locks. One holder per name; a lease ends when its holder
 * releases it, when the holder's connection closes ({@link #dropHolder}), or when it is not renewed within its time to
 * live (a node that hangs while holding a lock). Pure: the clock is passed in.
 */
public final class LeaseTable {

    /** The table of this JVM: in-process leases for local tests, and the coordinator's for distributed nodes. */
    public static final LeaseTable COORDINATOR = new LeaseTable();

    private static final class Entry {
        final String holder;
        long expiresAt;   // Long.MAX_VALUE: never

        Entry(String holder, long expiresAt) {
            this.holder = holder;
            this.expiresAt = expiresAt;
        }
    }

    private final Map<String, Entry> leases = new HashMap<String, Entry>();
    private long remoteGrants;

    /** A node's lease time to live: {@code -Dgatf.lock.leaseSeconds} (default 60, at least 5). Nodes renew at a third of it. */
    public static long ttlMs() {
        long s = Long.getLong("gatf.lock.leaseSeconds", 60L);
        return Math.max(5L, s) * 1000L;
    }

    /** Grants {@code name} to {@code holder} if it is free, expired, or already this holder's (then it is refreshed). {@code ttl <= 0}: never expires. */
    public synchronized boolean tryAcquire(String name, String holder, long now, long ttl) {
        Entry e = leases.get(name);
        if (e == null || e.expiresAt <= now || e.holder.equals(holder)) {
            if (ttl > 0 && (e == null || !e.holder.equals(holder))) remoteGrants++;
            leases.put(name, new Entry(holder, ttl <= 0 ? Long.MAX_VALUE : now + ttl));
            return true;
        }
        return false;
    }

    /** Extends {@code holder}'s lease on {@code name}; false if it is no longer theirs. Never grants a lease (a renewal racing a release must not re-take it). */
    public synchronized boolean renew(String name, String holder, long now, long ttl) {
        Entry e = leases.get(name);
        if (e == null || !e.holder.equals(holder)) return false;
        if (e.expiresAt != Long.MAX_VALUE) e.expiresAt = ttl <= 0 ? Long.MAX_VALUE : now + ttl;
        return true;
    }

    /** Releases {@code holder}'s lease on {@code name}; false if they did not hold it. */
    public synchronized boolean release(String name, String holder) {
        Entry e = leases.get(name);
        if (e == null || !e.holder.equals(holder)) return false;
        leases.remove(name);
        return true;
    }

    /** Releases every lease of {@code holder} (its connection closed). Returns how many. */
    public synchronized int dropHolder(String holder) {
        int n = 0;
        for (Iterator<Entry> it = leases.values().iterator(); it.hasNext();) {
            if (it.next().holder.equals(holder)) {
                it.remove();
                n++;
            }
        }
        return n;
    }

    /** How many expiring (node) leases this table has granted: diagnostics, and proof in tests that nodes leased here. */
    public synchronized long remoteGrants() {
        return remoteGrants;
    }

    /** Who holds {@code name} at {@code now}, or null. */
    public synchronized String holder(String name, long now) {
        Entry e = leases.get(name);
        return e == null || e.expiresAt <= now ? null : e.holder;
    }

    /** A {@link TestLocks.Lease} on this table for an in-process holder: never expires, polls while another holder has the name. */
    public TestLocks.Lease inProcess(String holder) {
        return inProcess(holder, System::currentTimeMillis);
    }

    TestLocks.Lease inProcess(final String holder, final LongSupplier clock) {
        return new TestLocks.Lease() {
            public void acquire(String name) throws InterruptedException {
                long wait = 5;
                while (!tryAcquire(name, holder, clock.getAsLong(), 0)) {
                    Thread.sleep(wait);
                    wait = Math.min(250, wait * 2);
                }
            }

            public void release(String name) {
                LeaseTable.this.release(name, holder);
            }
        };
    }
}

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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Δ236: named test locks ({@code @lock name} in seleasy, {@code "locks": ["name"]} on an API case). Tests that share a
 * lock name never run at the same time.
 * <ul>
 *   <li>In one JVM (workers, browser contexts, simulated users): a fair, reentrant lock per name. A test's names are
 *   taken in sorted order, so two tests that each lock {db, mail} can't deadlock.</li>
 *   <li>Across JVMs: the first time a thread takes a name it also takes a lease on it from the {@link Lease} in use. By
 *   default that is the in-process {@link LeaseTable#COORDINATOR} table; a distributed node swaps in a
 *   {@link LeaseWire.Client} that asks the coordinator, so tests on different nodes exclude each other too.</li>
 * </ul>
 * Release with {@link Held#close()} on the thread that acquired. A thread that already holds locks may only add names
 * that sort after them (nested script/subtest locks), so locks are always taken in one global order and never deadlock.
 */
public final class TestLocks {

    /** Lock names: letters, digits and {@code _ . : -}, 1 to 64 characters. */
    public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");

    /** The cross-JVM half of a lock: a lease on a name. */
    public interface Lease {
        /** Blocks until this JVM holds the lease on {@code name}. */
        void acquire(String name) throws InterruptedException;

        /** Gives the lease back (best effort). */
        void release(String name);
    }

    private static final ConcurrentHashMap<String, ReentrantLock> LOCKS = new ConcurrentHashMap<String, ReentrantLock>();
    private static final ConcurrentHashMap<String, String> HOLDERS = new ConcurrentHashMap<String, String>();
    private static final Lease LOCAL = LeaseTable.COORDINATOR.inProcess("local");
    private static volatile Lease lease = LOCAL;
    private static volatile Consumer<String> log = System.out::println;

    /** Holds nothing. */
    public static final Held NONE = new Held(Collections.<String>emptyList(), null);

    private TestLocks() {}

    /** The validated, de-duplicated, sorted names; null and blank entries are dropped. */
    public static List<String> names(Collection<String> raw) {
        TreeSet<String> s = new TreeSet<String>();
        if (raw != null) {
            for (String r : raw) {
                if (r == null || r.trim().isEmpty()) continue;
                String n = r.trim();
                if (!NAME.matcher(n).matches()) {
                    throw new IllegalArgumentException("Invalid lock name '" + n + "': use letters, digits and _ . : - (at most 64)");
                }
                s.add(n);
            }
        }
        return new ArrayList<String>(s);
    }

    /**
     * Takes every lock in {@code raw} (see {@link #names}) for the calling thread, waiting as long as needed; {@code who}
     * names the test in the "waiting for" line. If taking one fails, the ones already taken are released.
     */
    public static Held acquire(Collection<String> raw, String who) throws InterruptedException {
        List<String> names = names(raw);
        if (names.isEmpty()) return NONE;
        for (String n : names) {
            // a thread that already holds a lock may only add names that sort after it: one global order, so nested
            // locks (a script's, then its subtest's) can never wait on each other in a cycle
            for (Map.Entry<String, ReentrantLock> e : LOCKS.entrySet()) {
                if (e.getValue().isHeldByCurrentThread() && e.getKey().compareTo(n) > 0 && !isHeld(n)) {
                    throw new IllegalStateException(who + " asks for lock '" + n + "' while it holds '" + e.getKey()
                            + "': nested locks must be taken in name order (take '" + n + "' with the outer lock, e.g. at script level)");
                }
            }
        }
        List<String> got = new ArrayList<String>(names.size());
        Lease l = lease;
        try {
            for (String n : names) {
                ReentrantLock lock = LOCKS.computeIfAbsent(n, k -> new ReentrantLock(true));
                if (!lock.tryLock(0, TimeUnit.MILLISECONDS)) {
                    String h = HOLDERS.get(n);
                    log.accept("[lock] " + who + " is waiting for lock '" + n + "'" + (h != null ? " (held by " + h + ")" : ""));
                    lock.lockInterruptibly();
                }
                if (lock.getHoldCount() == 1) {
                    try {
                        l.acquire(n);
                    } catch (InterruptedException | RuntimeException e) {
                        lock.unlock();
                        throw e;
                    }
                    HOLDERS.put(n, String.valueOf(who));
                }
                got.add(n);
            }
        } catch (InterruptedException | RuntimeException e) {
            new Held(got, l).close();
            throw e;
        }
        return new Held(got, l);
    }

    private static boolean isHeld(String n) {
        ReentrantLock l = LOCKS.get(n);
        return l != null && l.isHeldByCurrentThread();
    }

    /** The {@link Lease} in use (the in-process table unless a distributed node installed its client). */
    public static Lease lease() {
        return lease;
    }

    /** Installs {@code l} (null = the in-process table) and returns the previous one, to restore afterwards. */
    public static Lease useLease(Lease l) {
        Lease prev = lease;
        lease = l == null ? LOCAL : l;
        return prev;
    }

    /** Where "waiting for lock" lines go (tests capture them). Returns the previous sink. */
    public static Consumer<String> useLog(Consumer<String> sink) {
        Consumer<String> prev = log;
        log = sink == null ? System.out::println : sink;
        return prev;
    }

    /** The locks a test holds; {@link #close()} releases them in reverse order. Idempotent. */
    public static final class Held implements AutoCloseable {
        private final List<String> names;
        private final Lease lease;
        private boolean closed;

        Held(List<String> names, Lease lease) {
            this.names = names;
            this.lease = lease;
        }

        /** The names held, sorted. */
        public List<String> names() {
            return Collections.unmodifiableList(names);
        }

        @Override
        public void close() {
            if (closed || names.isEmpty()) return;
            for (String n : names) {
                ReentrantLock lock = LOCKS.get(n);
                if (lock != null && !lock.isHeldByCurrentThread()) {
                    throw new IllegalStateException("lock '" + n + "' must be released by the thread that took it");
                }
            }
            closed = true;
            for (int i = names.size() - 1; i >= 0; i--) {
                String n = names.get(i);
                ReentrantLock lock = LOCKS.get(n);
                if (lock == null || !lock.isHeldByCurrentThread()) continue;
                if (lock.getHoldCount() == 1) {
                    HOLDERS.remove(n);
                    try {
                        lease.release(n);
                    } catch (RuntimeException e) {
                        log.accept("[lock] could not release the lease on '" + n + "': " + e.getMessage());
                    }
                }
                lock.unlock();
            }
        }
    }
}

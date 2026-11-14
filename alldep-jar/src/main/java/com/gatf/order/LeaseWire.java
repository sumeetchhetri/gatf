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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

/**
 * Δ236: test-lock leases over the distributed connection (coordinator ↔ node). The node sends
 * {@code LEASE_REQ op name}; the coordinator answers {@code LEASE_RES granted ttlMs} from {@link LeaseTable#COORDINATOR}.
 * A busy name is answered at once (granted = false) and the node polls, so the coordinator's read loop never blocks
 * on a lock. Every write to the node's output stream must hold the stream's monitor ({@code synchronized (out)}), the
 * same one the node's load-report thread uses.
 */
public final class LeaseWire {

    public static final int TRY = 1, RENEW = 2, RELEASE = 3;

    private LeaseWire() {}

    /**
     * Coordinator side: called after reading the {@code LEASE_REQ} command int; answers with {@code resCommand}.
     * {@code holder} identifies the connection (never taken from the node).
     */
    public static void serve(Input in, Output out, int resCommand, String holder, LeaseTable table) {
        int op = in.readInt();
        String name = in.readString();
        long now = System.currentTimeMillis(), ttl = LeaseTable.ttlMs();
        boolean ok;
        if (name == null || !TestLocks.NAME.matcher(name).matches()) ok = false;
        else if (op == TRY) ok = table.tryAcquire(name, holder, now, ttl);
        else if (op == RENEW) ok = table.renew(name, holder, now, ttl);
        else if (op == RELEASE) ok = table.release(name, holder);
        else ok = false;
        synchronized (out) {
            out.writeInt(resCommand);
            out.writeBoolean(ok);
            out.writeLong(ttl);
            out.flush();
        }
    }

    /** Node side: a {@link TestLocks.Lease} that asks the coordinator, and renews what it holds. */
    public static final class Client implements TestLocks.Lease, AutoCloseable {
        private final Input in;
        private final Output out;
        private final int req, res;
        private final Map<String, Boolean> held = new ConcurrentHashMap<String, Boolean>();
        private final Consumer<String> log;
        private volatile ScheduledExecutorService renewer;
        private volatile long pollMaxMs = 500;

        public Client(Input in, Output out, int reqCommand, int resCommand, Consumer<String> log) {
            this.in = in;
            this.out = out;
            this.req = reqCommand;
            this.res = resCommand;
            this.log = log == null ? System.out::println : log;
        }

        /** Tests: a shorter poll ceiling. */
        Client pollMax(long ms) {
            this.pollMaxMs = ms;
            return this;
        }

        private long[] call(int op, String name) {
            synchronized (out) {
                if (op == RENEW && !held.containsKey(name)) return new long[] { 1, 0 };   // released meanwhile: nothing to renew
                out.writeInt(req);
                out.writeInt(op);
                out.writeString(name);
                out.flush();
                int c = in.readInt();
                if (c != res) throw new UncheckedIOException(new IOException("lease protocol: expected the lease answer, got command " + c));
                boolean ok = in.readBoolean();
                long ttl = in.readLong();
                return new long[] { ok ? 1 : 0, ttl };
            }
        }

        public void acquire(String name) throws InterruptedException {
            long wait = 10;
            while (true) {
                long[] r = call(TRY, name);
                if (r[0] == 1) {
                    held.put(name, Boolean.TRUE);
                    startRenewer(r[1]);
                    return;
                }
                Thread.sleep(wait);
                wait = Math.min(pollMaxMs, wait * 2);
            }
        }

        public void release(String name) {
            if (held.remove(name) != null) call(RELEASE, name);
        }

        private synchronized void startRenewer(long ttl) {
            if (renewer != null) return;
            long every = Math.max(1000L, ttl / 3);
            ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "gatf-lock-renew");
                t.setDaemon(true);
                return t;
            });
            s.scheduleWithFixedDelay(() -> {
                for (String n : held.keySet()) {
                    try {
                        if (call(RENEW, n)[0] != 1) log.accept("[lock] the lease on '" + n + "' lapsed (not renewed in time); another node may run a locked test meanwhile");
                    } catch (RuntimeException e) {
                        log.accept("[lock] could not renew the lease on '" + n + "': " + e.getMessage());
                    }
                }
            }, every, every, TimeUnit.MILLISECONDS);
            renewer = s;
        }

        /** Stops renewing and gives back anything still held. */
        @Override
        public void close() {
            ScheduledExecutorService s = renewer;
            if (s != null) {
                s.shutdownNow();
                try {
                    s.awaitTermination(5, TimeUnit.SECONDS);   // no renewal may interleave with the node's final writes
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            for (String n : held.keySet()) {
                try {
                    release(n);
                } catch (RuntimeException e) {
                    // the coordinator drops this connection's leases when it closes
                }
            }
        }
    }
}

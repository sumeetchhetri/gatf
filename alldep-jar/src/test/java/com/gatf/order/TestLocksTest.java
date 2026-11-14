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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TestLocksTest {

    private final List<String> lines = new CopyOnWriteArrayList<String>();

    @AfterEach
    void restore() {
        TestLocks.useLease(null);
        TestLocks.useLog(null);
    }

    /** The card's accept: tests sharing a lock, run on 4 workers, never overlap (by their timestamps). */
    @Test
    void twoLockedTestsOnFourWorkersNeverOverlap() throws Exception {
        TestLocks.useLog(lines::add);
        List<long[]> spans = Collections.synchronizedList(new ArrayList<long[]>());
        AtomicInteger inside = new AtomicInteger(), maxInside = new AtomicInteger(), unlockedRan = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> fs = new ArrayList<Future<?>>();
        for (int i = 0; i < 12; i++) {
            final boolean locked = i % 3 != 2;   // 8 locked tests, 4 unlocked ones alongside
            final String who = "test-" + i;
            fs.add(pool.submit(() -> {
                if (!locked) {
                    unlockedRan.incrementAndGet();
                    Thread.sleep(20);
                    return null;
                }
                try (TestLocks.Held h = TestLocks.acquire(Arrays.asList("db"), who)) {
                    long start = System.nanoTime();
                    maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    Thread.sleep(25);
                    inside.decrementAndGet();
                    spans.add(new long[] { start, System.nanoTime() });
                }
                return null;
            }));
        }
        for (Future<?> f : fs) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(spans).hasSize(8);
        assertThat(maxInside.get()).isEqualTo(1);
        List<long[]> sorted = new ArrayList<long[]>(spans);
        sorted.sort((a, b) -> Long.compare(a[0], b[0]));
        for (int i = 1; i < sorted.size(); i++) {
            assertThat(sorted.get(i)[0]).as("test %d starts after the previous locked test ended", i).isGreaterThanOrEqualTo(sorted.get(i - 1)[1]);
        }
        assertThat(unlockedRan.get()).isEqualTo(4);
        assertThat(lines).anyMatch(l -> l.contains("is waiting for lock 'db'"));
    }

    @Test
    void differentNamesRunTogether() throws Exception {
        TestLocks.Held a = TestLocks.acquire(Arrays.asList("alpha"), "a");
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> other = ex.submit(() -> {
                try (TestLocks.Held b = TestLocks.acquire(Arrays.asList("beta"), "b")) {
                    return true;
                }
            });
            assertThat(other.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            a.close();
            ex.shutdown();
        }
    }

    @Test
    void namesInOppositeOrderNeverDeadlock() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> fs = new ArrayList<Future<?>>();
        for (int i = 0; i < 200; i++) {
            final List<String> names = i % 2 == 0 ? Arrays.asList("x", "y") : Arrays.asList("y", "x");
            fs.add(pool.submit(() -> {
                try (TestLocks.Held h = TestLocks.acquire(names, "t")) {
                    assertThat(h.names()).containsExactly("x", "y");
                }
                return null;
            }));
        }
        for (Future<?> f : fs) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
    }

    @Test
    void reentrantOnTheSameThreadAndTheLeaseIsTakenOnce() throws Exception {
        List<String> calls = new ArrayList<String>();
        TestLocks.useLease(new TestLocks.Lease() {
            public void acquire(String name) { calls.add("+" + name); }
            public void release(String name) { calls.add("-" + name); }
        });
        try (TestLocks.Held script = TestLocks.acquire(Arrays.asList("db"), "script")) {
            try (TestLocks.Held subtest = TestLocks.acquire(Arrays.asList("db", "mail"), "subtest")) {
                assertThat(subtest.names()).containsExactly("db", "mail");
            }
            assertThat(calls).containsExactly("+db", "+mail", "-mail");
        }
        assertThat(calls).containsExactly("+db", "+mail", "-mail", "-db");
    }

    @Test
    void aFailedLeaseReleasesWhatWasTaken() throws Exception {
        TestLocks.useLease(new TestLocks.Lease() {
            public void acquire(String name) { if (name.equals("b")) throw new IllegalStateException("coordinator gone"); }
            public void release(String name) { }
        });
        assertThatThrownBy(() -> TestLocks.acquire(Arrays.asList("a", "b"), "t")).hasMessageContaining("coordinator gone");
        TestLocks.useLease(null);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            assertThat(ex.submit(() -> {
                try (TestLocks.Held h = TestLocks.acquire(Arrays.asList("a", "b"), "other")) {
                    return h.names().size();
                }
            }).get(5, TimeUnit.SECONDS)).isEqualTo(2);
        } finally {
            ex.shutdown();
        }
    }

    @Test
    void nestedLocksOutOfNameOrderFailInsteadOfDeadlocking() throws Exception {
        try (TestLocks.Held outer = TestLocks.acquire(Arrays.asList("b"), "script X")) {
            assertThatThrownBy(() -> TestLocks.acquire(Arrays.asList("a"), "subtest of X"))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("nested locks must be taken in name order");
            try (TestLocks.Held inner = TestLocks.acquire(Arrays.asList("b", "c"), "subtest of X")) {   // b held, c sorts after: fine
                assertThat(inner.names()).containsExactly("b", "c");
            }
        }
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            assertThat(ex.submit(() -> {
                try (TestLocks.Held h = TestLocks.acquire(Arrays.asList("a", "b"), "other")) {
                    return h.names().size();
                }
            }).get(5, TimeUnit.SECONDS)).as("nothing leaked by the refused call").isEqualTo(2);
        } finally {
            ex.shutdown();
        }
    }

    @Test
    void closingOnAnotherThreadIsRefusedAndTheOwnerCanStillRelease() throws Exception {
        TestLocks.Held h = TestLocks.acquire(Arrays.asList("owned"), "t");
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(() -> {
                try {
                    ex.submit(() -> { h.close(); return null; }).get(5, TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException e) {
                    throw e.getCause();
                }
            }).isInstanceOf(IllegalStateException.class).hasMessageContaining("thread that took it");
            h.close();
            assertThat(ex.submit(() -> {
                try (TestLocks.Held o = TestLocks.acquire(Arrays.asList("owned"), "o")) {
                    return true;
                }
            }).get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            ex.shutdown();
        }
    }

    @Test
    void namesAreValidatedSortedAndDeduplicated() {
        assertThat(TestLocks.names(Arrays.asList(" db ", "mail", "db", "", null, "a.b:c-d_1"))).containsExactly("a.b:c-d_1", "db", "mail");
        assertThatThrownBy(() -> TestLocks.names(Arrays.asList("bad name"))).hasMessageContaining("Invalid lock name");
        assertThatThrownBy(() -> TestLocks.names(Arrays.asList("$x"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(TestLocks.names(null)).isEmpty();
    }

    @Test
    void closeIsIdempotentAndNoneHoldsNothing() throws Exception {
        TestLocks.Held h = TestLocks.acquire(Arrays.asList("once"), "t");
        h.close();
        h.close();
        assertThat(TestLocks.acquire(Collections.<String>emptyList(), "t")).isSameAs(TestLocks.NONE);
    }

    /** From the blind verifier (Δ236 round 1). */
    @Test
    void lockIsReleasedWhenAnExceptionEscapesTheBody() throws Exception {
        assertThatThrownBy(() -> {
            try (TestLocks.Held h = TestLocks.acquire(Arrays.asList("adv-ex"), "t")) {
                throw new IllegalStateException("boom");
            }
        }).hasMessage("boom");
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            assertThat(ex.submit(() -> {
                try (TestLocks.Held h = TestLocks.acquire(Arrays.asList("adv-ex"), "o")) { return true; }
            }).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { ex.shutdownNow(); }
    }

    /** From the blind verifier (Δ236 round 1). */
    @Test
    void interruptWhileWaitingLeavesNothingHeld() throws Exception {
        TestLocks.Held h = TestLocks.acquire(Arrays.asList("adv-int-a", "adv-int-b"), "holder");
        AtomicInteger outcome = new AtomicInteger();
        Thread t = new Thread(() -> {
            try {
                TestLocks.acquire(Arrays.asList("adv-int-0", "adv-int-b"), "waiter");   // takes adv-int-0, waits on b
                outcome.set(1);
            } catch (InterruptedException e) {
                outcome.set(2);
            }
        });
        t.start();
        Thread.sleep(200);
        t.interrupt();
        t.join(5000);
        assertThat(outcome.get()).isEqualTo(2);
        h.close();
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {   // adv-int-0 must have been given back by the interrupted waiter
            assertThat(ex.submit(() -> {
                try (TestLocks.Held x = TestLocks.acquire(Arrays.asList("adv-int-0", "adv-int-b"), "o")) { return true; }
            }).get(5, TimeUnit.SECONDS)).isTrue();
        } finally { ex.shutdownNow(); }
    }

}

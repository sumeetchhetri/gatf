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
package com.gatf.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.gatf.schedule.RunRecord;
import com.gatf.schedule.RunRecord.Status;
import com.gatf.secret.Redactor;

/** Δ198: a failing notifier never fails the run; bounded retries, a timeout on every call. */
class NotifyDispatcherTest {

    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    final List<Long> pauses = Collections.synchronizedList(new ArrayList<>());

    NotifyDispatcher dispatcher(int timeoutMs, int retries) {
        return new NotifyDispatcher(timeoutMs, retries, 1000, log::add, pauses::add);
    }

    static NotifyMessage msg() {
        RunRecord r = new RunRecord();
        r.id = "r1";
        r.scheduleId = "s";
        r.status = Status.FAILED;
        return NotifyMessage.of(r, null, null, null);
    }

    @Test
    void transientFailuresAreRetriedWithDoublingPausesThenSucceed() {
        AtomicInteger calls = new AtomicInteger();
        NotifyDispatcher d = dispatcher(1000, 3);
        NotifyDispatcher.Result r = d.deliver("hook", (m, t) -> {
            if (calls.incrementAndGet() < 3) throw new IOException("HTTP 503");
        }, msg());
        assertThat(r.sent).isTrue();
        assertThat(r.attempts).isEqualTo(3);
        assertThat(pauses).containsExactly(1000L, 2000L);
        assertThat(log).anyMatch(l -> l.contains("attempt 1 failed (HTTP 503); retrying"));
        d.shutdown(0);
    }

    @Test
    void retriesAreBounded() {
        AtomicInteger calls = new AtomicInteger();
        NotifyDispatcher d = dispatcher(1000, 2);
        NotifyDispatcher.Result r = d.deliver("hook", (m, t) -> {
            calls.incrementAndGet();
            throw new IOException("Connection refused");
        }, msg());
        assertThat(r.sent).isFalse();
        assertThat(calls.get()).isEqualTo(3);
        assertThat(r.error).isEqualTo("Connection refused");
        d.shutdown(0);
    }

    @Test
    void permanentFailuresAreNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        NotifyDispatcher d = dispatcher(1000, 5);
        NotifyDispatcher.Result r = d.deliver("hook", (m, t) -> {
            calls.incrementAndGet();
            throw new Notifier.Permanent("HTTP 404");
        }, msg());
        assertThat(r.sent).isFalse();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(pauses).isEmpty();
        d.shutdown(0);
    }

    @Test
    void aHangingCallIsCutOffByTheHardTimeoutAndInterrupted() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        NotifyDispatcher d = dispatcher(100, 0);
        long t0 = System.nanoTime();
        NotifyDispatcher.Result r = d.deliver("smtp", (m, t) -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                interrupted.countDown();
                throw e;
            }
        }, msg());
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertThat(r.sent).isFalse();
        assertThat(r.error).startsWith("timed out after");
        assertThat(ms).isLessThan(100 + NotifyDispatcher.GRACE_MS + 2000);
        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        d.shutdown(0);
    }

    @Test
    void submitNeverBlocksNeverThrowsAndDropsBeyondTheQueue() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        NotifyDispatcher d = dispatcher(30_000, 0);
        Notifier slow = (m, t) -> release.await();
        long t0 = System.nanoTime();
        for (int i = 0; i < NotifyDispatcher.QUEUE + 5; i++) d.submit("slow", slow, msg());
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isLessThan(2000);
        assertThat(log).anyMatch(l -> l.contains("dropped 'failed' for run r1"));
        release.countDown();
        d.shutdown(10_000);
    }

    @Test
    void errorsAndLogLinesAreMaskedAndCannotForgeLines() {
        String secret = "dispatch-secret-" + System.nanoTime();
        Redactor.register(secret);
        NotifyDispatcher d = dispatcher(1000, 0);
        NotifyDispatcher.Result r = d.deliver("x\nforged", (m, t) -> {
            throw new IllegalStateException("bad " + secret);
        }, msg());
        d.log("notifier x\nforged: " + r.error);
        assertThat(r.error).doesNotContain(secret).contains("***");
        assertThat(log).allMatch(l -> !l.contains(secret) && !l.contains("\n"));
        d.shutdown(0);
    }

    @Test
    void aSlowNotifierNeverHoldsUpAnother() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch fastDone = new CountDownLatch(1);
        NotifyDispatcher d = dispatcher(30_000, 0);
        d.submit("slow", (m, t) -> release.await(), msg());
        d.submit("fast", (m, t) -> fastDone.countDown(), msg());
        assertThat(fastDone.await(5, TimeUnit.SECONDS)).isTrue();
        release.countDown();
        assertThat(d.drain(10_000)).isTrue();
        d.shutdown(0);
        d.submit("late", (m, t) -> { }, msg());
        assertThat(log).anyMatch(l -> l.contains("notifier late: dropped") && l.contains("shut down"));
    }
}

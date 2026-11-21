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
package com.gatf.selenium;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Δ240g: an element search that misses (not there yet, not visible yet) retries every 100, 200, 200 ... ms instead
 * of every granularity (1 s), and still gives up after the legacy loop's total wait, on a fake clock.
 */
class WebFirstPollTest {

    /** A clock that moves when the loop sleeps or an attempt costs time. */
    static final class FakeClock implements Actionability.Clock {
        long t = 10_000;
        public long now() { return t; }
        public void sleep(long ms) { t += ms; }
    }

    /** Outcome of {@link #search}: when the loop returned (found) or gave up, and how many attempts it made. */
    static final class Run {
        boolean found;
        long at;
        int attempts;
    }

    /**
     * The handleWaitFuncWL miss path: attempt (costs {@code attemptMs}), return when the element is there, else ask
     * the poll and sleep. {@code appearsAt}: the time the element shows up, or -1 for never.
     */
    static Run search(FakeClock c, long timeOutCounter, long granularity, long appearsAt, long attemptMs) {
        Run r = new Run();
        WebFirst.Poll poll = null;
        while (true) {
            c.sleep(attemptMs);
            r.attempts++;
            if (appearsAt >= 0 && c.now() >= appearsAt) { r.found = true; r.at = c.now(); return r; }
            if (poll == null) poll = new WebFirst.Poll(WebFirst.Poll.budget(timeOutCounter, granularity), granularity, c);
            long w = poll.next();
            if (w < 0) { r.at = c.now(); return r; }
            c.sleep(w);
        }
    }

    /** The loop before Δ240g: sleep(granularity) per miss, give up when counter++ >= timeOutCounter. */
    static Run legacy(FakeClock c, long timeOutCounter, long granularity, long appearsAt, long attemptMs) {
        Run r = new Run();
        int counter = 0;
        while (true) {
            c.sleep(attemptMs);
            r.attempts++;
            if (appearsAt >= 0 && c.now() >= appearsAt) { r.found = true; r.at = c.now(); return r; }
            c.sleep(granularity);
            if (counter++ >= timeOutCounter) { r.at = c.now(); return r; }
        }
    }

    @Test
    void retriesAt100Then200Ms() {
        FakeClock c = new FakeClock();
        WebFirst.Poll p = new WebFirst.Poll(WebFirst.Poll.budget(60, 1000), 1000, c);
        List<Long> waits = new ArrayList<Long>();
        for (int i = 0; i < 5; i++) { long w = p.next(); waits.add(w); c.sleep(w); }
        assertThat(waits).containsExactly(100L, 200L, 200L, 200L, 200L);
        assertThat(p.elapsed()).isEqualTo(900L);
    }

    @Test
    void theBenchWelcomeCheckPassesWithin300MsOfTheTextAppearing() {
        // the fixture sets the text ~50 ms after the click; a WebDriver round trip ~20 ms
        FakeClock c = new FakeClock();
        long appears = c.t + 20 + 50;
        Run now = search(c, 60, 1000, appears, 20);
        assertThat(now.found).isTrue();
        assertThat(now.at - appears).isLessThanOrEqualTo(300L);

        FakeClock l = new FakeClock();
        Run before = legacy(l, 60, 1000, l.t + 20 + 50, 20);
        assertThat(before.at - (10_000 + 70)).isGreaterThanOrEqualTo(950L);   // the ~1.0 s Sumeet's log showed
    }

    @Test
    void aMissingElementStillFailsAtTheConfiguredLength() {
        for (long[] tg : new long[][] { { 60, 1000 }, { 10, 1000 }, { 5, 500 }, { 0, 1000 }, { 3, 50 } }) {
            FakeClock c = new FakeClock();
            long start = c.t;
            Run r = search(c, tg[0], tg[1], -1, 20);
            long budget = (tg[0] + 1) * tg[1];
            assertThat(r.found).isFalse();
            // from the first miss (after the first attempt) to giving up: the budget plus the last attempt, never less
            assertThat(r.at - (start + 20)).isBetween(budget, budget + 20);
            FakeClock l = new FakeClock();
            Run old = legacy(l, tg[0], tg[1], -1, 20);
            // never later than before by more than one attempt (the old loop paid an attempt per granule)
            assertThat(r.at - start).isLessThanOrEqualTo(old.at - 10_000 + 20);
            assertThat(old.at - 10_000 - (tg[0] + 1) * 20).isEqualTo(budget);
        }
    }

    @Test
    void neverWaitsLongerThanTheGranularityOrWhatIsLeft() {
        FakeClock c = new FakeClock();
        WebFirst.Poll p = new WebFirst.Poll(WebFirst.Poll.budget(3, 50), 50, c);   // setSleepGranularity 50
        List<Long> waits = new ArrayList<Long>();
        long w;
        while ((w = p.next()) >= 0) { waits.add(w); c.sleep(w); }
        assertThat(waits).containsExactly(50L, 50L, 50L, 50L);
        FakeClock d = new FakeClock();
        WebFirst.Poll q = new WebFirst.Poll(250, 1000, d);
        assertThat(q.next()).isEqualTo(100L); d.sleep(100);
        assertThat(q.next()).isEqualTo(150L); d.sleep(150);   // only what is left of the budget
        assertThat(q.next()).isEqualTo(-1L);
    }

    @Test
    void anIfConditionKeepsItsShortWait() {
        // `if ?? ...` passes a small counter (noExcep): one granule, now polled instead of a single 1 s sleep
        FakeClock c = new FakeClock();
        Run r = search(c, 0, 1000, -1, 10);
        assertThat(r.at - 10_000).isBetween(1010L, 1020L);
        assertThat(r.attempts).isGreaterThan(2);
    }

    @Test
    void budgetIsTheLegacyTotalAndSafeAtTheEdges() {
        assertThat(WebFirst.Poll.budget(60, 1000)).isEqualTo(61_000L);
        assertThat(WebFirst.Poll.budget(-5, 1000)).isEqualTo(1000L);
        assertThat(WebFirst.Poll.budget(0, 0)).isEqualTo(1L);
        assertThat(WebFirst.Poll.budget(Integer.MAX_VALUE, 1000)).isPositive();
        FakeClock c = new FakeClock();
        WebFirst.Poll p = new WebFirst.Poll(0, 0, c);
        assertThat(p.next()).isEqualTo(-1L);
    }

    @Test
    void restartGivesAFreshBudgetFromTheNextMiss() {
        FakeClock c = new FakeClock();
        WebFirst.Poll p = new WebFirst.Poll(300, 1000, c);
        long w;
        while ((w = p.next()) >= 0) c.sleep(w);
        assertThat(p.elapsed()).isEqualTo(300L);
        c.sleep(5_000);   // paused on the missing element (auto-pause) meanwhile
        p.restart(200);
        assertThat(p.elapsed()).isZero();
        assertThat(p.budgetMs()).isEqualTo(200L);
        assertThat(p.next()).isEqualTo(100L);   // the backoff restarts too
        c.sleep(100);
        assertThat(p.next()).isEqualTo(100L);
        c.sleep(100);
        assertThat(p.next()).isEqualTo(-1L);
        p.restart(-1);
        assertThat(p.budgetMs()).isZero();
    }

    @Test
    void aPauseMidWaitDoesNotUseUpTheSearchBudget() {
        // the verifier's case: a 60 s search, paused at 5 s for 70 s, resumed without an edit
        FakeClock c = new FakeClock();
        WebFirst.Poll p = new WebFirst.Poll(WebFirst.Poll.budget(60, 1000), 1000, c);
        long w;
        while (p.elapsed() < 5_000 && (w = p.next()) >= 0) c.sleep(w);
        p.pause();
        c.sleep(70_000);
        assertThat(p.elapsed()).isBetween(5_000L, 5_200L);
        p.resume();
        assertThat(p.next()).isPositive();
        long resumed = c.t;
        while ((w = p.next()) >= 0) c.sleep(w);
        assertThat(c.t - resumed).isBetween(61_000L - 5_200L, 61_000L - 5_000L);
    }

    @Test
    void webFirstRetriesOfAFoundElementAreNotCountedAndNextResumes() {
        FakeClock c = new FakeClock();
        WebFirst.Poll p = new WebFirst.Poll(1_000, 1000, c);
        c.sleep(p.next());          // a miss: 100 ms
        p.pause();                  // found but false: 9 s of assertTimeout retries
        p.pause();                  // idempotent
        c.sleep(9_000);
        assertThat(p.elapsed()).isEqualTo(100L);
        assertThat(p.next()).isEqualTo(200L);   // missing again: next() resumes the clock
        assertThat(p.elapsed()).isEqualTo(100L);
        p.resume();                 // no-op while running
        WebFirst.Poll q = new WebFirst.Poll(1_000, 1000, c);
        q.pause(); q.resume();      // before the first miss: nothing to stop
        assertThat(q.elapsed()).isZero();
    }
}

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

/**
 * M2 — web-first assertions. A value assertion ({@code ?? css@h1 text ="Welcome"}) whose element is found but whose
 * condition does not hold yet is retried until {@code assertTimeout} (default 5 s) instead of failing at once, so
 * late-rendered text passes without an explicit wait. The budget starts at the first mismatch: the element search
 * itself is still bounded by the statement's {@code ??N} / global timeout. Pure: no Selenium types.
 */
public final class WebFirst {

    public static final long DEFAULT_ASSERT_TIMEOUT_MS = 5000L;
    /** Poll interval between retries (capped by the script's timeout granularity). */
    public static final long POLL_MS = 200L;

    private WebFirst() {}

    /** An element was found but the asserted condition was false. Same message as the legacy failure. */
    public static final class Mismatch extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String condition;

        public Mismatch(String message, String condition) {
            super(message);
            this.condition = condition;
        }

        /** The condition that did not hold, e.g. {@code text = "Welcome"}; may be null. */
        public String getCondition() { return condition; }

        /** The final failure after retrying: names the condition and how long it was retried. */
        public Mismatch after(long waitedMs) {
            String m = getMessage() == null ? "Assertion failed" : getMessage().trim();
            Mismatch e = new Mismatch(m + (condition == null ? "" : ": " + condition) + " still false after " + waitedMs + " ms", condition);
            e.setStackTrace(getStackTrace());
            return e;
        }
    }

    /** {@code subselector oper "value"} for the failure message, e.g. {@code text = "Welcome"}. */
    public static String describe(String subselector, String oper, String value, String[] values) {
        StringBuilder b = new StringBuilder(subselector == null ? "value" : subselector);
        if (oper != null) b.append(' ').append(oper);
        if (value != null) b.append(" \"").append(value).append('"');
        else if (values != null && values.length > 0) b.append(" ").append(java.util.Arrays.toString(values));
        return b.toString();
    }

    /** One assertion's retry budget; the clock starts at the first {@link #retry()} (the first mismatch). */
    public static final class Budget {
        private final long timeoutMs;
        private final Actionability.Clock clock;
        private long start = -1;

        public Budget(long timeoutMs, Actionability.Clock clock) {
            this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_ASSERT_TIMEOUT_MS;
            this.clock = clock;
        }

        /** Called on each mismatch: true while the budget allows another attempt. */
        public boolean retry() {
            long now = clock.now();
            if (start < 0) start = now;
            return now - start < timeoutMs;
        }

        public long elapsed() { return start < 0 ? 0 : clock.now() - start; }

        public long timeoutMs() { return timeoutMs; }
    }

    /** Δ240g: the first retry after a miss; later ones wait {@link #POLL_MS} (Playwright-style 100, 200, 200, ...). */
    public static final long FIRST_POLL_MS = 100L;

    /**
     * Δ240g: the retry cadence of an element search that missed (not found yet, not visible yet, or still present
     * while waiting for it to go). It used to sleep the script's timeout granularity (1 s) between attempts, so text
     * that appeared 50 ms after a miss was seen up to a second later. The total wait is unchanged: the legacy loop gave
     * up after {@code timeOutCounter + 1} sleeps of the granularity ({@link #budget}); now the attempts come every
     * 100, 200, 200 ... ms (never more often than the granularity allows) until that much wall time has passed since
     * the first miss, with one last attempt at the deadline. The clock starts at the first {@link #next()}.
     */
    public static final class Poll {
        private final Actionability.Clock clock;
        private final long capMs;
        private long budgetMs;
        private long start = -1;
        private long pausedAt = -1;
        private int polls;

        /** @param capMs the longest single wait (the script's granularity), at least 1 ms */
        public Poll(long budgetMs, long capMs, Actionability.Clock clock) {
            this.budgetMs = Math.max(0, budgetMs);
            this.capMs = Math.max(1, capMs);
            this.clock = clock;
        }

        /** The legacy loop's total wait: {@code (timeOutCounter + 1) * granularity}; a negative counter counts as 0. */
        public static long budget(long timeOutCounter, long granularityMs) {
            return (Math.max(0, timeOutCounter) + 1) * Math.max(1, granularityMs);
        }

        /** After a miss: how long to wait before the next attempt, or -1 when the budget is spent (the miss is final). */
        public long next() {
            resume();
            long now = clock.now();
            if (start < 0) start = now;
            long left = start + budgetMs - now;
            if (left <= 0) return -1;
            long step = polls++ == 0 ? FIRST_POLL_MS : POLL_MS;
            return Math.max(1, Math.min(Math.min(step, capMs), left));
        }

        /**
         * Δ240g: stop the clock (a pause on the search, or a web-first retry of a found element): time until
         * {@link #resume()} does not count against the budget, as the legacy retry counter did not advance then.
         */
        public void pause() {
            if (start >= 0 && pausedAt < 0) pausedAt = clock.now();
        }

        /** Restart the clock {@link #pause()} stopped; no-op when it is running. */
        public void resume() {
            if (pausedAt >= 0) {
                if (start >= 0) start += clock.now() - pausedAt;
                pausedAt = -1;
            }
        }

        /** A fresh budget from the next miss on (auto-pause on a missing element resumes with a new one). */
        public void restart(long budgetMs) {
            this.budgetMs = Math.max(0, budgetMs);
            start = -1;
            pausedAt = -1;
            polls = 0;
        }

        /** Wall time since the first miss. */
        public long elapsed() { return start < 0 ? 0 : (pausedAt >= 0 ? pausedAt : clock.now()) - start; }

        public long budgetMs() { return budgetMs; }
    }
}

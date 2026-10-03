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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.gatf.secret.Redactor;

/**
 * Δ198: delivers notifications off the scheduler's run worker. A failing notifier never fails or delays the run:
 * <ul>
 * <li>{@link #submit} only queues; each notifier has its own queue (at most {@value #QUEUE} pending; beyond that a
 * notification is dropped and logged) and its own delivery thread, so a slow channel never holds up another;</li>
 * <li>a notifier's messages are sent in order; each attempt runs on a call thread with a hard timeout
 * ({@code timeoutMs} plus a small grace), after which it is interrupted and counts as failed;</li>
 * <li>timeouts, I/O errors, HTTP 408/429/5xx are retried up to {@code retries} more times with a doubling pause
 * (1 s, 2 s, 4 s ... at most 10 s); a {@link Notifier.Permanent} failure is not retried.</li>
 * </ul>
 * Every log line is masked with {@link Redactor} and stripped of control characters.
 */
final class NotifyDispatcher {

    static final int QUEUE = 64;
    static final int MAX_CALLS = 32;
    static final long GRACE_MS = 2000, MAX_PAUSE_MS = 10_000;

    interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    /** How one delivery ended. */
    static final class Result {
        final boolean sent;
        final int attempts;
        final String error;

        Result(boolean sent, int attempts, String error) {
            this.sent = sent;
            this.attempts = attempts;
            this.error = error;
        }
    }

    private final int timeoutMs, retries;
    private final long firstPauseMs;
    private final Consumer<String> log;
    private final Sleeper sleeper;
    private final java.util.Map<String, ThreadPoolExecutor> queues = new java.util.LinkedHashMap<>();
    private boolean closed;
    private final ExecutorService calls;

    NotifyDispatcher(int timeoutMs, int retries, Consumer<String> log) {
        this(timeoutMs, retries, 1000, log, Thread::sleep);
    }

    NotifyDispatcher(int timeoutMs, int retries, long firstPauseMs, Consumer<String> log, Sleeper sleeper) {
        this.timeoutMs = timeoutMs;
        this.retries = retries;
        this.firstPauseMs = firstPauseMs;
        this.log = log;
        this.sleeper = sleeper;
        // at most MAX_CALLS calls at once (all notifiers together): a call that ignores its interrupt cannot pile up threads
        this.calls = new ThreadPoolExecutor(0, MAX_CALLS, 30, TimeUnit.SECONDS, new java.util.concurrent.SynchronousQueue<>(),
                daemon("gatf-notify-call"), new ThreadPoolExecutor.AbortPolicy());
    }

    /** The notifier's queue, created on first use; null once shut down. */
    private synchronized ThreadPoolExecutor queue(String id) {
        if (closed) return null;
        return queues.computeIfAbsent(id, k -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE),
                daemon("gatf-notify-" + clean(k)), new ThreadPoolExecutor.AbortPolicy()));
    }

    private synchronized List<ThreadPoolExecutor> allQueues() {
        return new ArrayList<>(queues.values());
    }

    /** Queue one delivery; never throws, never blocks. */
    void submit(String id, Notifier n, NotifyMessage m) {
        ThreadPoolExecutor queue = queue(id);
        if (queue == null) {
            log("notifier " + id + ": dropped '" + m.event.word + "' for run " + m.runId + " (notifications are shut down)");
            return;
        }
        try {
            queue.execute(() -> {
                Result r = deliver(id, n, m);
                if (r.sent) log("notifier " + id + ": sent '" + m.event.word + "' for run " + m.runId
                        + (r.attempts > 1 ? " (attempt " + r.attempts + ")" : ""));
                else log("notifier " + id + ": gave up on run " + m.runId + " after " + r.attempts + " attempt(s): " + r.error);
            });
        } catch (RejectedExecutionException e) {
            log("notifier " + id + ": dropped '" + m.event.word + "' for run " + m.runId + " (" + QUEUE + " notifications already waiting)");
        }
    }

    /** Send with retries and a hard timeout per attempt. Never throws. */
    Result deliver(String id, Notifier n, NotifyMessage m) {
        String last = null;
        int attempt = 0;
        long pause = firstPauseMs;
        while (attempt <= retries) {
            attempt++;
            Future<?> f = null;
            try {
                f = calls.submit(() -> {
                    n.send(m, timeoutMs);
                    return null;
                });
                f.get(timeoutMs + GRACE_MS, TimeUnit.MILLISECONDS);
                return new Result(true, attempt, null);
            } catch (TimeoutException e) {
                f.cancel(true);
                last = "timed out after " + (timeoutMs + GRACE_MS) + " ms";
            } catch (ExecutionException e) {
                Throwable c = e.getCause() == null ? e : e.getCause();
                last = describe(c);
                if (c instanceof Notifier.Permanent) return new Result(false, attempt, last);
            } catch (InterruptedException e) {
                if (f != null) f.cancel(true);
                Thread.currentThread().interrupt();
                return new Result(false, attempt, "interrupted");
            } catch (RejectedExecutionException e) {
                last = "earlier calls that timed out are still running";   // retried after the pause
            }
            if (attempt <= retries) {
                log("notifier " + id + ": attempt " + attempt + " failed (" + last + "); retrying");
                try {
                    sleeper.sleep(pause);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new Result(false, attempt, last);
                }
                pause = Math.min(pause * 2, MAX_PAUSE_MS);
            }
        }
        return new Result(false, attempt, last);
    }

    static String describe(Throwable t) {
        String m = t.getMessage();
        boolean bare = m != null && (t instanceof Notifier.Permanent || t instanceof java.io.IOException);   // our own messages
        String s = bare ? m : t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
        return clip(Redactor.mask(s), 300);
    }

    void log(String m) {
        try {
            log.accept("[notify] " + clean(Redactor.mask(m)));
        } catch (RuntimeException ignored) {
            // logging must never break delivery
        }
    }

    /** Waits up to {@code ms} for queued deliveries (tests), then stops the threads. */
    void shutdown(long ms) {
        List<ThreadPoolExecutor> qs;
        synchronized (this) {
            closed = true;
            qs = new ArrayList<>(queues.values());
        }
        long until = System.currentTimeMillis() + ms;
        for (ThreadPoolExecutor q : qs) q.shutdown();
        for (ThreadPoolExecutor q : qs) {
            try {
                q.awaitTermination(Math.max(0, until - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        for (ThreadPoolExecutor q : qs) q.shutdownNow();
        calls.shutdownNow();
    }

    /** Waits until everything queued so far has been delivered or given up (tests). */
    boolean drain(long ms) {
        long until = System.currentTimeMillis() + ms;
        for (ThreadPoolExecutor q : allQueues()) {
            try {
                q.submit(() -> { }).get(Math.max(1, until - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                return false;
            }
        }
        return true;
    }

    static String clean(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(Character.isISOControl(c) || c == ' ' || c == ' ' ? '?' : c);
        }
        return b.toString();
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static ThreadFactory daemon(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}

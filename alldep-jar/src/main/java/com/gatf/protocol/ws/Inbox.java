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
package com.gatf.protocol.ws;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;

/**
 * Δ166: the bounded queue of messages received on one connection and not yet consumed by an expect step, plus the
 * connection's end state (closed with a code, or failed). Holds at most {@code capacity} messages; when full the
 * oldest is dropped and counted. Every wait has a timeout.
 */
public final class Inbox {

    public static final int DEFAULT_CAPACITY = 1000;
    /** Characters of unconsumed message data kept per connection (oldest messages dropped beyond it). */
    public static final long DEFAULT_MAX_CHARS = 8L << 20;

    /** One received message. {@code event} is the SSE event type (null for WebSocket). */
    public static final class Message {
        public final String event;
        public final String data;
        public final String id;

        public Message(String event, String data, String id) {
            this.event = event;
            this.data = data;
            this.id = id;
        }
    }

    /** What an await returned. Exactly one of {@code message}, {@code timedOut} or {@code ended} holds. */
    public static final class Result {
        public final Message message;
        public final boolean timedOut;
        public final boolean ended;
        public final int skipped;

        Result(Message message, boolean timedOut, boolean ended, int skipped) {
            this.message = message;
            this.timedOut = timedOut;
            this.ended = ended;
            this.skipped = skipped;
        }
    }

    private final int capacity;
    private final long maxChars;
    private long chars;
    private final ArrayDeque<Message> queue = new ArrayDeque<Message>();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private long dropped;
    private boolean ended;
    private Integer closeCode;
    private String closeReason;
    private Throwable failure;

    public Inbox() {
        this(DEFAULT_CAPACITY);
    }

    public Inbox(int capacity) {
        this(capacity, DEFAULT_MAX_CHARS);
    }

    public Inbox(int capacity, long maxChars) {
        if (capacity < 1 || maxChars < 1) throw new IllegalArgumentException("capacity and maxChars must be >= 1");
        this.capacity = capacity;
        this.maxChars = maxChars;
    }

    private static long size(Message m) {
        return m.data == null ? 0 : m.data.length();
    }

    public void add(Message m) {
        lock.lock();
        try {
            while (!queue.isEmpty() && (queue.size() >= capacity || chars + size(m) > maxChars)) {
                chars -= size(queue.removeFirst());
                dropped++;
            }
            queue.addLast(m);
            chars += size(m);
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** The peer closed the connection (WebSocket close frame or end of the SSE stream). The first end wins. */
    public void closed(Integer code, String reason) {
        lock.lock();
        try {
            if (!ended) {
                ended = true;
                closeCode = code;
                closeReason = reason;
            }
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    public void failed(Throwable t) {
        lock.lock();
        try {
            if (!ended) {
                ended = true;
                failure = t;
            }
            changed.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Consume messages in arrival order until one satisfies {@code accept}; the ones before it are consumed too
     * (they stay in the transcript). Waits at most {@code timeoutMs} for it.
     */
    public Result await(Predicate<Message> accept, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, timeoutMs));
        int skipped = 0;
        lock.lockInterruptibly();
        try {
            while (true) {
                while (!queue.isEmpty()) {
                    Message m = queue.removeFirst();
                    chars -= size(m);
                    if (accept.test(m)) return new Result(m, false, false, skipped);
                    skipped++;
                }
                if (ended) return new Result(null, false, true, skipped);
                long left = deadline - System.nanoTime();
                if (left <= 0) return new Result(null, true, false, skipped);
                changed.awaitNanos(left);
            }
        } finally {
            lock.unlock();
        }
    }

    /** Wait at most {@code timeoutMs} for the connection to end; true when it has. */
    public boolean awaitEnd(long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, timeoutMs));
        lock.lockInterruptibly();
        try {
            while (!ended) {
                long left = deadline - System.nanoTime();
                if (left <= 0) return false;
                changed.awaitNanos(left);
            }
            return true;
        } finally {
            lock.unlock();
        }
    }

    public boolean isEnded() {
        lock.lock();
        try {
            return ended;
        } finally {
            lock.unlock();
        }
    }

    public Integer closeCode() {
        lock.lock();
        try {
            return closeCode;
        } finally {
            lock.unlock();
        }
    }

    public String closeReason() {
        lock.lock();
        try {
            return closeReason;
        } finally {
            lock.unlock();
        }
    }

    public Throwable failure() {
        lock.lock();
        try {
            return failure;
        } finally {
            lock.unlock();
        }
    }

    public long dropped() {
        lock.lock();
        try {
            return dropped;
        } finally {
            lock.unlock();
        }
    }

    /** Characters of message data held (unconsumed). */
    public long pendingChars() {
        lock.lock();
        try {
            return chars;
        } finally {
            lock.unlock();
        }
    }

    public int pending() {
        lock.lock();
        try {
            return queue.size();
        } finally {
            lock.unlock();
        }
    }

    /** "open", "closed 1000 bye", "failed: …" */
    public String state() {
        lock.lock();
        try {
            if (!ended) return "open";
            if (failure != null) return "failed: " + failure;
            return "closed" + (closeCode == null ? "" : " " + closeCode) + (closeReason == null || closeReason.isEmpty() ? "" : " " + closeReason);
        } finally {
            lock.unlock();
        }
    }
}

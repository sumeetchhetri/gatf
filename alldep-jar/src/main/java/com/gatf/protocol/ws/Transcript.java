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
import java.util.ArrayList;
import java.util.List;

/**
 * Δ166: a bounded, thread-safe record of what crossed one WebSocket / SSE connection, for the report and the trace.
 * Keeps at most {@code maxEntries} entries (oldest dropped first, and counted) and truncates each entry's text to
 * {@code maxEntryChars}. Every text goes through {@link SecretMask#text(String)} on the way in.
 */
public final class Transcript {

    public static final int DEFAULT_MAX_ENTRIES = 500;
    public static final int DEFAULT_MAX_ENTRY_CHARS = 2048;

    /** Direction or kind of an entry. */
    public enum Dir {
        SENT(">"), RECEIVED("<"), INFO("*");

        final String mark;

        Dir(String mark) {
            this.mark = mark;
        }
    }

    public static final class Entry {
        public final long atMs;
        public final Dir dir;
        public final String text;

        Entry(long atMs, Dir dir, String text) {
            this.atMs = atMs;
            this.dir = dir;
            this.text = text;
        }
    }

    private final String name;
    private final int maxEntries;
    private final int maxEntryChars;
    private final long startNanos = System.nanoTime();
    private final ArrayDeque<Entry> entries = new ArrayDeque<Entry>();
    private long dropped;

    public Transcript(String name) {
        this(name, DEFAULT_MAX_ENTRIES, DEFAULT_MAX_ENTRY_CHARS);
    }

    public Transcript(String name, int maxEntries, int maxEntryChars) {
        if (maxEntries < 1 || maxEntryChars < 16) throw new IllegalArgumentException("transcript bounds too small");
        this.name = name;
        this.maxEntries = maxEntries;
        this.maxEntryChars = maxEntryChars;
    }

    public String name() {
        return name;
    }

    public void sent(String text) {
        add(Dir.SENT, text);
    }

    public void received(String text) {
        add(Dir.RECEIVED, text);
    }

    public void info(String text) {
        add(Dir.INFO, text);
    }

    public void add(Dir dir, String text) {
        String t = SecretMask.text(text == null ? "" : text);
        if (t.length() > maxEntryChars) {
            t = t.substring(0, maxEntryChars) + "… (" + (t.length() - maxEntryChars) + " more chars)";
        }
        long at = (System.nanoTime() - startNanos) / 1_000_000L;
        synchronized (entries) {
            if (entries.size() == maxEntries) {
                entries.removeFirst();
                dropped++;
            }
            entries.addLast(new Entry(at, dir, t));
        }
    }

    public List<Entry> entries() {
        synchronized (entries) {
            return new ArrayList<Entry>(entries);
        }
    }

    public long dropped() {
        synchronized (entries) {
            return dropped;
        }
    }

    public int size() {
        synchronized (entries) {
            return entries.size();
        }
    }

    /** One line per entry: {@code +<ms>ms <mark> <text>}, newlines in the text shown as \n. */
    public String render() {
        List<Entry> es;
        long d;
        synchronized (entries) {
            es = new ArrayList<Entry>(entries);
            d = dropped;
        }
        StringBuilder b = new StringBuilder();
        b.append("--- transcript ").append(name).append(" ---\n");
        if (d > 0) b.append("(").append(d).append(" earlier entries dropped)\n");
        for (Entry e : es) {
            b.append('+').append(e.atMs).append("ms ").append(e.dir.mark).append(' ')
                    .append(e.text.replace("\r", "\\r").replace("\n", "\\n")).append('\n');
        }
        return b.toString();
    }

    @Override
    public String toString() {
        return render();
    }
}

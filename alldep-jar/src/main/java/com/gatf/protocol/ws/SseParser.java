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

import java.io.IOException;
import java.io.Reader;

/**
 * Δ166: incremental parser for {@code text/event-stream} (the WHATWG server-sent events format): {@code event:},
 * {@code data:} (multi-line, joined with \n), {@code id:}, {@code retry:} and {@code :} comments; a blank line
 * dispatches the event. Lines and data are bounded so a misbehaving server cannot exhaust memory.
 */
public final class SseParser {

    public static final int DEFAULT_MAX_LINE_CHARS = 1 << 20;
    public static final int DEFAULT_MAX_DATA_CHARS = 4 << 20;

    /** Receives each dispatched event. */
    public interface Sink {
        void event(Inbox.Message m);
    }

    private final int maxDataChars;
    private String eventType;
    private StringBuilder data;
    private String lastId;
    private Long retry;

    public SseParser() {
        this(DEFAULT_MAX_DATA_CHARS);
    }

    public SseParser(int maxDataChars) {
        this.maxDataChars = maxDataChars;
    }

    /** Feed one line (without its terminator); returns the dispatched event, or null. */
    public Inbox.Message line(String line) {
        if (line.isEmpty()) return dispatch();
        if (line.charAt(0) == ':') return null;
        String field, value;
        int c = line.indexOf(':');
        if (c < 0) {
            field = line;
            value = "";
        } else {
            field = line.substring(0, c);
            value = line.substring(c + 1);
            if (value.startsWith(" ")) value = value.substring(1);
        }
        switch (field) {
        case "event":
            eventType = value;
            break;
        case "data":
            if (data == null) data = new StringBuilder();
            else if (data.length() < maxDataChars) data.append('\n');
            int room = maxDataChars - data.length();
            if (room > 0) data.append(value.length() <= room ? value : value.substring(0, room));
            break;
        case "id":
            if (value.indexOf('\0') < 0) lastId = value;
            break;
        case "retry":
            if (!value.isEmpty() && value.chars().allMatch(Character::isDigit) && value.length() < 18) retry = Long.parseLong(value);
            break;
        default:
            break;
        }
        return null;
    }

    private Inbox.Message dispatch() {
        StringBuilder d = data;
        String type = eventType;
        data = null;
        eventType = null;
        if (d == null) return null;
        return new Inbox.Message(type == null || type.isEmpty() ? "message" : type, d.toString(), lastId);
    }

    public Long retry() {
        return retry;
    }

    public String lastId() {
        return lastId;
    }

    /**
     * Read the whole stream, splitting lines on CRLF, LF or CR and dispatching each event to {@code sink}. A line
     * longer than {@code maxLineChars} is truncated (the rest is skipped). Returns at end of stream.
     */
    public void readAll(Reader in, int maxLineChars, Sink sink) throws IOException {
        StringBuilder line = new StringBuilder();
        boolean lastWasCr = false, first = true;
        char[] buf = new char[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            for (int i = 0; i < n; i++) {
                if (first) {
                    first = false;
                    if (buf[i] == '\uFEFF') continue;   // a leading byte-order mark is not part of the first field
                }
                char ch = buf[i];
                if (ch == '\n' && lastWasCr) {
                    lastWasCr = false;
                    continue;
                }
                lastWasCr = ch == '\r';
                if (ch == '\n' || ch == '\r') {
                    Inbox.Message m = line(line.toString());
                    line.setLength(0);
                    if (m != null) sink.event(m);
                } else if (line.length() < maxLineChars) {
                    line.append(ch);
                }
            }
        }
        // a final line without a terminator is discarded, and so is an undispatched event (per the spec)
    }
}

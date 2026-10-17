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
package com.gatf.selenium.trace;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Δ212 (wave 3, m6): under {@code browserProtocol} auto / hybrid, GATF asks Chrome and Edge sessions for a BiDi socket
 * ({@code webSocketUrl}). A Grid, device cloud or old driver that refuses it must not fail a session that worked before
 * Δ212: when new-session fails and GATF (not the user) added the capability, it is removed and the session is created
 * once more, which then runs on CDP only. One warning says so.
 */
public final class SocketFallback {

    private SocketFallback() {}

    /** Printed once for each session that falls back. */
    public static final String WARNING = "[gatf] WARNING: new session failed with webSocketUrl (WebDriver BiDi), which GATF asked for;"
            + " retrying once without it, so this session runs on CDP only. Set browserProtocol: cdp to skip the attempt.";

    /**
     * {@code attempt} once; if it fails with a new-session failure and {@code gatfAdded}, {@code strip} the capabilities
     * GATF added, warn, and {@code attempt} once more. A failed retry throws its own error with the first one suppressed.
     */
    public static <T> T create(Supplier<T> attempt, boolean gatfAdded, Runnable strip, Consumer<String> log) {
        try {
            return attempt.get();
        } catch (RuntimeException first) {
            if (!gatfAdded || !sessionRefused(first)) throw first;
            strip.run();
            if (log != null) log.accept(WARNING + " First failure: " + firstLine(first.getMessage()));
            try {
                return attempt.get();
            } catch (RuntimeException second) {
                if (second != first) second.addSuppressed(first);
                throw second;
            }
        }
    }

    /** A new-session failure: a SessionNotCreatedException, or a "session not created" / webSocketUrl message, anywhere in the cause chain. */
    public static boolean sessionRefused(Throwable t) {
        for (int i = 0; t != null && i < 16; i++, t = t.getCause()) {
            if (t.getClass().getSimpleName().equals("SessionNotCreatedException")) return true;
            String m = t.getMessage();
            if (m != null) {
                String l = m.toLowerCase(java.util.Locale.ROOT);
                if (l.contains("session not created") || l.contains("could not start a new session") || l.contains("websocketurl")) return true;
            }
        }
        return false;
    }

    static String firstLine(String s) {
        if (s == null) return "(no message)";
        int n = s.indexOf('\n');
        return n == -1 ? s : s.substring(0, n);
    }
}

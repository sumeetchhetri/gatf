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

import java.util.regex.Pattern;

/**
 * Δ230: a script whose browser never started (bad Chrome binary, unreachable Grid, driver crash at {@code open}).
 * <p>
 * A generated {@code execute()} creates each browser's driver ({@code setupDriver<browser>}) before {@code _execute},
 * outside the step try/catch, so a driver that fails to start escapes {@code execute()} while its session has no
 * driver (step failures, {@link SeleniumTest.GatfRunTimeError}, are caught inside). The executor used to hand that throwable to
 * {@code pushResult}, which re-threw it as a {@code FailureException} out of its own catch block: the script was
 * never recorded and the run printed "No tests were executed.". The executor now records it as this failure, whose
 * message starts with {@link #PREFIX}; the CI reports write it as a JUnit {@code <error type="BrowserStartFailure">}.
 * <p>
 * The message is the first line of the cause with any {@code user:password@} in a URL masked (a Grid URL may carry
 * credentials); the cause stays attached for the log. No Selenium types: testable without a browser.
 */
public final class BrowserStartFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Every browser-start failure message starts with this. */
    public static final String PREFIX = "Browser did not start: ";

    /** The JUnit {@code <error type>} of a browser-start failure. */
    public static final String JUNIT_TYPE = "BrowserStartFailure";

    private static final Pattern USERINFO = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)[^/\\s]+@");

    private BrowserStartFailure(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * {@code t} escaped {@code test.execute}: it is a browser-start failure when the current session has no driver yet
     * and {@code t} is neither a step failure ({@link SeleniumTest.GatfRunTimeError}) nor a JVM {@link Error}; then it
     * is wrapped. Anything else (a stopped run, a failure while a browser is open) is returned unchanged.
     */
    public static Throwable classify(SeleniumTest test, Throwable t) {
        if (t == null || t instanceof BrowserStartFailure || t instanceof SeleniumTest.GatfRunTimeError || t instanceof Error) return t;
        if (test != null && hasDriver(test)) return t;
        return new BrowserStartFailure(message(t), t);
    }

    private static boolean hasDriver(SeleniumTest test) {
        try {
            return test.get___d___() != null;
        } catch (RuntimeException noSession) {   // no session was created: the browser cannot have started
            return false;
        }
    }

    /** {@link #PREFIX} + the first non-blank line of {@code t}'s message (its class name if it has none), URL credentials masked. */
    public static String message(Throwable t) {
        String m = t == null ? null : t.getMessage();
        String line = null;
        if (m != null) {
            for (String l : m.split("\\R")) {
                if (!l.trim().isEmpty()) { line = l.trim(); break; }
            }
        }
        if (line == null) line = t == null ? "unknown error" : t.getClass().getName();
        return PREFIX + maskUserInfo(line);
    }

    /** A recorded error is a browser-start failure (the CI reports' JUnit {@code <error>} test). */
    public static boolean isStartFailure(String error) {
        return error != null && error.startsWith(PREFIX);
    }

    /** {@code scheme://user:pass@host} → {@code scheme://***@host}. */
    public static String maskUserInfo(String s) {
        return s == null ? null : USERINFO.matcher(s).replaceAll("$1***@");
    }

    /** Only the masked message: the cause's own text (which may hold the raw URL) is not repeated in the trace header. */
    @Override
    public String toString() {
        return getClass().getName() + ": " + getMessage();
    }

    /** The trace (its {@code Caused by:} lines included) with URL credentials masked: reports and logs carry it. */
    @Override
    public void printStackTrace(java.io.PrintWriter s) {
        java.io.StringWriter w = new java.io.StringWriter();
        super.printStackTrace(new java.io.PrintWriter(w, true));
        s.print(maskUserInfo(w.toString()));
        s.flush();
    }

    @Override
    public void printStackTrace(java.io.PrintStream s) {
        java.io.StringWriter w = new java.io.StringWriter();
        super.printStackTrace(new java.io.PrintWriter(w, true));
        s.print(maskUserInfo(w.toString()));
        s.flush();
    }
}

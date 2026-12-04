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

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Δ243a: the pause loop of a step's element search ({@code SeleniumTest.handleWaitFuncWL}), and the paused file as the
 * UI reads it. Pure. The loop used to sleep a second at a time, swallow {@link InterruptedException} and print its
 * message every second, so a Ctrl+C while a script was paused left the request thread waiting until the server's
 * grace period ran out ({@code Couldn't stop Thread[gatf-http-…]}).
 */
public final class PauseGate {

    private PauseGate() {
    }

    /** Printed once when a pause starts. */
    public static final String MESSAGE = "Script is currently in paused state......";
    /** How often a paused search looks at the pause and stop flags (ms). */
    public static final long POLL_MS = 250L;
    /** The message every stopped run ends with (the runners and the UI read it). */
    public static final String STOPPED = "Stopped Execution";

    /** A sleep that can be interrupted ({@code Thread::sleep} in production). */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    /**
     * Blocks while {@code paused} holds. {@code onPause} runs and {@code out} gets {@link #MESSAGE} once, when the pause
     * starts. Ends with {@code RuntimeException("Stopped Execution")} when {@code stop} is set (also when the stop and the
     * un-pause came together, as the shutdown hook sends them) or when the thread is interrupted, whose flag is set
     * again. {@code stop} may consume the request ({@code AcceptanceTestContext.isStopExecSet}): it is read at most once
     * per poll. Returns whether it paused.
     */
    public static boolean await(BooleanSupplier paused, BooleanSupplier stop, Runnable onPause, Consumer<String> out, Sleeper sleeper, long pollMs) {
        boolean was = false;
        while (paused.getAsBoolean()) {
            if (stop.getAsBoolean()) throw stopped();
            if (!was) {
                was = true;
                onPause.run();
                out.accept(MESSAGE);
            }
            try {
                sleeper.sleep(pollMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw stopped();
            }
            if (Thread.currentThread().isInterrupted()) throw stopped();
        }
        if (was && stop.getAsBoolean()) throw stopped();
        return was;
    }

    /** {@code RuntimeException("Stopped Execution")}. */
    public static RuntimeException stopped() {
        return new RuntimeException(STOPPED);
    }

    /**
     * The paused file as {@code /reports?action=pausedLineNo} reports it: relative to the test-case dir {@code base}, with
     * '/' separators, Windows drive letters and separators compared loosely ({@link SelFileLine#relative}). A file outside
     * {@code base} (or with no base) keeps its full path, with '/'. Applying it twice gives the same result.
     */
    public static String pausedFile(String file, String base) {
        return SelFileLine.relative(file, base);
    }

    /** The test-case dir a config names: {@code testCasesBasePath[/testCaseDir]}, absolute, or null without a base path. */
    public static String testDir(String testCasesBasePath, String testCaseDir) {
        if (testCasesBasePath == null) return null;
        java.io.File b = new java.io.File(testCasesBasePath);
        return (testCaseDir != null ? new java.io.File(b, testCaseDir) : b).getAbsolutePath();
    }
}

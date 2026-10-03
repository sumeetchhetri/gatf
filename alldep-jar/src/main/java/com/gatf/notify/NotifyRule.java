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

import java.util.List;
import java.util.Locale;

import com.gatf.schedule.RunRecord;

/**
 * Δ198: the rule engine. A finished run is one {@link Event}: {@code FAILED} (FAILED or ERROR), {@code RECOVERED}
 * (PASSED after a FAILED or ERROR run of the same schedule) or {@code PASSED}. A notifier's rules pick the events it sends:
 * {@code fail} → FAILED, {@code recover} → RECOVERED, {@code always} → every event.
 */
public enum NotifyRule {
    FAIL, RECOVER, ALWAYS;

    public enum Event {
        FAILED("failed"), RECOVERED("recovered"), PASSED("passed");

        public final String word;

        Event(String word) {
            this.word = word;
        }
    }

    /** {@code fail}, {@code recover} or {@code always} (any case); null for anything else. */
    public static NotifyRule parse(String s) {
        if (s == null) return null;
        switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "fail": return FAIL;
            case "recover": return RECOVER;
            case "always": return ALWAYS;
            default: return null;
        }
    }

    /** The event of a finished run; null when {@code run} has not finished (SKIPPED, QUEUED, RUNNING). */
    public static Event classify(RunRecord run, RunRecord previous) {
        if (run == null || run.status == null || !run.status.finished()) return null;
        if (run.status != RunRecord.Status.PASSED) return Event.FAILED;
        boolean prevBad = previous != null && (previous.status == RunRecord.Status.FAILED || previous.status == RunRecord.Status.ERROR);
        return prevBad ? Event.RECOVERED : Event.PASSED;
    }

    public boolean matches(Event e) {
        switch (this) {
            case FAIL: return e == Event.FAILED;
            case RECOVER: return e == Event.RECOVERED;
            default: return e != null;
        }
    }

    /** True if any of {@code rules} (as written in the file) matches {@code e}. Unknown rule names never match. */
    public static boolean any(List<String> rules, Event e) {
        if (rules == null || e == null) return false;
        for (String r : rules) {
            NotifyRule nr = parse(r);
            if (nr != null && nr.matches(e)) return true;
        }
        return false;
    }
}

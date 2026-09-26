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
package com.gatf.schedule;

/**
 * Δ197: runs one suite for a schedule and reports how it ended. The server's implementation calls the same executor the
 * console's Execute view uses; tests pass a fake. Called on the scheduler's run worker thread, one run at a time.
 */
@FunctionalInterface
public interface RunLauncher {

    final class Outcome {
        public final RunRecord.Status status;
        public final String message;

        public Outcome(RunRecord.Status status, String message) {
            this.status = status;
            this.message = message;
        }

        public static Outcome passed() {
            return new Outcome(RunRecord.Status.PASSED, null);
        }

        public static Outcome failed(String message) {
            return new Outcome(RunRecord.Status.FAILED, message);
        }
    }

    /** Runs the schedule's suite; a thrown exception is recorded as ERROR with its message. */
    Outcome launch(ScheduleSpec spec, RunRecord run) throws Exception;
}

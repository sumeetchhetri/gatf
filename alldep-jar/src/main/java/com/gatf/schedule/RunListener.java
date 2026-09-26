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
 * Δ197: called once for every scheduled run that finishes (PASSED, FAILED or ERROR; never for SKIPPED fires). This is the
 * hook Δ198 (notifications) implements: {@code previous} lets a rule tell "failed" from "recovered".
 *
 * <p>Register one with {@link Scheduler#addListener}, or ship it in a jar with a
 * {@code META-INF/services/com.gatf.schedule.RunListener} entry ({@link ScheduleService} loads those with
 * {@link java.util.ServiceLoader}). Listeners run on the run worker thread after the history entry is final; an exception
 * from one is logged and does not affect the run or other listeners. Records are copies: changing them changes nothing.
 */
public interface RunListener {

    /**
     * @param run      the finished run
     * @param previous the schedule's previous finished run, or null if this is its first
     */
    void runFinished(RunRecord run, RunRecord previous);
}

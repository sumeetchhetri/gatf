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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Δ197: one entry of the schedule run history: which schedule, what fired it, when it was queued, started and ended, how
 * it finished, and links to its report. Plain fields so Jackson writes it to the history file and the REST reply as is.
 * Every text field has been through {@link ScheduleRedactor#mask} before it is set.
 */
public class RunRecord {

    public enum Status {
        QUEUED, RUNNING, PASSED, FAILED, ERROR, SKIPPED;

        public boolean finished() {
            return this == PASSED || this == FAILED || this == ERROR;
        }
    }

    public enum Trigger {
        CRON, WEBHOOK, FILE_DROP, GIT_REF, MANUAL
    }

    public String id;
    public String scheduleId;
    public Trigger trigger;
    /** What fired it: the cron slot, the dropped file name, the new commit, the webhook delivery... (masked). */
    public String detail;
    public Status status;
    /** Why it was skipped, or the failure / error summary (masked, at most 500 characters). */
    public String message;
    public long firedAt;
    public Long startedAt;
    public Long endedAt;
    public Long durationMs;
    /** {@code reports}: the console's reports view; {@code history}: this entry in the Schedules view. */
    public Map<String, String> links = new LinkedHashMap<>();

    public RunRecord copy() {
        RunRecord r = new RunRecord();
        r.id = id;
        r.scheduleId = scheduleId;
        r.trigger = trigger;
        r.detail = detail;
        r.status = status;
        r.message = message;
        r.firedAt = firedAt;
        r.startedAt = startedAt;
        r.endedAt = endedAt;
        r.durationMs = durationMs;
        r.links = links == null ? new LinkedHashMap<>() : new LinkedHashMap<>(links);
        return r;
    }
}

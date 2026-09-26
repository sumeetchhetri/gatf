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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ197: the schedule run history, newest last, at most {@code keep} entries. Persisted (when a file is given) as JSON lines,
 * rewritten atomically on every change, so a restart keeps it. Entries a crash left QUEUED or RUNNING are closed as ERROR on
 * load. It lives beside the schedules file, not in {@code out/}, because a real run cleans {@code out/}.
 */
public final class ScheduleHistory {

    private static final ObjectMapper OM = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final File file;
    private final int keep;
    private final List<RunRecord> runs = new ArrayList<>();

    /** In memory only. */
    public ScheduleHistory(int keep) {
        this(null, keep);
    }

    public ScheduleHistory(File file, int keep) {
        this.file = file;
        this.keep = Math.max(1, keep);
        if (file != null && file.isFile()) load();
    }

    private void load() {
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                if (line.trim().isEmpty()) continue;
                try {
                    RunRecord r = OM.readValue(line, RunRecord.class);
                    if (r == null || r.id == null || r.scheduleId == null || r.status == null || r.trigger == null) continue;   // not a run
                    if (r.links == null) r.links = new java.util.LinkedHashMap<>();
                    if (r.status == RunRecord.Status.QUEUED || r.status == RunRecord.Status.RUNNING) {
                        r.status = RunRecord.Status.ERROR;
                        r.message = "the server stopped before this run finished";
                    }
                    runs.add(r);
                } catch (IOException bad) {
                    // one corrupt line never loses the rest
                }
            }
            trim();
        } catch (IOException e) {
            // unreadable history starts empty; the next write replaces it
        }
    }

    /** Adds or replaces (by id) a run; stores a copy. */
    public synchronized void put(RunRecord r) {
        RunRecord c = r.copy();
        for (int i = runs.size() - 1; i >= 0; i--) {
            if (c.id != null && c.id.equals(runs.get(i).id)) {
                runs.set(i, c);
                save();
                return;
            }
        }
        runs.add(c);
        trim();
        save();
    }

    /** Newest first; {@code scheduleId} null = all schedules. */
    public synchronized List<RunRecord> list(String scheduleId, int limit) {
        List<RunRecord> out = new ArrayList<>();
        for (int i = runs.size() - 1; i >= 0 && out.size() < limit; i--) {
            RunRecord r = runs.get(i);
            if (scheduleId == null || scheduleId.equals(r.scheduleId)) out.add(r.copy());
        }
        return out;
    }

    /** The newest finished run of a schedule other than {@code exceptId}, or null. */
    public synchronized RunRecord lastFinished(String scheduleId, String exceptId) {
        for (int i = runs.size() - 1; i >= 0; i--) {
            RunRecord r = runs.get(i);
            if (scheduleId.equals(r.scheduleId) && !r.id.equals(exceptId) && r.status != null && r.status.finished()) return r.copy();
        }
        return null;
    }

    private void trim() {
        while (runs.size() > keep) runs.remove(0);
    }

    private void save() {
        if (file == null) return;
        try {
            StringBuilder b = new StringBuilder();
            for (RunRecord r : runs) b.append(OM.writeValueAsString(r)).append('\n');
            File parent = file.getAbsoluteFile().getParentFile();
            Files.createDirectories(parent.toPath());
            File tmp = new File(parent, file.getName() + ".tmp");
            Files.write(tmp.toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            System.out.println("[schedules] could not write run history " + file + ": " + e.getMessage());
        }
    }
}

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
package com.gatf.ui;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.env.EnvProfiles;
import com.gatf.log.RunConsole;
import com.gatf.notify.RunDetails;
import com.gatf.schedule.RunRecord;

/**
 * Δ198: the details of a finished scheduled run for its notifications: the failed tests and results files from the run's
 * out folder ({@code gatf-results.json} / {@code gatf-junit.xml}, written by the CI reporter that
 * {@link ScheduleRunLauncher} turns on while notifications are configured) and the active environment profile.
 * <p>
 * {@link #capture} runs inside the launcher, while {@link RunGate} still keeps console runs out, so a console run that
 * starts right after cannot swap the files or the profile. {@link #apply} (the notify listener, on the run worker) takes
 * the captured details by run id; without one it reads the out folder itself.
 */
public class ScheduleRunDetails implements Function<RunRecord, RunDetails> {

    /** Captured but not yet taken; only a few runs can be in between. */
    private static final int KEEP = 16;
    private static final Map<String, RunDetails> CAPTURED = new LinkedHashMap<>();

    private final GatfConfigToolMojoInt mojo;

    public ScheduleRunDetails(GatfConfigToolMojoInt mojo) {
        this.mojo = mojo;
    }

    /** Read the run's details now. Never throws. */
    static void capture(RunRecord run, GatfConfigToolMojoInt mojo) {
        if (run == null || run.id == null) return;
        RunDetails d;
        try {
            d = read(run, mojo);
        } catch (RuntimeException e) {
            return;
        }
        synchronized (CAPTURED) {
            CAPTURED.put(run.id, d);
            while (CAPTURED.size() > KEEP) CAPTURED.remove(CAPTURED.keySet().iterator().next());
        }
    }

    @Override
    public RunDetails apply(RunRecord run) {
        synchronized (CAPTURED) {
            RunDetails d = CAPTURED.remove(run.id);
            if (d != null) return d;
        }
        return read(run, mojo);
    }

    static RunDetails read(RunRecord run, GatfConfigToolMojoInt mojo) {
        String profile = EnvProfiles.active();
        File out = null;
        String dir = RunConsole.reportDir();
        if (dir != null) out = new File(dir);
        if (out == null || !out.isDirectory()) {
            AcceptanceTestContext c = mojo == null ? null : mojo.getContext();
            try {
                out = c == null ? null : c.getOutDir();
            } catch (RuntimeException e) {
                out = null;
            }
        }
        long since = run.startedAt != null ? run.startedAt : run.firedAt;
        return RunDetails.fromOutDir(out, since, profile);
    }
}

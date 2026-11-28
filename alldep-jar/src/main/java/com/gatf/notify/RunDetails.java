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

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ198: what a notification says beyond the {@link com.gatf.schedule.RunRecord}: the failed tests, the environment
 * profile, and the results files that may be attached. The server builds one per finished run (see
 * {@code com.gatf.ui.ScheduleRunDetails}); every field is optional.
 */
public final class RunDetails {

    /** Results files bigger than this are neither read for failed tests nor attached. */
    static final long MAX_FILE_BYTES = 2L * 1024 * 1024;
    static final String RESULTS_JSON = "gatf-results.json", JUNIT_XML = "gatf-junit.xml";

    public static final class Failure {
        public final String name;
        public final String error;

        public Failure(String name, String error) {
            this.name = name;
            this.error = error;
        }
    }

    public final List<Failure> failedTests;
    /** The Δ173 environment profile, or null. */
    public final String profile;
    /** Files that may be attached to an email (results JSON, JUnit XML). */
    public final List<File> attachments;

    public RunDetails(List<Failure> failedTests, String profile, List<File> attachments) {
        this.failedTests = failedTests == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(failedTests));
        this.profile = profile == null || profile.isBlank() ? null : profile;
        this.attachments = attachments == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(attachments));
    }

    public static RunDetails empty() {
        return new RunDetails(null, null, null);
    }

    /**
     * Reads the run's CI results from {@code outDir} ({@code gatf-results.json}, {@code gatf-junit.xml}) when they were
     * written at or after {@code sinceMs}, give or take the file clock (see {@link #fresh}; older files belong to an
     * earlier run). The profile falls back to the
     * results file's {@code summary.env}. Never throws: unreadable files give no failures.
     */
    public static RunDetails fromOutDir(File outDir, long sinceMs, String profile) {
        List<Failure> failed = new ArrayList<>();
        List<File> files = new ArrayList<>();
        if (outDir != null) {
            File json = new File(outDir, RESULTS_JSON);
            if (fresh(json, sinceMs)) {
                files.add(json);
                try {
                    JsonNode root = new ObjectMapper().readTree(json);
                    for (JsonNode t : root.path("tests")) {
                        if (!"failed".equals(t.path("status").asText())) continue;
                        String suite = t.path("suite").asText(""), name = t.path("title").asText(t.path("name").asText(""));
                        String label = suite.isEmpty() ? name : suite + " › " + name;
                        failed.add(new Failure(label, t.path("error").isNull() ? null : t.path("error").asText(null)));
                    }
                    if (profile == null || profile.isBlank()) {
                        JsonNode env = root.path("summary").path("env");
                        if (env.isTextual()) profile = env.asText();
                    }
                } catch (Exception e) {
                    failed.clear();
                }
            }
            File junit = new File(outDir, JUNIT_XML);
            if (fresh(junit, sinceMs)) files.add(junit);
        }
        return new RunDetails(failed, profile, files);
    }

    /**
     * Δ240f: how far before the start of the run's first second a file's timestamp may be and still count. The kernel
     * stamps files from its coarse clock, which trails {@code System.currentTimeMillis()} by up to a tick (a few ms;
     * more on a loaded VM), so a file written just after a start in a second's first ms looked older than the run.
     */
    static final long MTIME_SLACK_MS = 100;

    /**
     * A results file of this run: written no earlier than {@link #MTIME_SLACK_MS} before the start of the second the run
     * started in (some file systems keep whole seconds, and the file clock trails the wall clock).
     */
    static boolean fresh(File f, long sinceMs) {
        long from = sinceMs - Math.floorMod(sinceMs, 1000L) - MTIME_SLACK_MS;
        return f.isFile() && f.length() <= MAX_FILE_BYTES && f.lastModified() >= from;
    }
}

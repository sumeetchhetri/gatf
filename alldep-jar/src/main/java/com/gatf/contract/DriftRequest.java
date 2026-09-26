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
package com.gatf.contract;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ167 — {@code GET /api/drift} without the HTTP layer: resolves the report row and spec (both confined to their
 * directories), picks the spec the test files' {@code contract} values name when none is given, and builds the drift map or a 400 body.
 */
public final class DriftRequest {

    private DriftRequest() {}

    /** HTTP status (200 or 400) and the JSON body. */
    public static final class Reply {
        public final int status;
        public final Map<String, Object> body;
        Reply(int status, Map<String, Object> body) { this.status = status; this.body = body; }
    }

    /**
     * @param outDir  the config's reports dir (canonical)
     * @param testDir the config's test-case dir (canonical); specs resolve under it
     */
    public static Reply handle(File outDir, File testDir, String report, String spec, String base) {
        if (report == null || report.trim().isEmpty()) return bad("report is required", null);
        File target = confined(outDir, report);
        if (target == null || !target.exists()) return bad("report must name a file or folder under the reports dir", null);
        File runDir = target.isDirectory() ? target : target.getParentFile();

        DriftSources.Result read = DriftSources.read(Collections.singletonList(runDir.toPath()), outDir.toPath(), null);
        java.util.TreeSet<String> seen = new java.util.TreeSet<String>(DriftSources.contractSpecsIn(testDir.toPath(), null));
        for (String c : read.contractSpecs) {   // reports written with the case kept (hand-made or future sidecars)
            File f = confined(testDir, c);
            if (f != null && f.isFile()) seen.add(c);
        }
        List<String> candidates = new ArrayList<String>(seen);
        String s = spec == null ? "" : spec.trim();
        if (s.isEmpty()) {
            if (candidates.size() != 1) return bad(candidates.isEmpty() ? "spec is required (no test file names a contract spec)"
                    : "spec is required (the test files name several specs)", candidates);
            s = candidates.get(0);
        }
        File specFile = confined(testDir, s);
        if (specFile == null || !specFile.isFile()) return bad("spec must name a file under the test dir", candidates);
        List<String> bases = base == null || base.trim().isEmpty() ? null : Collections.singletonList(base.trim());
        Map<String, Object> out;
        try {
            out = DriftReport.build(specFile, s, read, bases);
        } catch (IllegalArgumentException e) {
            return bad(e.getMessage(), candidates);
        } catch (Exception e) {
            return bad("spec unreadable: " + e.getClass().getSimpleName(), candidates);
        }
        out.put("report", report.trim());
        out.put("specs", candidates);
        return new Reply(200, out);
    }

    private static Reply bad(String message, List<String> specs) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("error", message);
        if (specs != null) m.put("specs", specs);
        return new Reply(400, m);
    }

    /** {@code rel} resolved under {@code dir}, or null when it escapes it or the filesystem rejects it (NUL). */
    static File confined(File dir, String rel) {
        try {
            if (rel.indexOf('\0') >= 0) return null;
            File d = dir.getCanonicalFile();
            File f = new File(d, rel.trim()).getCanonicalFile();
            return f.toPath().startsWith(d.toPath()) ? f : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}

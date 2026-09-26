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
package com.gatf.imports;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.gatf.executor.core.TestCase;

/**
 * Outcome of importing an external test artifact (Playwright spec, JMeter .jmx, cURL, Postman, HAR) into GATF.
 * Carries the generated file content, an unsupported-construct report, and summary stats.
 * For the API importers (JMeter, cURL, Postman, HAR), {@link #testCases} holds the built TestCase objects — the handler serializes them
 * with the same XmlMapper GATF uses everywhere else, so the output round-trips exactly.
 */
public class ImportResult {

    /** A source construct the importer could not translate (best-effort import, reported not silently dropped). */
    public static class Unsupported {
        public int line;
        public String construct;
        public String reason;
        /** Δ189: where in the source: "line 12", "item[0].item[2]", "entries[5]", "Test Plan › Users › Login". */
        public String location;
        /** Δ189: what it did to its request: "partial" (converted with a gap), "skipped" (not converted), "info". */
        public String impact = Impact.INFO;

        public Unsupported() {}

        public Unsupported(int line, String construct, String reason) {
            this.line = line;
            this.construct = construct;
            this.reason = reason;
            this.location = line > 0 ? "line " + line : null;
        }

        /** "line 12: construct — reason" style text for the CLI. */
        public String describe() {
            return (location == null || location.isEmpty() ? "" : location + ": ") + construct + " — " + reason;
        }
    }

    /** Δ189: the effect of a warning on the request it belongs to. */
    public static final class Impact {
        public static final String INFO = "info", PARTIAL = "partial", SKIPPED = "skipped";

        private Impact() {}
    }

    /**
     * Δ189: per-import fidelity: how many source requests (API importers) or statements (Playwright) there were, and how
     * many came over whole, with a gap (at least one warning), or not at all.
     */
    public static class Fidelity {
        public String unit = "request";
        public int requests;
        public int converted;
        public int partial;
        public int skipped;
        public int warnings;

        /** "12 requests: 9 converted, 2 partial, 1 skipped (7 warnings)". */
        public String summary() {
            return requests + " " + unit + (requests == 1 ? "" : "s") + ": " + converted + " converted, " + partial + " partial, "
                    + skipped + " skipped (" + warnings + " warning" + (warnings == 1 ? "" : "s") + ")";
        }

        @Override
        public String toString() {
            return summary();
        }
    }

    public String type;                 // playwright | jmeter | curl | postman | har | openapi | flow
    public String fileName;             // suggested output test-file name
    public String kind;                 // sel | xml
    public String content;              // generated seleasy or XML (filled by the importer/handler)
    public List<Unsupported> unsupported = new ArrayList<Unsupported>();
    public Map<String, Object> stats = new LinkedHashMap<String, Object>();
    // JMeter only: load settings from the first ThreadGroup, as GatfExecutorConfig keys (null if none)
    public Map<String, Object> loadConfig;
    // Postman collection variables / OpenAPI auth placeholders, as gatf-config globalVariables (null if none)
    public Map<String, Object> variables;

    // M17: extra files written beside the saved test file, keyed by suffix: "<test file base><suffix>" (e.g. ".targets.jsonl")
    public Map<String, String> sideFiles = new LinkedHashMap<String, String>();

    /** M17: the name a side file gets beside {@code testFile}: its base name without the extension, plus {@code suffix}. */
    public static String sideFileName(String testFile, String suffix) {
        String n = testFile == null ? "imported" : testFile.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        return n.replaceAll("\\.[A-Za-z0-9]+$", "") + suffix;
    }

    // API importers: the built cases; the handler serializes via WorkflowContextHandler.XOM for exact fidelity.
    @JsonIgnore
    public List<TestCase> testCases;

    /** Δ189: requests / converted / partial / skipped, set by {@link Importers} at the end of every import. */
    public Fidelity fidelity;

    // Δ189: source units (requests or statements) seen so far, and the worst impact each one got (absent = converted)
    @JsonIgnore
    private int sources;
    @JsonIgnore
    private final Map<Integer, String> sourceImpact = new LinkedHashMap<Integer, String>();
    @JsonIgnore
    private String unit = "request";

    public void unsupported(int line, String construct, String reason) {
        unsupported.add(new Unsupported(line, ImportSecrets.redactText(construct), ImportSecrets.redactText(reason)));
    }

    /** Δ189: a file-level warning (no request of its own) at {@code location}. */
    public Unsupported warn(String location, String construct, String reason) {
        // Δ189: a construct or reason may echo source text (a script line, a curl option): never with a credential in it
        Unsupported u = new Unsupported(0, ImportSecrets.redactText(construct), ImportSecrets.redactText(reason));
        u.location = location;
        unsupported.add(u);
        return u;
    }

    /** Δ189: registers one more source request (or statement) and returns its id (1-based). */
    public int source() {
        return ++sources;
    }

    /** Δ189: the unit {@link #fidelity} counts in ("request", "statement"). */
    public void unit(String u) {
        unit = u;
    }

    /** Δ189: a warning on source {@code src}: it came over with a gap. */
    public Unsupported partial(int src, String location, String construct, String reason) {
        return mark(src, Impact.PARTIAL, location, construct, reason);
    }

    /** Δ189: source {@code src} was not converted at all. */
    public Unsupported skipped(int src, String location, String construct, String reason) {
        return mark(src, Impact.SKIPPED, location, construct, reason);
    }

    /** Δ189: an informational note on source {@code src}; it still counts as converted. */
    public Unsupported note(int src, String location, String construct, String reason) {
        return mark(src, Impact.INFO, location, construct, reason);
    }

    private Unsupported mark(int src, String impact, String location, String construct, String reason) {
        Unsupported u = warn(location, construct, reason);
        u.impact = impact;
        if (src > 0 && !Impact.INFO.equals(impact) && !Impact.SKIPPED.equals(sourceImpact.get(src))) sourceImpact.put(src, impact);
        return u;
    }

    /** Δ189: marks {@code src} partial without a warning of its own (the same construct was reported already). */
    public void markPartial(int src) {
        if (src > 0 && !Impact.SKIPPED.equals(sourceImpact.get(src))) sourceImpact.put(src, Impact.PARTIAL);
    }

    /** Δ189: marks {@code src} skipped without a warning of its own (the reason was reported already). */
    public void markSkipped(int src) {
        if (src > 0) sourceImpact.put(src, Impact.SKIPPED);
    }

    /** True when source {@code src} has been marked skipped. */
    public boolean isSkipped(int src) {
        return Impact.SKIPPED.equals(sourceImpact.get(src));
    }

    /**
     * Δ189: the fidelity numbers. An importer that registered no sources (OpenAPI) counts its built test cases as
     * converted requests.
     */
    public Fidelity computeFidelity() {
        Fidelity f = new Fidelity();
        f.unit = unit;
        f.warnings = unsupported.size();
        if (sources == 0) {
            f.requests = f.converted = testCases != null ? testCases.size() : 0;
            return f;
        }
        f.requests = sources;
        for (String i : sourceImpact.values()) {
            if (Impact.SKIPPED.equals(i)) f.skipped++;
            else if (Impact.PARTIAL.equals(i)) f.partial++;
        }
        f.converted = f.requests - f.skipped - f.partial;
        return f;
    }

    public void stat(String k, Object v) {
        stats.put(k, v);
    }
}

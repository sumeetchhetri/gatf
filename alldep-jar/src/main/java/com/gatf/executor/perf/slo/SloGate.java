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
package com.gatf.executor.perf.slo;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.gatf.executor.perf.PerfSummary;
import com.gatf.executor.perf.slo.SloEvaluator.Sample;

/**
 * Δ169: the run-scoped SLO gate. The executor calls {@link #begin} at the start of an API run, {@link #record} after
 * each load-engine case, {@link #abortRequested} before starting one, and {@link #finish} once the run's reports are
 * written; the CLI then asks {@link #exitCode} for the run's exit code. Off (every call a no-op) unless the config has
 * an {@code slo} block with thresholds, so configs without one behave exactly as before.
 * <p>
 * Outputs, written by {@link #finish}:
 * <ul>
 *  <li>{@code gatf-slo.json} and {@code gatf-slo-junit.xml} in the out dir (next to {@code gatf-junit.xml});
 *      {@code -Dgatf.reporters} selects them like the other CI reports ({@code json}, {@code junit}, {@code none});</li>
 *  <li>an {@code slo} section added to the run's entry report sidecars ({@code api-index}, {@code load-report}, or
 *      the {@code index.data.json} api-report of a single-file run), shown by the report viewer;</li>
 *  <li>GitHub Actions {@code ::error} annotations per breach ({@code GITHUB_ACTIONS=true}), printed by {@link #exitCode}.</li>
 * </ul>
 */
public final class SloGate {

    private static final ObjectMapper OM = new ObjectMapper().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);

    private static List<SloThreshold> thresholds;   // null = off
    private static boolean ignoreMissing, abortEarly;
    private static String outDir;
    private static final List<Sample> samples = new ArrayList<Sample>();
    private static volatile String abortedBy;
    private static SloVerdict last;

    private SloGate() {}

    /**
     * Starts a run. Parses the thresholds up front so a bad one fails the run before any load is generated
     * ({@link IllegalArgumentException}). {@code outDir} is where the CI files go (the run's out dir).
     */
    public static synchronized void begin(SloConfig cfg, String outDir) {
        thresholds = null;
        samples.clear();
        abortedBy = null;
        last = null;
        SloGate.outDir = outDir;
        if (cfg == null || cfg.getThresholds() == null || cfg.getThresholds().trim().isEmpty()) return;
        List<SloThreshold> ts = SloThreshold.parseAll(cfg.getThresholds());
        ignoreMissing = cfg.ignoreMissing();
        abortEarly = cfg.isAbortEarly();
        thresholds = ts.isEmpty() ? null : ts;
    }

    public static synchronized boolean active() {
        return thresholds != null;
    }

    /** True once abort-early has fired: the caller skips the load-engine case it was about to start. */
    public static boolean abortRequested() {
        return abortedBy != null;
    }

    /** Why the run is aborting, for the skipped case's report. */
    public static String abortReason() {
        String a = abortedBy;
        return a == null ? null : "Skipped: SLO abort-early, threshold already breached: " + a;
    }

    /** Records one load-engine case's normalised results. Only the common numeric keys are kept. */
    public static synchronized void record(String name, String method, String url, List<Map<String, Object>> results) {
        if (thresholds == null || results == null) return;
        String ep = label(name, method, url);
        for (Map<String, Object> r : results) {
            if (r == null) continue;
            Map<String, Object> keep = new LinkedHashMap<String, Object>();
            for (String k : keys()) {
                Object v = r.get(k);
                if (v instanceof Number || ("tool".equals(k) && v instanceof String)) keep.put(k, v);
                else if (v instanceof String && SloEvaluator.dbl(v) != null) keep.put(k, SloEvaluator.dbl(v));
            }
            Sample s = new Sample(ep, keep);
            samples.add(s);
            if (abortEarly && abortedBy == null) {
                for (SloThreshold t : thresholds) {
                    if (SloEvaluator.finalLoss(t, s)) {
                        abortedBy = t.text + " (" + SloRedact.mask(ep) + ")";
                        break;
                    }
                }
            }
        }
    }

    /**
     * Evaluates the run, writes the CI files and the report section, and keeps the verdict for {@link #exitCode}.
     * Returns null when the gate is off. Never throws for I/O; {@code reportPath} may be null.
     */
    public static synchronized SloVerdict finish(String reportPath) {
        if (thresholds == null) return null;
        SloVerdict v = new SloVerdict(SloEvaluator.evaluate(thresholds, samples), ignoreMissing, abortedBy, samples.size());
        last = v;
        String sel = System.getProperty("gatf.reporters", "junit,json,github").toLowerCase(Locale.ROOT);
        if (!sel.contains("none") && outDir != null) {
            File out = new File(outDir);
            try {
                out.mkdirs();
                if (sel.contains("json")) {
                    Files.write(new File(out, "gatf-slo.json").toPath(),
                            OM.writerWithDefaultPrettyPrinter().writeValueAsBytes(v.toMap()));
                }
                if (sel.contains("junit")) {
                    Files.write(new File(out, "gatf-slo-junit.xml").toPath(), v.junitXml().getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException | RuntimeException e) {
                // a report write never decides the verdict
            }
        }
        if (reportPath != null) decorateSidecars(new File(reportPath), v);
        // the run is over: a later case outside a run (e.g. one executed from the UI) is neither recorded nor skipped
        thresholds = null;
        samples.clear();
        abortedBy = null;
        return v;
    }

    /**
     * Ends the run's gate whatever happened (the executor calls it in a {@code finally}): a run that threw before
     * {@link #finish} leaves no thresholds, samples or abort flag behind for later cases (e.g. one run from the UI).
     */
    public static synchronized void end() {
        thresholds = null;
        samples.clear();
        abortedBy = null;
    }

    /** The verdict of the last {@link #finish}, or null. */
    public static synchronized SloVerdict lastVerdict() {
        return last;
    }

    /**
     * The CLI's exit code: {@code suiteRc} when the gate was off or the suite already failed, else 3 on a breach.
     * Prints the SLO summary (and GitHub annotations) to {@code out}.
     */
    public static synchronized int exitCode(int suiteRc, PrintStream out) {
        SloVerdict v = last;
        if (v == null) return suiteRc;
        int rc = v.exitCode(suiteRc);
        if (out != null) {
            for (String l : v.consoleLines()) out.println("  " + l);
            String sel = System.getProperty("gatf.reporters", "junit,json,github").toLowerCase(Locale.ROOT);
            if (sel.contains("github") && !sel.contains("none") && "true".equalsIgnoreCase(System.getenv("GITHUB_ACTIONS"))) {
                for (String a : v.githubAnnotations()) out.println(a);
            }
            if (rc == SloVerdict.EXIT_SLO_BREACH) out.println("  Exit 3: SLO thresholds breached (see gatf-slo.json).");
            out.println();
        }
        return rc;
    }

    /** Adds {@code slo} to the run's top-level report sidecars, so the report viewer shows the breaches. */
    static void decorateSidecars(File dir, SloVerdict v) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (!f.isFile() || !f.getName().endsWith(".data.json")) continue;
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> m = OM.readValue(f, LinkedHashMap.class);
                Object t = m.get("type");
                // the run's entry points: the API index (a single-file run's index.data.json is an api-report) and
                // the load report; per-file api-report pages are left alone
                boolean entry = "api-index".equals(t) || "load-report".equals(t)
                        || ("api-report".equals(t) && f.getName().equals("index.data.json"));
                if (!entry) continue;
                m.put("slo", v.toMap());
                Files.write(f.toPath(), OM.writeValueAsBytes(m));
            } catch (IOException | RuntimeException e) {
                // a sidecar we cannot read is left as it is
            }
        }
    }

    /** The case label thresholds are scoped by: the case name, else {@code METHOD path} (query string dropped). */
    static String label(String name, String method, String url) {
        if (name != null && !name.trim().isEmpty()) return name.trim();
        String u = url == null ? "" : url.trim();
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int h = u.indexOf('#');
        if (h >= 0) u = u.substring(0, h);
        String m = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
        String l = (m + " " + u).trim();
        return l.isEmpty() ? "(unnamed case)" : l;
    }

    private static List<String> keys() {
        List<String> k = new ArrayList<String>();
        Collections.addAll(k, PerfSummary.KEYS);
        k.add(PerfSummary.P95_KEY);
        return k;
    }
}

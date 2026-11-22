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
package com.gatf.rerun;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestFilter;
import com.gatf.executor.core.WorkflowContextHandler;

/**
 * Δ235: {@code gatf test --last-failed[=warned] [--from <report.json|junit.xml>]} and the console's Re-run failed,
 * around {@link FailedSelection}: find and read the earlier report, narrow the run to its failed tests
 * ({@link TestFilter} focus + {@link RerunScope}), and merge the re-run's results into the earlier report
 * ({@link RerunReport}). The earlier report is read before the run starts, because a real run cleans the out folder.
 */
public final class LastFailed {

    /** Exit code when the report is missing or unreadable. */
    public static final int NO_REPORT = 2;
    public static final String RESULTS = "gatf-results.json";

    /** True when nothing is to run ({@link #exitCode} is the run's exit code). */
    public final boolean done;
    public final int exitCode;
    public final FailedSelection selection;
    /** The earlier results JSON (null when the selection came from a JUnit file). */
    final JsonNode earlier;

    private LastFailed(boolean done, int exitCode, FailedSelection selection, JsonNode earlier) {
        this.done = done;
        this.exitCode = exitCode;
        this.selection = selection;
        this.earlier = earlier;
    }

    /**
     * CLI: reads the report ({@code from}, else the config's {@code <out>/gatf-results.json}) and prints what re-runs.
     * Missing or unreadable report → done, exit 2; nothing failed → done, exit 0 ("no failed tests in …").
     */
    public static LastFailed plan(String config, String from, String mode, File cwd, PrintStream out, PrintStream err) {
        FailedSelection.Mode m = FailedSelection.Mode.of(mode);
        Path report;
        if (from != null) {
            File f = new File(from);
            report = (f.isAbsolute() ? f : new File(cwd, from)).toPath().normalize();
        } else {
            report = defaultReport(config, cwd);
        }
        return read(report, m, out, err);
    }

    static LastFailed read(Path report, FailedSelection.Mode m, PrintStream out, PrintStream err) {
        FailedSelection sel;
        JsonNode earlier = null;
        try {
            sel = FailedSelection.read(report, m);
            if (sel.format.equals("json")) earlier = new ObjectMapper().readTree(report.toFile());
        } catch (NoSuchFileException e) {
            err.println("gatf test --last-failed: no report at " + display(report)
                    + " (run the suite first with the json or junit reporter, or pass --from <gatf-results.json|gatf-junit.xml>)");
            return new LastFailed(true, NO_REPORT, null, null);
        } catch (IOException | IllegalArgumentException e) {
            err.println("gatf test --last-failed: " + e.getMessage());
            return new LastFailed(true, NO_REPORT, null, null);
        }
        if (sel.isEmpty()) {
            out.println("no " + (m == FailedSelection.Mode.WARNED ? "failed or warned" : "failed") + " tests in " + display(report));
            return new LastFailed(true, 0, sel, earlier);
        }
        out.println("Re-running " + sel.describe());
        return new LastFailed(false, 0, sel, earlier);
    }

    static String display(Path p) {
        return p == null ? "(no report path)" : p.toString().replace('\\', '/');
    }

    /** {@code <outFilesBasePath | config dir | cwd>/<outFilesDir | out>/gatf-results.json}: the first that exists, else the first candidate. */
    static Path defaultReport(String config, File cwd) {
        File cfgFile = config == null ? null : new File(config).isAbsolute() ? new File(config) : new File(cwd, config);
        GatfExecutorConfig cfg = null;
        try {
            if (cfgFile != null && cfgFile.isFile()) cfg = load(cfgFile);
        } catch (Exception e) {
            cfg = null;   // the run itself reports a broken config; here only the default out folder is lost
        }
        String sub = cfg != null && cfg.getOutFilesDir() != null ? cfg.getOutFilesDir() : "out";
        List<File> bases = new ArrayList<File>();
        if (cfg != null && cfg.getOutFilesBasePath() != null) {
            File b = new File(cfg.getOutFilesBasePath());
            // Δ240c: a relative base resolves against the config's folder, as the run does (cwd kept as a later candidate)
            if (!b.isAbsolute() && cfgFile.getAbsoluteFile().getParentFile() != null) bases.add(new File(cfgFile.getAbsoluteFile().getParentFile(), cfg.getOutFilesBasePath()));
            bases.add(b.isAbsolute() ? b : new File(cwd, cfg.getOutFilesBasePath()));
        }
        if (cfgFile != null && cfgFile.getAbsoluteFile().getParentFile() != null) bases.add(cfgFile.getAbsoluteFile().getParentFile());
        bases.add(cwd);
        for (File b : bases) {
            File r = new File(new File(b, sub), RESULTS);
            if (r.isFile()) return r.toPath().normalize();
        }
        return new File(new File(bases.get(0), sub), RESULTS).toPath().normalize();
    }

    static GatfExecutorConfig load(File f) throws Exception {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".xml")) return WorkflowContextHandler.XOM.readValue(f, GatfExecutorConfig.class);
        return WorkflowContextHandler.OM.readValue(f, GatfExecutorConfig.class);
    }

    /** CLI: {@link #narrow} plus the subtest plans for this process ({@link RerunScope#request}). */
    public TestFilter apply(TestFilter f) {
        if (selection == null || selection.isEmpty()) return f;
        RerunScope.request(selection.subtestRows());
        return narrow(f);
    }

    /** {@code f} (the user's --grep / --tag, ANDed; null = none) narrowed to the selection. Pure. */
    public TestFilter narrow(TestFilter f) {
        if (selection == null || selection.isEmpty()) return f;
        return (f == null ? new TestFilter(null, null, null) : f).focusing(selection.focusPatterns());
    }

    /** Console: the subtest rows per script, for {@link RerunScope#requestForThread} on the run's thread. */
    public Map<String, java.util.Set<String>> subtestRows() {
        return selection == null ? new LinkedHashMap<String, java.util.Set<String>>() : selection.subtestRows();
    }

    /**
     * The environment profile the earlier run used ({@code summary.env} of its results JSON), or null. A re-run with no
     * profile of its own reuses it, so the failures are retried against the same environment.
     */
    public String env() {
        String e = earlier == null ? null : earlier.path("summary").path("env").asText(null);
        return e == null || e.trim().isEmpty() ? null : e.trim();
    }

    /**
     * CLI: the reporters for the re-run: json is always written (the merge needs it), even with {@code --reporter none}.
     * {@code current} is {@code -Dgatf.reporters} (null = the default set, which has json).
     */
    public static String reporters(String current) {
        if (current == null) return null;
        String r = current.toLowerCase(Locale.ROOT);
        if (r.contains("none")) return "json";
        return r.contains("json") ? current : current + ",json";
    }

    /** The console note for the run header, e.g. "--last-failed (2 tests)". */
    public String note() {
        return selection == null ? null : "--last-failed (" + selection.count() + (selection.count() == 1 ? " test)" : " tests)");
    }

    /**
     * After the run: merges this run's {@code <reportDir>/gatf-results.json} into the earlier report (re-run tests marked
     * {@code "rerun": true}) and writes it back. Never throws and never changes the exit code.
     */
    public void afterRun(String reportDir, PrintStream out) {
        if (selection == null || reportDir == null) return;
        File f = new File(reportDir, RESULTS);
        if (!f.isFile()) return;
        try {
            ObjectMapper om = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
            JsonNode now = om.readTree(f);
            JsonNode merged = RerunReport.merge(earlier, now, RerunScope.plansByScript(), selection.source);
            String js = com.gatf.secret.Redactor.maskJson(om.writeValueAsString(merged));   // Δ174: never unmask what the reporter masked
            Files.write(f.toPath(), js.getBytes(StandardCharsets.UTF_8));
            if (out != null) out.println("  Re-run results " + (earlier != null ? "merged into the earlier report: " : "marked in: ") + f.getAbsolutePath());
        } catch (IOException | RuntimeException e) {
            if (out != null) out.println("  Re-run results not merged: " + e.getMessage());
        }
    }

    // ---- console (Execute view / Reports "Re-run failed") ---------------------------------------------------------

    /** The console's out folder report: {@code <outFilesBasePath | rootDir>/<outFilesDir>/gatf-results.json}. */
    public static Path consoleReport(GatfExecutorConfig cfg, String rootDir) {
        String base = cfg.getOutFilesBasePath() == null ? rootDir : cfg.getOutFilesBasePath();
        String dir = cfg.getOutFilesDir() != null ? base + File.separator + cfg.getOutFilesDir() : base;
        return new File(dir, RESULTS).toPath();
    }

    /**
     * Console: the plan for a Re-run failed. Never prints.
     * @throws IllegalArgumentException with the CLI's message when the report is missing, unreadable or has no failures
     */
    public static LastFailed forConsole(Path report, String mode) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(), e = new java.io.ByteArrayOutputStream();
        LastFailed lf = read(report, FailedSelection.Mode.of(mode), new PrintStream(o, true), new PrintStream(e, true));
        if (lf.done) {
            String msg = (lf.exitCode == 0 ? o : e).toString().trim();
            throw new IllegalArgumentException(msg.replaceFirst("^gatf test --last-failed: ", ""));
        }
        return lf;
    }

    /** Console: the files to run when the request names none (the selection's scripts or API files). */
    public List<String> files(boolean api) {
        return selection == null ? new ArrayList<String>() : api ? selection.apiFiles() : selection.scripts();
    }

    /** {@code GET /api/last-failed}: what a Re-run failed would run. */
    public static Map<String, Object> preview(Path report, String mode) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("source", display(report));
        try {
            FailedSelection s = FailedSelection.read(report, FailedSelection.Mode.of(mode));
            m.put("mode", s.mode.name().toLowerCase(Locale.ROOT));
            m.put("count", s.count());
            List<String> titles = new ArrayList<String>();
            for (FailedSelection.Item it : s.items) titles.add(it.title());
            m.put("tests", titles);
            m.put("scripts", s.scripts());
            m.put("apiFiles", s.apiFiles());
            m.put("pluginType", s.isEmpty() ? null : !s.scripts().isEmpty() ? "executor-sel" : "executor-api");
        } catch (NoSuchFileException e) {
            m.put("count", 0);
            m.put("error", "no report at " + display(report));
        } catch (IOException | IllegalArgumentException e) {
            m.put("count", 0);
            m.put("error", e.getMessage());
        }
        return m;
    }
}
